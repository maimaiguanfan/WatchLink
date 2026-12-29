package io.github.watchlink.live;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Versioned JSON snapshot of the runtime catalog shared from the UMS process to the UI:
 * official card identities (name/domains), learned source packages and observed cards
 * without known ownership. Bounded to 64 KB; over budget it degrades in a fixed order:
 * trim observed entries, drop source weights and drop card domains. When names alone are
 * still too large, preserve learned source packages before filling the rest with whole cards.
 */
public final class CatalogSnapshot {
    public static final int MAX_BYTES = 64 * 1024;
    public static final int VERSION = 1;

    /** A card seen without known source ownership; key is its gate key, title its display name. */
    public record Observed(String key, String title) {}

    /** Learned source package for a serviceId (best candidate in the ledger). */
    public record Source(String pkg, int weight) {}

    /** Decoded snapshot for the UI: catalog by serviceId, sources by serviceId, observed list. */
    public record Decoded(Map<String, UpkArchive.Card> catalog, Map<String, Source> sources,
            List<Observed> observed) {}

    private static final String HEADER = "{\"v\":" + VERSION + ",\"catalog\":{";
    private static final String SOURCES = "},\"sources\":{";
    private static final String OBSERVED = "},\"observed\":[";
    private static final String END = "]}";
    private static final int FRAME_BYTES = HEADER.length() + SOURCES.length() + OBSERVED.length() + END.length();

    private CatalogSnapshot() {}

    public static String encode(Map<String, UpkArchive.Card> cards,
            Map<Long, List<LiveSourceLedger.SourceWeight>> sources,
            List<Observed> observed) {
        return encode(cards, sources, observed, MAX_BYTES);
    }

    public static String encode(Map<String, UpkArchive.Card> cards,
            Map<Long, List<LiveSourceLedger.SourceWeight>> sources,
            List<Observed> observed, int maxBytes) {
        maxBytes = Math.min(MAX_BYTES, maxBytes);
        if (maxBytes < FRAME_BYTES) return "";
        List<Observed> obs = observed == null ? new ArrayList<>() : new ArrayList<>(observed);
        Map<Long, List<LiveSourceLedger.SourceWeight>> src = sources == null ? Map.of() : sources;
        String json = encodeWith(cards, src, obs, true, true, maxBytes);
        if (json != null) return json;
        // Degrade 1: trim observed entries until the snapshot fits (or none remain).
        while (!obs.isEmpty()) {
            obs = new ArrayList<>(obs.subList(0, obs.size() / 2));
            json = encodeWith(cards, src, obs, true, true, maxBytes);
            if (json != null) return json;
        }
        // Degrade 2: sources keep the winning package only (drop weight).
        json = encodeWith(cards, src, List.of(), false, true, maxBytes);
        if (json != null) return json;
        // Degrade 3: catalog keeps names only (drop domains).
        return encodeWith(cards, src, List.of(), false, false, maxBytes);
    }

    public static Decoded decode(String json) {
        Map<String, UpkArchive.Card> cards = new LinkedHashMap<>();
        Map<String, Source> sources = new LinkedHashMap<>();
        List<Observed> observed = new ArrayList<>();
        Map<String, Object> root;
        try {
            root = json == null || json.isBlank() ? null : SimpleJson.parseObject(json);
        } catch (RuntimeException malformed) {
            root = null;
        }
        if (root == null || !Long.valueOf(VERSION).equals(root.get("v"))) {
            return new Decoded(cards, sources, observed);
        }
        Map<String, Object> catalog = map(root.get("catalog"));
        if (catalog != null) {
            for (Map.Entry<String, Object> item : catalog.entrySet()) {
                Map<String, Object> entry = map(item.getValue());
                if (entry == null) continue;
                List<String> domains = new ArrayList<>();
                if (entry.get("d") instanceof List<?> list) {
                    for (Object value : list) {
                        if (value instanceof String text && !text.isEmpty()) domains.add(text);
                    }
                }
                cards.put(item.getKey(), new UpkArchive.Card(item.getKey(), text(entry.get("n")), domains));
            }
        }
        Map<String, Object> src = map(root.get("sources"));
        if (src != null) {
            for (Map.Entry<String, Object> item : src.entrySet()) {
                Map<String, Object> entry = map(item.getValue());
                if (entry == null) continue;
                String pkg = text(entry.get("p"));
                if (pkg.isEmpty()) continue;
                int weight = entry.get("w") instanceof Number number ? number.intValue() : 0;
                sources.put(item.getKey(), new Source(pkg, weight));
            }
        }
        if (root.get("observed") instanceof List<?> list) {
            for (Object value : list) {
                Map<String, Object> entry = map(value);
                if (entry == null) continue;
                String key = text(entry.get("k"));
                if (!key.isEmpty()) observed.add(new Observed(key, text(entry.get("t"))));
            }
        }
        return new Decoded(cards, sources, observed);
    }

    private static String encodeWith(Map<String, UpkArchive.Card> cards,
            Map<Long, List<LiveSourceLedger.SourceWeight>> sources, List<Observed> observed,
            boolean includeWeights, boolean includeDomains, int maxBytes) {
        // Reserve the envelope and source packages before spending any space on card names.
        // Only the last degradation pass can omit an entire source/card that does not fit.
        int remaining = maxBytes - FRAME_BYTES;
        StringBuilder sourceJson = new StringBuilder();
        for (Map.Entry<Long, List<LiveSourceLedger.SourceWeight>> item : sources.entrySet()) {
            List<LiveSourceLedger.SourceWeight> candidates = item.getValue();
            if (candidates == null || candidates.isEmpty()) continue;
            LiveSourceLedger.SourceWeight best = candidates.get(0);
            if (best == null || best.pkg() == null || best.pkg().isEmpty()) continue;
            int start = sourceJson.length();
            if (start > 0) sourceJson.append(',');
            SimpleJson.appendQuoted(sourceJson, String.valueOf(item.getKey()));
            sourceJson.append(":{\"p\":");
            SimpleJson.appendQuoted(sourceJson, best.pkg());
            if (includeWeights) sourceJson.append(",\"w\":").append(best.weight());
            sourceJson.append('}');
            int bytes = entryBytes(sourceJson, start);
            if (bytes > remaining) {
                if (includeDomains) return null;
                sourceJson.setLength(start);
            } else {
                remaining -= bytes;
            }
        }
        StringBuilder out = new StringBuilder(HEADER);
        if (cards != null) {
            for (Map.Entry<String, UpkArchive.Card> item : cards.entrySet()) {
                UpkArchive.Card card = item.getValue();
                if (card == null) continue;
                int start = out.length();
                if (start > HEADER.length()) out.append(',');
                SimpleJson.appendQuoted(out, item.getKey());
                out.append(":{\"n\":");
                SimpleJson.appendQuoted(out, card.name());
                if (includeDomains && !card.domains().isEmpty()) {
                    out.append(",\"d\":[");
                    for (int i = 0; i < card.domains().size(); i++) {
                        if (i > 0) out.append(',');
                        SimpleJson.appendQuoted(out, card.domains().get(i));
                    }
                    out.append(']');
                }
                out.append('}');
                int bytes = entryBytes(out, start);
                if (bytes > remaining) {
                    if (includeDomains) return null;
                    out.setLength(start);
                } else {
                    remaining -= bytes;
                }
            }
        }
        out.append(SOURCES).append(sourceJson).append(OBSERVED);
        boolean firstObserved = true;
        for (Observed entry : observed) {
            if (entry == null || entry.key() == null || entry.key().isEmpty()) continue;
            int start = out.length();
            if (!firstObserved) out.append(',');
            firstObserved = false;
            out.append("{\"k\":");
            SimpleJson.appendQuoted(out, entry.key());
            out.append(",\"t\":");
            SimpleJson.appendQuoted(out, entry.title() == null ? "" : entry.title());
            out.append('}');
            remaining -= entryBytes(out, start);
            if (remaining < 0) return null;
        }
        return out.append(END).toString();
    }

    private static int entryBytes(StringBuilder json, int start) {
        return json.substring(start).getBytes(StandardCharsets.UTF_8).length;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private static String text(Object value) {
        return value instanceof String s ? s : "";
    }
}

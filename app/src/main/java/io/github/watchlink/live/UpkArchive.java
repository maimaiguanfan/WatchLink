package io.github.watchlink.live;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Parses one Pantanal upk card package (zip) into its two runtime assets:
 *
 * <ul>
 *   <li>{@link Profile}: ordered slot-bound field candidates (title / body / progress) taken from
 *       {@code pages/*.json} using the platform's generic slot vocabulary (value/percent bindings,
 *       compact/expanded/middleCard/fluid region weights) — no per-card field lists;</li>
 *   <li>{@link Card}: official identity for the source list — serviceId, localized card name
 *       ({@code identifier.name} resolved through {@code i18n/zh-CN.json}) and official domains
 *       ({@code intent.domain} + {@code pantanal.intent.*} action tokens).</li>
 * </ul>
 *
 * Pure Java (zip + SimpleJson); the store is read inside the UMS process directly, no root.
 */
public final class UpkArchive {
    private UpkArchive() {}

    /** Field-candidate profile for one card template. Field names are ui_data keys. */
    public record Profile(List<String> titleFields, List<String> bodyFields, List<String> progressFields,
            List<String> capsuleTitleFields, List<String> capsuleContentFields) {
        public static final Profile EMPTY = new Profile(List.of(), List.of(), List.of(), List.of(), List.of());

        public Profile(List<String> titleFields, List<String> bodyFields, List<String> progressFields) {
            this(titleFields, bodyFields, progressFields, List.of(), List.of());
        }

        public Profile {
            titleFields = List.copyOf(titleFields);
            bodyFields = List.copyOf(bodyFields);
            progressFields = List.copyOf(progressFields);
            capsuleTitleFields = List.copyOf(capsuleTitleFields);
            capsuleContentFields = List.copyOf(capsuleContentFields);
        }

        public boolean isEmpty() {
            return titleFields.isEmpty() && bodyFields.isEmpty() && progressFields.isEmpty()
                    && capsuleTitleFields.isEmpty() && capsuleContentFields.isEmpty();
        }
    }

    /** Official card identity: serviceId, localized name (may be empty), official domains. */
    public record Card(String serviceId, String name, List<String> domains) {
        public Card {
            serviceId = serviceId == null ? "" : serviceId;
            name = name == null ? "" : name;
            domains = List.copyOf(domains);
        }
    }

    /** A parsed package; either half may be absent when the file is incomplete. */
    public record Parsed(Profile profile, Card card) {
        public static final Parsed EMPTY = new Parsed(Profile.EMPTY, null);
    }

    /** Slot binding: attr (value/percent/shown/src/current/progress) = {{field}}. */
    private static final Pattern BIND = Pattern.compile(
            "\"(value|percent|shown|src|current|progress)\"\\s*:\\s*\"\\{\\{([^}]+)\\}\\}\"");
    /** Region key: the nearest "region":{ before a binding is the slot's card region. */
    private static final Pattern REGION = Pattern.compile("\"([A-Za-z0-9_]+)\"\\s*:\\s*\\{");
    private static final int MAX_ZIP_ENTRY_BYTES = 512 * 1024;

    public static Parsed parse(byte[] zipBytes) {
        if (zipBytes == null || zipBytes.length == 0) return Parsed.EMPTY;
        String configJson = null;
        Map<String, String> pages = new LinkedHashMap<>();
        Map<String, String> chineseI18n = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                if (name.equals("config.json")) {
                    configJson = readText(zip);
                } else if (name.startsWith("pages/") && name.endsWith(".json")) {
                    pages.put(name, readText(zip));
                } else if (name.startsWith("i18n/") && name.endsWith(".json")
                        && name.toLowerCase(Locale.ROOT).startsWith("i18n/zh")
                        && chineseI18n.size() < 4) {
                    chineseI18n.put(name, readText(zip));
                }
            }
        } catch (RuntimeException | java.io.IOException err) {
            return Parsed.EMPTY;
        }
        if (configJson == null) return Parsed.EMPTY;
        Map<String, Object> root;
        try {
            root = SimpleJson.parseObject(configJson);
        } catch (RuntimeException err) {
            return Parsed.EMPTY;
        }
        if (root == null) return Parsed.EMPTY;

        Map<String, Object> identifier = asMap(root.get("identifier"));
        if (identifier == null) return Parsed.EMPTY;
        String serviceId = str(identifier.get("id")).trim();
        if (serviceId.isEmpty()) return Parsed.EMPTY;

        String name = resolveName(str(identifier.get("name")), chineseI18n);
        if (name.isEmpty()) name = urlTail(str(identifier.get("url")));
        Card card = new Card(serviceId, name, domainsOf(root));

        List<String[]> valueBinds = new ArrayList<>();
        List<String[]> percentBinds = new ArrayList<>();
        for (String page : pages.values()) collectBinds(page, valueBinds, percentBinds);
        if (valueBinds.isEmpty() && percentBinds.isEmpty()) {
            return new Parsed(Profile.EMPTY, card);
        }
        Profile profile = new Profile(
                splitRank(rank(valueBinds, true)),
                splitRank(rank(valueBinds, false)),
                progressFields(percentBinds),
                capsuleFields(valueBinds, true),
                capsuleFields(valueBinds, false));
        return new Parsed(profile, card);
    }

    // ------------------------------------------------------------------ identity

    private static List<String> domainsOf(Map<String, Object> root) {
        Map<String, Object> intent = asMap(root.get("intent"));
        if (intent == null) return List.of();
        LinkedHashSet<String> domains = new LinkedHashSet<>();
        addDomain(domains, str(intent.get("domain")));
        Object actions = intent.get("action");
        if (actions instanceof String single) {
            addActionDomain(domains, single);
        } else if (actions instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String action) addActionDomain(domains, action);
            }
        }
        return List.copyOf(domains);
    }

    private static void addDomain(LinkedHashSet<String> domains, String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!value.isEmpty() && value.length() <= 64) domains.add(value);
    }

    /** {@code pantanal.intent.<domain>.ACTION} contributes its {@code <domain>} token. */
    private static void addActionDomain(LinkedHashSet<String> domains, String action) {
        if (action == null) return;
        String trimmed = action.trim();
        String prefix = "pantanal.intent.";
        if (!trimmed.startsWith(prefix)) return;
        String rest = trimmed.substring(prefix.length());
        int dot = rest.indexOf('.');
        if (dot <= 0) return;
        addDomain(domains, rest.substring(0, dot));
    }

    /** Resolves identifier.name: literal text, or an {@code @string:strings.appName} reference. */
    private static String resolveName(String raw, Map<String, String> chineseI18n) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) return "";
        if (!value.startsWith("@")) return value;
        int colon = value.indexOf(':');
        if (colon < 0) return "";
        String reference = value.substring(colon + 1).trim();
        if (reference.isEmpty()) return "";
        for (String json : chineseI18n.values()) {
            Map<String, Object> root;
            try {
                root = SimpleJson.parseObject(json);
            } catch (RuntimeException ignored) {
                continue;
            }
            if (root == null) continue;
            Object node = root;
            for (String part : reference.split("\\.")) {
                if (!(node instanceof Map<?, ?> map)) {
                    node = null;
                    break;
                }
                node = map.get(part);
            }
            if (node instanceof String resolved && !resolved.isBlank()) {
                return resolved.trim();
            }
        }
        return "";
    }

    private static String urlTail(String raw) {
        String url = raw == null ? "" : raw.trim();
        if (url.isEmpty()) return "";
        int dot = url.lastIndexOf('.');
        return dot >= 0 && dot + 1 < url.length() ? url.substring(dot + 1) : url;
    }

    // ------------------------------------------------------------------ slots

    /**
     * Extracts slot bindings from one page JSON. Only slot-semantic keys ({@link #isSlotKey})
     * from the ancestor chain are kept; structural keys (styles/actions/btnonclick...) would
     * otherwise suppress every binding.
     */
    private static void collectBinds(String json, List<String[]> valueBinds, List<String[]> percentBinds) {
        Matcher regions = REGION.matcher(json);
        List<int[]> regionStarts = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (regions.find()) {
            regionStarts.add(new int[]{regions.start()});
            names.add(regions.group(1));
        }

        Matcher binds = BIND.matcher(json);
        int order = 0;
        while (binds.find()) {
            String attr = binds.group(1);
            String field = binds.group(2).trim();
            if (field.isEmpty() || field.startsWith("$") || field.startsWith("!")) continue;
            StringBuilder slots = new StringBuilder();
            String region = "";
            // Walk at most the 8 nearest regions before this binding, keeping slot-semantic keys.
            int scanned = 0;
            for (int i = regionStarts.size() - 1; i >= 0 && scanned < 8; i--) {
                if (regionStarts.get(i)[0] >= binds.start()) continue;
                scanned++;
                String key = names.get(i).toLowerCase(Locale.ROOT);
                if (!isSlotKey(key)) continue;
                if (slots.length() > 0) slots.append(',');
                slots.append(key);
                if (region.isEmpty() && regionWeight(key) > 0) region = key;
            }
            String context = field.toLowerCase(Locale.ROOT) + (slots.length() > 0 ? "," + slots : "");
            if (attr.equals("percent") || attr.equals("current") || attr.equals("progress")) {
                percentBinds.add(new String[]{field, context, region, String.valueOf(order++)});
            } else if (attr.equals("value")) {
                valueBinds.add(new String[]{field, context, region, String.valueOf(order++)});
            }
        }
    }

    /** Slot-semantic key: card region keys plus text slot keys. Structural keys are excluded. */
    private static boolean isSlotKey(String key) {
        return regionWeight(key) > 0
                || key.contains("trailing") || key.contains("leading")
                || key.contains("subtitle") || key.contains("secondary")
                || key.contains("textleft") || key.contains("textright")
                || key.contains("lefttext") || key.contains("righttext");
    }

    /** compact/capsule 4 > expanded/big 3 > middle 2 > fluid/small 1 > other 0. */
    private static int regionWeight(String region) {
        String r = region == null ? "" : region.toLowerCase(Locale.ROOT);
        if (r.contains("compact") || r.contains("capsule")) return 4;
        if (r.contains("expand") || r.equals("card") || r.contains("big")) return 3;
        if (r.contains("middle")) return 2;
        if (r.contains("fluid") || r.contains("small")) return 1;
        return 0;
    }

    /**
     * Part-of-speech weight. Exclusion words apply to the field name only (never to slot keys).
     * Order matters: desc/trailing/subtitle/secondary outrank status/title/primary.
     */
    private static int posWeight(String context, boolean title) {
        String field = context.contains(",") ? context.substring(0, context.indexOf(',')) : context;
        if (field.contains("button") || field.contains("btn") || field.contains("voice")
                || field.contains("icon") || field.contains("image")
                || field.contains("img") || field.contains("logo")
                || field.contains("lottie") || field.contains("poster")
                || field.contains("anim") || field.contains("uri")
                || field.contains("blank") || field.contains("print")
                || field.startsWith("lc")) return -1;
        if (title) {
            if (context.contains("desc") || context.contains("trailing")
                    || context.contains("subtitle") || context.contains("secondary")
                    || context.contains("summary") || context.contains("textright")
                    || context.contains("righttext")) return 0;
            if (context.contains("leading") || context.contains("title")
                    || context.contains("name") || context.contains("status")
                    || context.contains("primary") || context.contains("textleft")
                    || context.contains("lefttext")) return 2;
            return 0;
        }
        if (context.contains("primary")) return 0;
        if (context.contains("desc") || context.contains("trailing")
                || context.contains("content") || context.contains("sub")
                || context.contains("summary") || context.contains("info")
                || context.contains("tips") || context.contains("textright")
                || context.contains("righttext") || context.contains("projected")
                || context.contains("deliver")) return 1;
        return 0;
    }

    /** Title: pos 2 only; body: pos 1/2; ordered by regionWeight*10 + pos, then JSON order. */
    private static String rank(List<String[]> valueBinds, boolean title) {
        List<String[]> pool = new ArrayList<>();
        for (String[] bind : valueBinds) {
            int pos = posWeight(bind[1], title);
            boolean keep = title ? pos >= 2 : pos > 0;
            if (!keep) continue;
            pool.add(new String[]{bind[0], String.valueOf(regionWeight(bind[2]) * 10 + pos), bind[3]});
        }
        List<String[]> sorted = sortedPool(pool);
        StringBuilder out = new StringBuilder();
        for (String[] field : sorted) {
            if (out.length() > 0) out.append('|');
            out.append(field[0]);
        }
        return out.toString();
    }

    /** Compact-region (weight 4) value bindings: the capsule slot's title/content candidates. */
    private static List<String> capsuleFields(List<String[]> valueBinds, boolean title) {
        List<String[]> pool = new ArrayList<>();
        for (String[] bind : valueBinds) {
            if (regionWeight(bind[2]) < 4) continue;
            int pos = posWeight(bind[1], title);
            boolean keep = title ? pos >= 2 : pos > 0;
            if (!keep) continue;
            pool.add(new String[]{bind[0], String.valueOf(regionWeight(bind[2]) * 10 + pos), bind[3]});
        }
        List<String> out = new ArrayList<>();
        for (String[] item : sortedPool(pool)) out.add(item[0]);
        return out;
    }

    private static List<String[]> sortedPool(List<String[]> pool) {
        pool.sort((a, b) -> {
            int diff = Integer.parseInt(b[1]) - Integer.parseInt(a[1]);
            return diff != 0 ? diff : Integer.parseInt(a[2]) - Integer.parseInt(b[2]);
        });
        List<String[]> out = new ArrayList<>();
        for (String[] item : pool) {
            boolean dup = false;
            for (String[] kept : out) {
                if (kept[0].equals(item[0])) {
                    dup = true;
                    break;
                }
            }
            if (!dup) out.add(item);
            if (out.size() >= 5) break;
        }
        return out;
    }

    /** Progress candidates: current/curr first, then region weight; up to 5 distinct fields. */
    private static List<String> progressFields(List<String[]> percentBinds) {
        List<String[]> pool = new ArrayList<>();
        for (String[] bind : percentBinds) {
            String field = bind[0].toLowerCase(Locale.ROOT);
            int bonus = field.contains("current") || field.contains("curr") ? 5
                    : field.contains("middle") ? 2 : 0;
            pool.add(new String[]{bind[0], String.valueOf(bonus * 10 + regionWeight(bind[2])), bind[3]});
        }
        List<String> out = new ArrayList<>();
        for (String[] item : sortedPool(pool)) out.add(item[0]);
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private static List<String> splitRank(String ranked) {
        if (ranked == null || ranked.isEmpty()) return List.of();
        List<String> out = new ArrayList<>();
        Collections.addAll(out, ranked.split("\\|"));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String readText(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buffer)) > 0) {
            total += n;
            if (total > MAX_ZIP_ENTRY_BYTES) break;
            out.write(buffer, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}

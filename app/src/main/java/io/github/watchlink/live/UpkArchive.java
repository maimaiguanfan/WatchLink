package io.github.watchlink.live;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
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
    public record Parsed(Profile profile, Card card, String iconEntry) {
        public static final Parsed EMPTY = new Parsed(Profile.EMPTY, null, null);

        public Parsed(Profile profile, Card card) {
            this(profile, card, null);
        }
    }

    /** On-demand official icon location: package file name inside {@code store/} plus zip entry. */
    public record IconRef(String upkName, String entryName) {
        public IconRef {
            upkName = upkName == null ? "" : upkName;
            entryName = entryName == null ? "" : entryName;
        }
    }

    /** Slot binding in the legacy flat-key format: attr (value/percent/...) = {{field}}. */
    private static final Pattern BIND = Pattern.compile(
            "\"(value|percent|shown|src|current|progress)\"\\s*:\\s*\"\\{\\{([^}]+)\\}\\}\"");
    /** Placeholder inside a real template node's attr string: {{field}}. */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([^{}]+)\\}\\}");
    /** Legacy flat-key region: the nearest "region":{ before a binding. */
    private static final Pattern REGION = Pattern.compile("\"([A-Za-z0-9_]+)\"\\s*:\\s*\\{");
    private static final int MAX_ZIP_ENTRY_BYTES = 512 * 1024;
    private static final int MAX_ZIP_ENTRIES = 2048;
    private static final int MAX_EXPANDED_BYTES = 16 * 1024 * 1024;
    private static final int MAX_TEXT_BYTES = 2 * 1024 * 1024;
    /** Real card templates nest deeper than the default SimpleJson depth (observed up to 20). */
    private static final int PAGE_MAX_CHARS = 512 * 1024;
    private static final int PAGE_MAX_DEPTH = 48;

    public static Parsed parse(byte[] zipBytes) {
        if (zipBytes == null || zipBytes.length == 0) return Parsed.EMPTY;
        String configJson = null;
        Map<String, String> pages = new LinkedHashMap<>();
        Map<String, String> chineseI18n = new LinkedHashMap<>();
        List<String> imageEntries = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            byte[] buffer = new byte[8192];
            int entries = 0, expandedBytes = 0, textBytes = 0;
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > MAX_ZIP_ENTRIES || Thread.currentThread().isInterrupted()) return Parsed.EMPTY;
                String name = entry.getName();
                if (name.startsWith("assets/images/") && isImageName(name)) {
                    imageEntries.add(name);
                }
                boolean config = name.equals("config.json");
                boolean page = name.startsWith("pages/") && name.endsWith(".json");
                boolean i18n = name.startsWith("i18n/") && name.endsWith(".json")
                        && name.toLowerCase(Locale.ROOT).startsWith("i18n/zh") && chineseI18n.size() < 4;
                ByteArrayOutputStream text = config || page || i18n ? new ByteArrayOutputStream() : null;
                // getNextEntry() otherwise silently inflates skipped assets. Charge all of
                // them to the same CPU/I/O budget, but only retain complete JSON entries.
                int n;
                while ((n = zip.read(buffer)) > 0) {
                    expandedBytes += n;
                    if (expandedBytes > MAX_EXPANDED_BYTES || Thread.currentThread().isInterrupted()) {
                        return Parsed.EMPTY;
                    }
                    if (text == null) continue;
                    if (text.size() + n > MAX_ZIP_ENTRY_BYTES) {
                        text = null;
                        continue;
                    }
                    textBytes += n;
                    if (textBytes > MAX_TEXT_BYTES) return Parsed.EMPTY;
                    text.write(buffer, 0, n);
                }
                if (text == null) continue;
                String json = new String(text.toByteArray(), StandardCharsets.UTF_8);
                if (config) configJson = json;
                else if (page) pages.put(name, json);
                else chineseI18n.put(name, json);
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
        String iconEntry = pickIconEntry(identifier, imageEntries);

        List<String[]> valueBinds = new ArrayList<>();
        List<String[]> percentBinds = new ArrayList<>();
        for (String page : pages.values()) collectPageBinds(page, valueBinds, percentBinds);
        if (valueBinds.isEmpty() && percentBinds.isEmpty()) {
            return new Parsed(Profile.EMPTY, card, iconEntry);
        }
        Profile profile = new Profile(
                splitRank(rank(valueBinds, true)),
                splitRank(rank(valueBinds, false)),
                progressFields(percentBinds),
                capsuleFields(valueBinds, true),
                capsuleFields(valueBinds, false));
        return new Parsed(profile, card, iconEntry);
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

    // ------------------------------------------------------------------ official icon

    private static boolean isImageName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg") || lower.endsWith(".svg");
    }

    private static boolean isRasterName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg");
    }

    /**
     * Locates the package's official icon entry. Declared {@code identifier.icons} paths
     * ({@code @image:images/x.png} or {@code images/x.png}) win; packages without a usable
     * declaration fall back to a conservative launcher/logo/icon name heuristic. Only raster
     * entries under {@code assets/images/} qualify (SVG cannot be shown as a bitmap and falls
     * back to the local vector icon).
     */
    private static String pickIconEntry(Map<String, Object> identifier, List<String> imageEntries) {
        if (identifier == null || imageEntries == null || imageEntries.isEmpty()) return null;
        Object rawIcons = identifier.get("icons");
        List<String> declared = new ArrayList<>();
        if (rawIcons instanceof String single) {
            declared.add(single);
        } else if (rawIcons instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String text) declared.add(text);
            }
        }
        for (String raw : declared) {
            String path = raw == null ? "" : raw.trim();
            if (path.startsWith("@image:")) path = path.substring("@image:".length()).trim();
            if (path.length() > 200) continue;
            while (path.startsWith("/")) path = path.substring(1);
            if (path.isEmpty() || path.contains("..") || path.contains("\\")) continue;
            String resolved = null;
            if (imageEntries.contains(path)) resolved = path;
            else if (imageEntries.contains("assets/" + path)) resolved = "assets/" + path;
            else {
                for (String entry : imageEntries) {
                    if (entry.endsWith("/" + path)) {
                        resolved = entry;
                        break;
                    }
                }
            }
            if (resolved != null && isRasterName(resolved)) return resolved;
        }
        String best = null;
        int bestRank = Integer.MAX_VALUE;
        for (String entry : imageEntries) {
            if (!isRasterName(entry)) continue;
            String base = baseName(entry).toLowerCase(Locale.ROOT);
            if (base.contains("preview") || base.contains("background") || base.startsWith("bg_")
                    || base.startsWith("text_") || base.contains("_dark") || base.contains("splash")
                    || base.contains("shadow") || base.contains("banner") || base.contains("cover")
                    || base.contains("guide") || base.contains("mask") || base.contains("lottie")) {
                continue;
            }
            int rank;
            if (base.contains("ic_launcher")) rank = 0;
            else if (base.contains("app_icon")) rank = 1;
            else if (base.contains("logo")) rank = 2;
            else if (base.contains("icon")) rank = 3;
            else continue;
            if (rank < bestRank || (rank == bestRank && (best == null || entry.compareTo(best) < 0))) {
                best = entry;
                bestRank = rank;
            }
        }
        return best;
    }

    private static String baseName(String entry) {
        int slash = entry.lastIndexOf('/');
        return slash >= 0 ? entry.substring(slash + 1) : entry;
    }

    // ------------------------------------------------------------------ slots

    /**
     * Real upk pages are component trees ({@code template -> card-template -> compact/expanded/...})
     * whose slot region is the ancestor node's {@code type} and whose bindings live in
     * {@code attr.value / attr.percent}; legacy/flat fixtures keep object-key regions
     * ({@code "compactCard": {...}}) and fall back to the regex collector.
     */
    private static void collectPageBinds(String json, List<String[]> valueBinds, List<String[]> percentBinds) {
        Map<String, Object> root = null;
        try {
            root = SimpleJson.parseObject(json, PAGE_MAX_CHARS, PAGE_MAX_DEPTH);
        } catch (RuntimeException ignored) {
            root = null;
        }
        if (root != null && isComponentTree(root)) {
            int[] order = {0};
            Object template = root.get("template");
            if (template instanceof List<?> list) {
                for (Object item : list) {
                    walkComponent(item, List.of(), false, order, valueBinds, percentBinds);
                }
            } else {
                walkComponent(root, List.of(), false, order, valueBinds, percentBinds);
            }
            return;
        }
        collectLegacyBinds(json, valueBinds, percentBinds);
    }

    private static boolean isComponentTree(Map<String, Object> root) {
        if (root.get("template") instanceof List<?>) return true;
        return root.get("type") instanceof String
                && (root.get("attr") instanceof Map<?, ?> || root.get("children") instanceof List<?>);
    }

    private static void walkComponent(Object node, List<String> chain, boolean inWidget,
            int[] order, List<String[]> valueBinds, List<String[]> percentBinds) {
        if (node instanceof List<?> list) {
            for (Object item : list) walkComponent(item, chain, inWidget, order, valueBinds, percentBinds);
            return;
        }
        if (!(node instanceof Map<?, ?> raw)) return;
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) raw;
        String type = map.get("type") instanceof String text ? text : "";
        boolean component = !type.isEmpty()
                && (map.get("attr") instanceof Map<?, ?> || map.get("children") instanceof List<?>);
        List<String> next = chain;
        boolean widget = inWidget;
        if (component) {
            next = new ArrayList<>(chain.size() + 1);
            next.addAll(chain);
            next.add(type);
            if (type.equalsIgnoreCase("widget")) widget = true;
        }
        if (map.get("attr") instanceof Map<?, ?> attr) {
            for (Map.Entry<?, ?> item : attr.entrySet()) {
                if (!(item.getKey() instanceof String key) || !(item.getValue() instanceof String value)) {
                    continue;
                }
                boolean valueAttr = key.equals("value");
                boolean progressAttr = key.equals("percent") || key.equals("current") || key.equals("progress");
                if (!valueAttr && !progressAttr) continue;
                Matcher matcher = PLACEHOLDER.matcher(value);
                while (matcher.find()) {
                    String field = matcher.group(1).trim();
                    boolean progressOnly = progressAttr || widget;
                    List<String[]> target = progressOnly ? percentBinds : valueBinds;
                    addTreeBind(field, next, order, target);
                }
            }
        }
        if (map.get("children") instanceof List<?> children) {
            for (Object child : children) {
                walkComponent(child, next, widget, order, valueBinds, percentBinds);
            }
        }
    }

    /** Adds one binding with slot context derived from the component chain (root -> leaf). */
    private static void addTreeBind(String field, List<String> chain, int[] order, List<String[]> target) {
        if (field.isEmpty() || field.startsWith("$") || field.startsWith("!")) return;
        if (field.indexOf('(') >= 0 || field.indexOf(')') >= 0 || field.indexOf(' ') >= 0) return;
        StringBuilder slots = new StringBuilder();
        String region = "";
        int bestWeight = 0;
        for (String part : chain) {
            String key = part.toLowerCase(Locale.ROOT);
            if (!isSlotKey(key)) continue;
            if (slots.length() > 0) slots.append(',');
            slots.append(key);
            int weight = regionWeight(key);
            if (weight > bestWeight) {
                bestWeight = weight;
                region = key;
            }
        }
        String context = field.toLowerCase(Locale.ROOT) + (slots.length() > 0 ? "," + slots : "");
        target.add(new String[]{field, context, region, String.valueOf(order[0]++)});
    }

    /** Extracts legacy flat-key slot bindings (fixtures and older templates). */
    private static void collectLegacyBinds(String json, List<String[]> valueBinds, List<String[]> percentBinds) {
        Matcher regions = REGION.matcher(json);
        java.util.ArrayDeque<String> names = new java.util.ArrayDeque<>(8);
        boolean hasRegion = regions.find();
        Matcher binds = BIND.matcher(json);
        int order = 0;
        while (binds.find()) {
            String attr = binds.group(1);
            String field = binds.group(2).trim();
            if (field.isEmpty() || field.startsWith("$") || field.startsWith("!")) continue;
            StringBuilder slots = new StringBuilder();
            String region = "";
            // Walk at most the 8 nearest regions before this binding, keeping slot-semantic keys.
            while (hasRegion && regions.start() < binds.start()) {
                if (names.size() == 8) names.removeLast();
                names.addFirst(regions.group(1).toLowerCase(Locale.ROOT));
                hasRegion = regions.find();
            }
            for (String key : names) {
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

    /** Progress candidates: numeric-like progress fields, current/percent first, then region weight. */
    private static List<String> progressFields(List<String[]> percentBinds) {
        List<String[]> pool = new ArrayList<>();
        for (String[] bind : percentBinds) {
            String field = bind[0].toLowerCase(Locale.ROOT);
            if (!isProgressFieldName(field)) continue;
            int bonus = field.contains("current") || field.contains("curr")
                    || field.contains("percent") || field.contains("progress")
                    || field.contains("value") || field.contains("step") ? 5
                    : field.contains("middle") ? 2 : 0;
            pool.add(new String[]{bind[0], String.valueOf(bonus * 10 + regionWeight(bind[2])), bind[3]});
        }
        List<String> out = new ArrayList<>();
        for (String[] item : sortedPool(pool)) out.add(item[0]);
        return out;
    }

    /** Widgets also bind labels/units/titles; keep progress-like value fields only. */
    private static boolean isProgressFieldName(String field) {
        boolean valueLike = field.contains("progress") || field.contains("percent")
                || field.contains("current") || field.contains("value") || field.contains("step")
                || field.contains("rate") || field.contains("max") || field.contains("min");
        if (!valueLike) return false;
        return !(field.contains("title") || field.contains("name") || field.contains("desc")
                || field.contains("text") || field.contains("txt") || field.contains("unit")
                || field.contains("label") || field.contains("icon") || field.contains("image")
                || field.contains("color") || field.contains("btn") || field.contains("button")
                || field.contains("time") || field.contains("date"));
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

}

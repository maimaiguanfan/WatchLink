package io.github.watchlink.setup;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable UI-trim settings shared by the WatchLink UI and the Health host.
 * Defaults never opt in: nothing is hidden until the master switch is on and a group or
 * an individual rule item is enabled. The six group switches expand to curated presets
 * ({@link #LAYOUT_KEYS}, {@link #SPORT_KEYS}, {@link #DETAIL_RULES}); the full WristKit rule
 * catalog is reachable item by item through {@code health_trim_item.<ruleKey>} overrides.
 */
public final class HealthTrimConfig {
    /** Huawei Health version the ported trim rules were verified against. */
    public static final String VERIFIED_HEALTH_VERSION = "17.0.10.330";
    public static final long VERIFIED_HEALTH_VERSION_CODE = 1700010330L;

    public static final String ENABLED = "health_trim_enabled";
    public static final String HOME = "health_trim_home";
    public static final String SPORT = "health_trim_sport";
    public static final String DEVICE = "health_trim_device";
    public static final String MINE = "health_trim_mine";
    public static final String BADGES = "health_trim_badges";
    public static final String DETAIL = "health_trim_detail";

    /** Prefix of the per-item rule override switches ({@code health_trim_item.<ruleKey>}). */
    public static final String ITEM_PREFIX = "health_trim_item.";

    /** Group switches in UI order; the master key is separate. */
    public static final List<String> GROUP_KEYS = List.of(HOME, SPORT, DEVICE, MINE, BADGES, DETAIL);
    public static final List<String> SWITCH_KEYS = List.of(ENABLED, HOME, SPORT, DEVICE, MINE, BADGES, DETAIL);
    public static final int UI_GROUP_COUNT = GROUP_KEYS.size();

    /**
     * Curated preset expansion per group. Every key here is also reachable through
     * {@link HealthTrimCatalog} individually; an explicit item override always wins.
     */
    private static final Map<String, List<String>> LAYOUT_KEYS = Map.of(
            HOME, List.of("hide.health.today_recommendation", "hide.health.insights",
                    "hide.health.headlines", "hide.health.tips", "hide.health.promotion"),
            DEVICE, List.of("hide.device.store", "hide.device.tab_switcher", "hide.device.tab.store",
                    "hide.device.marketing", "hide.device.recommended"),
            MINE, List.of("hide.mine.vip", "hide.mine.marketing"),
            BADGES, List.of("hide.bottom.badges", "hide.mine.badges"));
    private static final Map<String, List<String>> SPORT_KEYS = Map.of(
            SPORT, List.of(
                    "258/fixed/hide.sport.banner", "258/fixed/tail.hot_plans",
                    "264/fixed/hide.sport.banner", "264/fixed/tail.indoor_training",
                    "257/fixed/hide.sport.banner", "257/fixed/tail.recommended",
                    "259/fixed/hide.sport.banner", "259/fixed/tail.cycling_essentials",
                    "500001/fixed/hide.sport.banner", "500001/fixed/hide.sport.latest",
                    "500001/fixed/hide.sport.today", "500001/fixed/hide.sport.more_courses",
                    "500001/fixed/hide.sport.coaches",
                    "10001/fixed/hide.sport.banner", "2/fixed/hide.sport.plan.cards"));
    private static final Map<String, List<String>> DETAIL_RULES = Map.of(
            HOME, List.of("HOME_RING_BUTTONS", "RINGS_CHALLENGE", "RINGS_MOVE"),
            DETAIL, List.of("SLEEP_TAB", "SLEEP_ACTIONS", "SLEEP_TYPE", "SLEEP_RECOMMENDED",
                    "SLEEP_AUDIO_ROW", "SLEEP_NEW_RELEASES", "SLEEP_PERSONAL_MUSIC",
                    "HEART_GUIDE", "HEART_BREATH", "HEART_GUARD", "HEART_OTHER",
                    "MOOD_TAIL", "OXYGEN_KNOWLEDGE", "WEIGHT_TAIL"));

    public static final HealthTrimConfig DEFAULT = new HealthTrimConfig(false, false, false, false, false, false, false);

    private final boolean enabled;
    private final boolean home;
    private final boolean sport;
    private final boolean device;
    private final boolean mine;
    private final boolean badges;
    private final boolean detail;
    private final Set<String> layoutKeys;
    private final Set<String> sportKeys;
    private final Set<String> detailRules;
    private final Map<String, Boolean> itemOverrides;

    public HealthTrimConfig(boolean enabled, boolean home, boolean sport, boolean device,
            boolean mine, boolean badges, boolean detail) {
        this(enabled, home, sport, device, mine, badges, detail, Map.of());
    }

    public HealthTrimConfig(boolean enabled, boolean home, boolean sport, boolean device,
            boolean mine, boolean badges, boolean detail, Map<String, Boolean> itemOverrides) {
        this.enabled = enabled;
        this.home = home;
        this.sport = sport;
        this.device = device;
        this.mine = mine;
        this.badges = badges;
        this.detail = detail;
        this.layoutKeys = expand(LAYOUT_KEYS);
        this.sportKeys = expand(SPORT_KEYS);
        this.detailRules = expand(DETAIL_RULES);
        Map<String, Boolean> copy = new LinkedHashMap<>();
        if (itemOverrides != null) {
            itemOverrides.forEach((key, value) -> {
                if (key != null && !key.isEmpty() && value != null) copy.put(key, value);
            });
        }
        this.itemOverrides = Map.copyOf(copy);
    }

    private Set<String> expand(Map<String, List<String>> source) {
        Set<String> keys = new LinkedHashSet<>();
        if (!enabled) return Set.of();
        for (String key : GROUP_KEYS) {
            if (!group(key)) continue;
            List<String> values = source.get(key);
            if (values != null) keys.addAll(values);
        }
        return Set.copyOf(keys);
    }

    public boolean enabled() { return enabled; }
    public boolean home() { return home; }
    public boolean sport() { return sport; }
    public boolean device() { return device; }
    public boolean mine() { return mine; }
    public boolean badges() { return badges; }
    public boolean detail() { return detail; }

    /** Stored group switch value; effective hiding additionally requires {@link #enabled()}. */
    public boolean group(String key) {
        return switch (key) {
            case HOME -> home;
            case SPORT -> sport;
            case DEVICE -> device;
            case MINE -> mine;
            case BADGES -> badges;
            case DETAIL -> detail;
            default -> false;
        };
    }

    public boolean enabled(String key) {
        if (ENABLED.equals(key)) return enabled;
        return group(key);
    }

    private int storedGroupCount() {
        return (home ? 1 : 0) + (sport ? 1 : 0) + (device ? 1 : 0)
                + (mine ? 1 : 0) + (badges ? 1 : 0) + (detail ? 1 : 0);
    }

    public int uiEnabledCount() { return enabled ? storedGroupCount() : 0; }
    public boolean anyGroupEnabled() { return uiEnabledCount() > 0; }
    public boolean allGroupsEnabled() { return enabled && storedGroupCount() == UI_GROUP_COUNT; }

    /** Preset layout keys expanded from the group switches (before item overrides). */
    public Set<String> layoutKeys() { return layoutKeys; }
    /** Preset sport keys expanded from the group switches (before item overrides). */
    public Set<String> sportKeys() { return sportKeys; }
    /** Preset detail rules expanded from the group switches (before item overrides). */
    public Set<String> detailRules() { return detailRules; }

    /** Explicit per-item overrides; keys are rule keys without {@link #ITEM_PREFIX}. */
    public Map<String, Boolean> itemOverrides() { return itemOverrides; }

    public static String itemPrefKey(String ruleKey) { return ITEM_PREFIX + ruleKey; }

    /** Effective state of one layout rule: explicit item override, else the group preset. */
    public boolean layoutRule(String key) {
        if (!enabled || key == null) return false;
        Boolean override = itemOverrides.get(key);
        if (override != null) return override;
        return layoutKeys.contains(key);
    }

    /** Effective state of one sport-page rule item (with legacy layout-key fallback). */
    public boolean sportRule(String itemKey, String legacyLayoutKey) {
        if (!enabled) return false;
        if (itemKey != null) {
            Boolean override = itemOverrides.get(itemKey);
            if (override != null) return override;
        }
        if (legacyLayoutKey != null) {
            Boolean override = itemOverrides.get(legacyLayoutKey);
            if (override != null) return override;
        }
        if (itemKey != null && sportKeys.contains(itemKey)) return true;
        return legacyLayoutKey != null && layoutKeys.contains(legacyLayoutKey);
    }

    /** Effective state of one detail-page rule: explicit item override, else the group preset. */
    public boolean detailRule(String rule) {
        if (!enabled || rule == null) return false;
        Boolean override = itemOverrides.get(rule);
        if (override != null) return override;
        return detailRules.contains(rule);
    }

    /** Effective state for one catalog item of any kind (used by the settings UI). */
    public boolean ruleEnabled(HealthTrimCatalog.Kind kind, String key, String legacyKey) {
        if (kind == null || key == null) return false;
        return switch (kind) {
            case LAYOUT -> layoutRule(key);
            case SPORT -> sportRule(key, legacyKey);
            case DETAIL -> detailRule(key);
        };
    }

    public boolean hidesDetail(String rule) { return detailRule(rule); }

    /** Count of rules that are effectively on (presets overridden by individual switches). */
    public int activeRuleCount() {
        if (!enabled) return 0;
        Map<String, Boolean> effective = new LinkedHashMap<>();
        for (String key : layoutKeys) effective.put(key, true);
        for (String key : sportKeys) effective.put(key, true);
        for (String key : detailRules) effective.put(key, true);
        for (Map.Entry<String, Boolean> entry : itemOverrides.entrySet()) {
            effective.put(entry.getKey(), entry.getValue());
        }
        int count = 0;
        for (Boolean on : effective.values()) if (Boolean.TRUE.equals(on)) count++;
        return count;
    }

    /** True for every preference key whose change must reload the host trim configuration. */
    public static boolean isKey(String key) {
        return SWITCH_KEYS.contains(key)
                || (key != null && key.startsWith(ITEM_PREFIX) && key.length() > ITEM_PREFIX.length());
    }

    public static HealthTrimConfig read(Map<String, ?> values) {
        if (values == null) return DEFAULT;
        Map<String, Boolean> items = new LinkedHashMap<>();
        for (Map.Entry<String, ?> entry : values.entrySet()) {
            String key = entry.getKey();
            if (key == null || !key.startsWith(ITEM_PREFIX)) continue;
            String rule = key.substring(ITEM_PREFIX.length());
            if (!rule.isEmpty() && entry.getValue() instanceof Boolean on) items.put(rule, on);
        }
        return new HealthTrimConfig(
                Boolean.TRUE.equals(values.get(ENABLED)),
                Boolean.TRUE.equals(values.get(HOME)),
                Boolean.TRUE.equals(values.get(SPORT)),
                Boolean.TRUE.equals(values.get(DEVICE)),
                Boolean.TRUE.equals(values.get(MINE)),
                Boolean.TRUE.equals(values.get(BADGES)),
                Boolean.TRUE.equals(values.get(DETAIL)),
                items);
    }
}

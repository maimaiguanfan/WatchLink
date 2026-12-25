package io.github.watchlink.setup;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable UI-trim settings shared by the WatchLink UI and the Health host.
 * Defaults never opt in: nothing is hidden until the master switch and at least one group are on.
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

    /** Group switches in UI order; the master key is separate. */
    public static final List<String> GROUP_KEYS = List.of(HOME, SPORT, DEVICE, MINE, BADGES, DETAIL);
    public static final List<String> SWITCH_KEYS = List.of(ENABLED, HOME, SPORT, DEVICE, MINE, BADGES, DETAIL);
    public static final int UI_GROUP_COUNT = GROUP_KEYS.size();

    /**
     * Curated rule expansion per group. The host trim code still understands every
     * WristKit key; only the groups below are reachable from WatchLink's UI.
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

    public HealthTrimConfig(boolean enabled, boolean home, boolean sport, boolean device,
            boolean mine, boolean badges, boolean detail) {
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

    public Set<String> layoutKeys() { return layoutKeys; }
    public Set<String> sportKeys() { return sportKeys; }
    public Set<String> detailRules() { return detailRules; }
    public boolean hidesDetail(String rule) { return detailRules.contains(rule); }
    public int activeRuleCount() { return layoutKeys.size() + sportKeys.size() + detailRules.size(); }

    public static boolean isKey(String key) { return SWITCH_KEYS.contains(key); }

    public static HealthTrimConfig read(Map<String, ?> values) {
        if (values == null) return DEFAULT;
        return new HealthTrimConfig(
                Boolean.TRUE.equals(values.get(ENABLED)),
                Boolean.TRUE.equals(values.get(HOME)),
                Boolean.TRUE.equals(values.get(SPORT)),
                Boolean.TRUE.equals(values.get(DEVICE)),
                Boolean.TRUE.equals(values.get(MINE)),
                Boolean.TRUE.equals(values.get(BADGES)),
                Boolean.TRUE.equals(values.get(DETAIL)));
    }
}

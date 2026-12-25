package io.github.watchlink.setup;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class HealthTrimConfigTest {
    private static Map<String, Object> values(String... keys) {
        Map<String, Object> map = new HashMap<>();
        for (String key : keys) map.put(key, true);
        return map;
    }

    @Test public void defaultsNeverOptIn() {
        HealthTrimConfig config = HealthTrimConfig.read(Map.of());
        assertFalse(config.enabled());
        assertTrue(config.layoutKeys().isEmpty());
        assertTrue(config.sportKeys().isEmpty());
        assertTrue(config.detailRules().isEmpty());
        assertEquals(0, config.uiEnabledCount());
        assertFalse(config.hidesDetail("SLEEP_RECOMMENDED"));
    }

    @Test public void groupsRequireMasterSwitch() {
        HealthTrimConfig stored = HealthTrimConfig.read(values(HealthTrimConfig.HOME, HealthTrimConfig.DETAIL));
        assertTrue(stored.group(HealthTrimConfig.HOME));
        assertEquals(0, stored.uiEnabledCount());
        assertTrue(stored.layoutKeys().isEmpty());
        assertTrue(stored.detailRules().isEmpty());

        HealthTrimConfig active = HealthTrimConfig.read(values(HealthTrimConfig.ENABLED, HealthTrimConfig.HOME, HealthTrimConfig.DETAIL));
        assertTrue(active.enabled());
        assertEquals(2, active.uiEnabledCount());
        assertEquals(Set.of("hide.health.today_recommendation", "hide.health.insights",
                "hide.health.headlines", "hide.health.tips", "hide.health.promotion"), active.layoutKeys());
        assertTrue(active.detailRules().containsAll(Set.of("HOME_RING_BUTTONS", "RINGS_CHALLENGE", "RINGS_MOVE")));
        assertTrue(active.hidesDetail("SLEEP_RECOMMENDED"));
        assertFalse(active.hidesDetail("SLEEP_RESEARCH"));
        assertTrue(active.hidesDetail("HEART_GUIDE"));
        assertFalse(active.hidesDetail("HEART_RESEARCH"));
    }

    @Test public void allGroupsExpandToExpectedRuleSets() {
        Map<String, Object> all = values(HealthTrimConfig.ENABLED, HealthTrimConfig.HOME,
                HealthTrimConfig.SPORT, HealthTrimConfig.DEVICE, HealthTrimConfig.MINE,
                HealthTrimConfig.BADGES, HealthTrimConfig.DETAIL);
        HealthTrimConfig config = HealthTrimConfig.read(all);
        assertTrue(config.allGroupsEnabled());
        assertEquals(HealthTrimConfig.UI_GROUP_COUNT, config.uiEnabledCount());
        assertEquals(14, config.layoutKeys().size());
        assertEquals(15, config.sportKeys().size());
        assertEquals(17, config.detailRules().size());
        assertEquals(46, config.activeRuleCount());
        assertTrue(config.layoutKeys().contains("hide.device.store"));
        assertTrue(config.layoutKeys().contains("hide.bottom.badges"));
        assertTrue(config.sportKeys().contains("258/fixed/hide.sport.banner"));
        assertTrue(config.sportKeys().contains("2/fixed/hide.sport.plan.cards"));
        assertTrue(config.hidesDetail("WEIGHT_TAIL"));
        assertFalse(config.hidesDetail("TEMP_RESEARCH"));
    }

    @Test public void masterSwitchAloneHidesNothing() {
        HealthTrimConfig config = HealthTrimConfig.read(values(HealthTrimConfig.ENABLED));
        assertTrue(config.enabled());
        assertEquals(0, config.uiEnabledCount());
        assertFalse(config.anyGroupEnabled());
        assertEquals(0, config.activeRuleCount());
        assertFalse(config.hidesDetail("SLEEP_RECOMMENDED"));
        assertFalse(config.hidesDetail("WEIGHT_TAIL"));
    }

    @Test public void verifiedBaselineMatchesRuleVersionCode() {
        assertEquals("17.0.10.330", HealthTrimConfig.VERIFIED_HEALTH_VERSION);
        assertEquals(1700010330L, HealthTrimConfig.VERIFIED_HEALTH_VERSION_CODE);
    }

    @Test public void ignoresNonBooleanValuesAndNullMaps() {
        HealthTrimConfig nulls = HealthTrimConfig.read(null);
        assertFalse(nulls.enabled());
        assertEquals(0, nulls.activeRuleCount());

        Map<String, Object> mixed = new HashMap<>();
        mixed.put(HealthTrimConfig.ENABLED, true);
        mixed.put(HealthTrimConfig.HOME, "true");
        mixed.put(HealthTrimConfig.SPORT, 1);
        mixed.put("watchlink_updated_at", 1720000000000L);
        HealthTrimConfig config = HealthTrimConfig.read(mixed);
        assertTrue(config.enabled());
        assertFalse(config.group(HealthTrimConfig.HOME));
        assertFalse(config.group(HealthTrimConfig.SPORT));
        assertEquals(0, config.activeRuleCount());
    }

    @Test public void switchKeysAreValidatedAndReadable() {
        for (String key : HealthTrimConfig.SWITCH_KEYS) assertTrue(HealthTrimConfig.isKey(key));
        assertFalse(HealthTrimConfig.isKey("unrelated"));
        assertFalse(HealthTrimConfig.isKey("hide.health.search"));
        Map<String, Object> values = values(HealthTrimConfig.ENABLED, HealthTrimConfig.MINE);
        values.put("unrelated", true);
        HealthTrimConfig config = HealthTrimConfig.read(values);
        assertTrue(config.enabled(HealthTrimConfig.ENABLED));
        assertTrue(config.enabled(HealthTrimConfig.MINE));
        assertFalse(config.enabled(HealthTrimConfig.BADGES));
        assertFalse(config.enabled("unrelated"));
        assertEquals(Set.of("hide.mine.vip", "hide.mine.marketing"), config.layoutKeys());
    }
}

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
        assertFalse(HealthTrimConfig.isKey(HealthTrimConfig.ITEM_PREFIX));
        assertTrue(HealthTrimConfig.isKey(HealthTrimConfig.itemPrefKey("hide.health.search")));
        Map<String, Object> values = values(HealthTrimConfig.ENABLED, HealthTrimConfig.MINE);
        values.put("unrelated", true);
        HealthTrimConfig config = HealthTrimConfig.read(values);
        assertTrue(config.enabled(HealthTrimConfig.ENABLED));
        assertTrue(config.enabled(HealthTrimConfig.MINE));
        assertFalse(config.enabled(HealthTrimConfig.BADGES));
        assertFalse(config.enabled("unrelated"));
        assertEquals(Set.of("hide.mine.vip", "hide.mine.marketing"), config.layoutKeys());
    }

    @Test public void individualItemOverridesNeedMasterSwitchAndAreReadFromPrefixedKeys() {
        Map<String, Object> map = new HashMap<>();
        map.put(HealthTrimConfig.itemPrefKey("hide.health.quick_entries"), true);
        map.put(HealthTrimConfig.itemPrefKey("hide.health.activity_rings"), true);
        map.put(HealthTrimConfig.itemPrefKey("hide.health.search"), "not-a-boolean");
        HealthTrimConfig paused = HealthTrimConfig.read(map);
        assertFalse(paused.layoutRule("hide.health.quick_entries"));
        assertFalse(paused.layoutRule("hide.health.activity_rings"));
        assertEquals(0, paused.activeRuleCount());

        map.put(HealthTrimConfig.ENABLED, true);
        HealthTrimConfig active = HealthTrimConfig.read(map);
        assertTrue(active.layoutRule("hide.health.quick_entries"));
        assertTrue(active.layoutRule("hide.health.activity_rings"));
        assertFalse(active.layoutRule("hide.health.search"));
        assertFalse(active.itemOverrides().containsKey("hide.health.search"));
        assertEquals(2, active.activeRuleCount());
    }

    @Test public void explicitItemOffBeatsEnabledGroupPreset() {
        Map<String, Object> map = values(HealthTrimConfig.ENABLED, HealthTrimConfig.HOME);
        map.put(HealthTrimConfig.itemPrefKey("hide.health.tips"), false);
        map.put(HealthTrimConfig.itemPrefKey("hide.health.quick_entries"), true);
        HealthTrimConfig config = HealthTrimConfig.read(map);
        assertFalse(config.layoutRule("hide.health.tips"));
        assertTrue(config.layoutRule("hide.health.headlines"));
        assertTrue(config.layoutRule("hide.health.quick_entries"));
        // HOME preset expands to 5 layout keys + 3 detail rules; -1 (tips off) +1 (quick entries on).
        assertEquals(8, config.activeRuleCount());
    }

    @Test public void sportAndDetailItemsResolveOverridesWithLegacyFallback() {
        Map<String, Object> map = values(HealthTrimConfig.ENABLED);
        map.put(HealthTrimConfig.itemPrefKey("tab/258"), true);
        map.put(HealthTrimConfig.itemPrefKey("259/fixed/hide.sport.banner"), true);
        map.put(HealthTrimConfig.itemPrefKey("500001/fixed/hide.sport.banner"), false);
        map.put(HealthTrimConfig.itemPrefKey("SLEEP_TAB"), true);
        HealthTrimConfig config = HealthTrimConfig.read(map);
        assertTrue(config.sportRule("tab/258", null));
        assertTrue(config.sportRule("259/fixed/hide.sport.banner", null));
        assertFalse(config.sportRule("500001/fixed/hide.sport.banner", "hide.sport.banner"));
        assertFalse(config.sportRule("258/fixed/hide.sport.run.route", "hide.sport.run.route"));
        assertTrue(config.detailRule("SLEEP_TAB"));
        assertFalse(config.detailRule("SLEEP_TYPE"));
        assertTrue(config.hidesDetail("SLEEP_TAB"));

        Map<String, Object> legacy = values(HealthTrimConfig.ENABLED);
        legacy.put(HealthTrimConfig.itemPrefKey("hide.sport.banner"), true);
        HealthTrimConfig legacyConfig = HealthTrimConfig.read(legacy);
        assertTrue(legacyConfig.sportRule("500001/fixed/hide.sport.banner", "hide.sport.banner"));
    }

    @Test public void catalogCoversExpectedPagesAndKeys() {
        assertEquals(5, HealthTrimCatalog.pages().size());
        assertFalse(HealthTrimCatalog.sectionsForPage(HealthTrimCatalog.PAGE_HOME).isEmpty());
        assertFalse(HealthTrimCatalog.sectionsForPage(HealthTrimCatalog.PAGE_SPORT).isEmpty());
        assertFalse(HealthTrimCatalog.sectionsForPage(HealthTrimCatalog.PAGE_DEVICE).isEmpty());
        assertFalse(HealthTrimCatalog.sectionsForPage(HealthTrimCatalog.PAGE_MINE).isEmpty());
        assertFalse(HealthTrimCatalog.sectionsForPage(HealthTrimCatalog.PAGE_BOTTOM).isEmpty());

        int total = 0;
        Set<String> keys = new java.util.HashSet<>();
        for (HealthTrimCatalog.Section section : HealthTrimCatalog.sections()) {
            assertFalse(section.title.isEmpty());
            assertFalse(section.items.isEmpty());
            for (HealthTrimCatalog.Item item : section.items) {
                total++;
                assertNotNull(item.kind);
                assertFalse(item.key.isEmpty());
                assertFalse(item.label.isEmpty());
                assertTrue("duplicate key " + item.key, keys.add(item.kind + ":" + item.key));
                assertTrue(HealthTrimCatalog.isKnownKey(item.key));
                assertEquals(item.kind, HealthTrimCatalog.kindOf(item.key));
                if (item.extraKeys != null) {
                    for (String extra : item.extraKeys) assertTrue(HealthTrimCatalog.isKnownKey(extra));
                }
            }
        }
        assertTrue(total >= 170);
        assertTrue(HealthTrimCatalog.isKnownKey("hide.health.quick_entries"));
        assertTrue(HealthTrimCatalog.isKnownKey("hide.health.activity_rings"));
        assertTrue(HealthTrimCatalog.isKnownKey("hide.bottom.member"));
        assertTrue(HealthTrimCatalog.isKnownKey("tab/258"));
        assertTrue(HealthTrimCatalog.isKnownKey("259/fixed/hide.sport.banner"));
        assertTrue(HealthTrimCatalog.isKnownKey("SLEEP_TAB"));
        assertFalse(HealthTrimCatalog.isKnownKey("not.a.rule"));
        assertFalse(HealthTrimCatalog.isKnownKey(null));
        assertNull(HealthTrimCatalog.kindOf("not.a.rule"));
        assertEquals(HealthTrimCatalog.Kind.DETAIL, HealthTrimCatalog.kindOf("HOME_RING_BUTTONS"));
        assertEquals(HealthTrimCatalog.Kind.SPORT, HealthTrimCatalog.kindOf("258/fixed/hide.sport.banner"));
        assertEquals(HealthTrimCatalog.Kind.LAYOUT, HealthTrimCatalog.kindOf("hide.health.search"));
    }
}

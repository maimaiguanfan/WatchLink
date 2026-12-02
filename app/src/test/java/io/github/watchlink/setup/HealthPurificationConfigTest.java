package io.github.watchlink.setup;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class HealthPurificationConfigTest {
    @Test public void absentAndMalformedSettingsNeverEnableCleanup() {
        assertEquals(HealthPurificationConfig.DEFAULT, HealthPurificationConfig.read(Map.of()));
        Map<String, Object> data = new HashMap<>();
        for (String key : HealthPurificationConfig.SWITCH_KEYS) data.put(key, "true");
        data.put(HealthPurificationConfig.CLOUD_HOURS, Long.MAX_VALUE);
        data.put(HealthPurificationConfig.TOKEN_HOURS, -1);
        assertEquals(HealthPurificationConfig.DEFAULT, HealthPurificationConfig.read(data));
    }

    @Test public void allSixSwitchesRemainIndependent() {
        assertEquals(6, HealthPurificationConfig.SWITCH_KEYS.size());
        for (String enabled : HealthPurificationConfig.SWITCH_KEYS) {
            var config = HealthPurificationConfig.read(Map.of(enabled, true));
            assertEquals(1, config.enabledCount());
            for (String key : HealthPurificationConfig.SWITCH_KEYS) assertEquals(key.equals(enabled), config.enabled(key));
        }
    }

    @Test public void upgradingWithAllOriginalSwitchesEnabledDoesNotOptIntoAggressiveRelease() {
        var data = new HashMap<String, Object>();
        for (String key : HealthPurificationConfig.SWITCH_KEYS)
            if (!key.equals(HealthPurificationConfig.RELEASE_ON_TASK_REMOVED)) data.put(key, true);
        var config = HealthPurificationConfig.read(data);
        assertEquals(5, config.enabledCount());
        assertFalse(config.releaseOnTaskRemoved());
    }

    @Test public void hoursInputRejectsInvalidValuesInsteadOfSilentlyClamping() {
        for (String value : new String[]{null, "", " ", "0", "-1", "169", "1.5", "NaN", "1e2", "2147483648", "１"})
            assertNull(value, HealthPurificationConfig.parseHours(value));
        assertEquals(Integer.valueOf(1), HealthPurificationConfig.parseHours("1"));
        assertEquals(Integer.valueOf(168), HealthPurificationConfig.parseHours(" 168 "));
    }

    @Test public void independentIntervalsSurviveDisabledSwitchAndUseLongArithmetic() {
        var c = HealthPurificationConfig.read(Map.of(HealthPurificationConfig.CLOUD_HOURS, 168,
                HealthPurificationConfig.TOKEN_HOURS, 3));
        assertFalse(c.throttlePeriodic());
        assertEquals(604_800_000L, c.cloudIntervalMillis());
        assertEquals(10_800_000L, c.tokenIntervalMillis());
        assertFalse(HealthPurificationConfig.isHoursKey(HealthPurificationConfig.RELEASE_MAIN));
        assertFalse(c.enabled("unknown"));
    }

    @Test public void mergedOverheadGroupAndAllEnabledStateTrackUnderlyingKeys() {
        assertEquals(3, HealthPurificationConfig.OVERHEAD_KEYS.size());
        assertFalse(HealthPurificationConfig.DEFAULT.anySwitchEnabled());
        assertFalse(HealthPurificationConfig.DEFAULT.allSwitchesEnabled());
        assertFalse(HealthPurificationConfig.DEFAULT.overheadAnyEnabled());
        assertFalse(HealthPurificationConfig.DEFAULT.overheadAllEnabled());
        assertFalse(HealthPurificationConfig.DEFAULT.overheadPartial());
        assertEquals(0, HealthPurificationConfig.DEFAULT.uiEnabledCount());

        var partial = HealthPurificationConfig.read(Map.of(HealthPurificationConfig.DISABLE_MONITORS, true));
        assertTrue(partial.overheadAnyEnabled());
        assertFalse(partial.overheadAllEnabled());
        assertTrue(partial.overheadPartial());
        assertEquals(1, partial.uiEnabledCount());
        assertFalse(partial.allSwitchesEnabled());

        var overheadAll = HealthPurificationConfig.read(Map.of(
                HealthPurificationConfig.DISABLE_MONITORS, true,
                HealthPurificationConfig.DISABLE_TELEMETRY, true,
                HealthPurificationConfig.TRIM_STARTUP_SDKS, true));
        assertTrue(overheadAll.overheadAnyEnabled());
        assertTrue(overheadAll.overheadAllEnabled());
        assertFalse(overheadAll.overheadPartial());
        assertEquals(1, overheadAll.uiEnabledCount());

        var allData = new HashMap<String, Object>();
        for (String key : HealthPurificationConfig.SWITCH_KEYS) allData.put(key, true);
        var all = HealthPurificationConfig.read(allData);
        assertTrue(all.anySwitchEnabled());
        assertTrue(all.allSwitchesEnabled());
        assertEquals(HealthPurificationConfig.UI_SWITCH_COUNT, all.uiEnabledCount());
    }
}

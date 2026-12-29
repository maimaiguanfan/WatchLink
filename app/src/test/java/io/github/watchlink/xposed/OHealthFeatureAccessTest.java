package io.github.watchlink.xposed;

import org.junit.Test;
import static org.junit.Assert.*;

public class OHealthFeatureAccessTest {
    private static final String IMPORTED = "WatchLink:" + "a".repeat(64);

    public record Sample(String source, String account, Integer breath) {
        public String getDeviceUniqueId() { return source; }
        public String getSsoid() { return account; }
        public Integer getBasalBreathe() { return breath; }
        public Integer getAvgSleepHeartRate() { return 62; }
    }

    @Test public void absentBreathingDoesNotHideOtherSleepValues() throws Exception {
        Sample partial = new Sample(IMPORTED, "current", null);
        assertFalse(OHealthFeatureAccess.hasImportedMetric(partial, "current", "getBasalBreathe"));
        assertTrue(OHealthFeatureAccess.hasImportedMetric(partial, "current", "getAvgSleepHeartRate"));
        assertFalse(OHealthFeatureAccess.hasImportedMetric(null, "current", "getBasalBreathe"));
    }

    @Test public void requiresPositiveValueAndMatchingAccountAndSource() throws Exception {
        for (int value : new int[]{-1, 0, 145}) {
            assertEquals(value > 0, OHealthFeatureAccess.hasImportedMetric(
                    new Sample(IMPORTED, "current", value), "current", "getBasalBreathe"));
        }
        assertFalse(OHealthFeatureAccess.hasImportedMetric(
                new Sample(IMPORTED, "other", 145), "current", "getBasalBreathe"));
        assertFalse(OHealthFeatureAccess.hasImportedMetric(
                new Sample("phone", "current", 145), "current", "getBasalBreathe"));
    }
}

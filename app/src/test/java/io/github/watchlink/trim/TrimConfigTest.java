package io.github.watchlink.trim;

import io.github.watchlink.setup.HealthTrimConfig;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class TrimConfigTest {
    private static HealthTrimConfig all() {
        return new HealthTrimConfig(true, true, true, true, true, true, true);
    }

    @Test public void defaultsHideNothing() {
        TrimConfig config = new TrimConfig();
        assertFalse(config.isEnabled());
        assertFalse(config.layout("hide.health.promotion"));
        assertFalse(config.layout("hide.device.store", true));
        assertFalse(config.sportItem("258/fixed/hide.sport.banner", null, true));
        assertFalse(config.sportItem("259/fixed/hide.sport.banner"));
        assertFalse(config.isSportTabHidden(258));
        assertEquals(0, config.countActiveTrimRules());
    }

    @Test public void enabledGroupsApplySelectedRules() {
        TrimConfig config = new TrimConfig();
        config.update(all());
        assertTrue(config.isEnabled());
        assertTrue(config.layout("hide.health.promotion"));
        assertTrue(config.layout("hide.device.store"));
        assertTrue(config.sportItem("258/fixed/hide.sport.banner", "hide.sport.banner", false));
        assertTrue(config.sportItem("259/fixed/hide.sport.banner"));
        assertFalse(config.isSportTabHidden(258));
        assertEquals(46, config.countActiveTrimRules());
    }

    @Test public void masterSwitchAloneLeavesEveryRuleOff() {
        TrimConfig config = new TrimConfig();
        config.update(new HealthTrimConfig(true, false, false, false, false, false, false));
        assertTrue(config.isEnabled());
        assertFalse(config.layout("hide.health.promotion"));
        assertFalse(config.sportItem("258/fixed/hide.sport.banner", null, true));
        assertEquals(0, config.countActiveTrimRules());
    }

    @Test public void listenersFireAfterStateIsPublished() {
        TrimConfig config = new TrimConfig();
        AtomicInteger calls = new AtomicInteger();
        boolean[] observed = {false};
        config.addListener(() -> {
            calls.incrementAndGet();
            observed[0] = config.isEnabled();
        });
        config.update(new HealthTrimConfig(true, true, false, false, false, false, false));
        assertEquals(1, calls.get());
        assertTrue(observed[0]);
        config.update(HealthTrimConfig.DEFAULT);
        assertEquals(2, calls.get());
        assertFalse(observed[0]);
        assertFalse(config.isEnabled());
    }

    @Test public void detailSettingsFollowSharedSnapshot() {
        TrimConfig config = new TrimConfig();
        DetailSettings settings = new DetailSettings(config);
        assertFalse(settings.hides(DetailSettings.Rule.SLEEP_RECOMMENDED));
        config.update(new HealthTrimConfig(true, false, false, false, false, false, true));
        assertTrue(settings.hides(DetailSettings.Rule.SLEEP_RECOMMENDED));
        assertFalse(settings.hides(DetailSettings.Rule.SLEEP_RESEARCH));
        config.update(HealthTrimConfig.DEFAULT);
        assertFalse(settings.hides(DetailSettings.Rule.SLEEP_RECOMMENDED));
    }
}

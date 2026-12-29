package io.github.watchlink.trim;

import io.github.watchlink.setup.HealthTrimConfig;
import io.github.watchlink.setup.HealthTrimCatalog;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class TrimConfigTest {
    private static HealthTrimConfig all() {
        return new HealthTrimConfig(true, true, true, true, true, true, true);
    }

    @Test public void defaultsHideNothing() {
        TrimConfig config = new TrimConfig();
        assertFalse(config.hasRules());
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
        for (TrimConfig.Area area : TrimConfig.Area.values()) assertTrue(config.active(area));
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
        assertFalse(config.hasRules());
        assertTrue(config.isEnabled());
        assertFalse(config.layout("hide.health.promotion"));
        assertFalse(config.sportItem("258/fixed/hide.sport.banner", null, true));
        assertEquals(0, config.countActiveTrimRules());
    }

    @Test public void effectiveOverridesControlHookInstallationAndTeardown() {
        TrimConfig config = new TrimConfig();
        config.update(HealthTrimConfig.read(Map.of(
                HealthTrimConfig.ENABLED, true,
                HealthTrimConfig.MINE, true,
                HealthTrimConfig.itemPrefKey("hide.mine.vip"), false,
                HealthTrimConfig.itemPrefKey("hide.mine.marketing"), false)));
        assertFalse(config.hasRules());
        config.update(HealthTrimConfig.read(Map.of(
                HealthTrimConfig.ENABLED, true,
                HealthTrimConfig.itemPrefKey("HEART_OTHER"), true,
                HealthTrimConfig.itemPrefKey("SLEEP_TAB"), true,
                HealthTrimConfig.itemPrefKey("hide.bottom.badges"), true)));
        assertTrue(config.active(TrimConfig.Area.ARK));
        assertTrue(config.active(TrimConfig.Area.DETAIL));
        assertTrue(config.active(TrimConfig.Area.HOME));
        assertFalse(config.active(TrimConfig.Area.SPORT));
        assertFalse(config.active(TrimConfig.Area.WEIGHT));
        config.update(HealthTrimConfig.DEFAULT);
        for (TrimConfig.Area area : TrimConfig.Area.values()) assertFalse(config.active(area));
    }

    @Test public void eachStandaloneRuleActivatesExactlyOneArea() {
        TrimConfig config = new TrimConfig();
        for (HealthTrimCatalog.Section section : HealthTrimCatalog.sections()) {
            for (HealthTrimCatalog.Item item : section.items) {
                config.update(HealthTrimConfig.read(Map.of(
                        HealthTrimConfig.ENABLED, true, HealthTrimConfig.itemPrefKey(item.key), true)));
                int count = 0;
                for (TrimConfig.Area area : TrimConfig.Area.values()) if (config.active(area)) count++;
                assertEquals(item.key, 1, count);
            }
        }
        config.update(HealthTrimConfig.read(Map.of(
                HealthTrimConfig.ENABLED, true,
                HealthTrimConfig.itemPrefKey("hide.device.store"), true)));
        assertTrue(config.active(TrimConfig.Area.DEVICE));
        config.update(HealthTrimConfig.read(Map.of(
                HealthTrimConfig.ENABLED, true,
                HealthTrimConfig.itemPrefKey("not.a.rule"), true)));
        assertFalse(config.hasRules());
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

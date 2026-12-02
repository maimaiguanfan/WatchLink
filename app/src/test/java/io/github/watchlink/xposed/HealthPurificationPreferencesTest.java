package io.github.watchlink.xposed;

import android.content.SharedPreferences;
import io.github.watchlink.setup.HealthPurificationConfig;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class HealthPurificationPreferencesTest {
    @Test public void aggressiveSwitchMirrorsAndCanBeDisabledIndependently() {
        var remote = new HashMap<String, Object>();
        remote.put(HealthPurificationConfig.RELEASE_ON_TASK_REMOVED, true);
        var local = prefs(new HashMap<>(), false);
        var config = HealthPurificationPreferences.read(prefs(remote, false), local);
        assertTrue(config.releaseOnTaskRemoved());
        assertEquals(1, config.enabledCount());
        HealthPurificationPreferences.mirror(config, local);
        assertTrue(HealthPurificationPreferences.read(null, local).releaseOnTaskRemoved());
        remote.put(HealthPurificationConfig.RELEASE_ON_TASK_REMOVED, false);
        HealthPurificationPreferences.mirror(HealthPurificationPreferences.read(prefs(remote, false), local), local);
        assertEquals(HealthPurificationConfig.DEFAULT, HealthPurificationPreferences.read(null, local));
    }
    @Test public void clearedRemoteSettingsOverridePreviouslyEnabledFallback() {
        SharedPreferences local = prefs(new HashMap<>(Map.of(HealthPurificationConfig.RELEASE_MAIN, true)), false);
        assertEquals(HealthPurificationConfig.DEFAULT, HealthPurificationPreferences.read(prefs(new HashMap<>(), false), local));
    }

    @Test public void unavailableRemoteUsesFallbackButMalformedRemoteDoesNot() {
        SharedPreferences local = prefs(new HashMap<>(Map.of(HealthPurificationConfig.RELEASE_MAIN, true)), false);
        assertTrue(HealthPurificationPreferences.read(prefs(new HashMap<>(), true), local).releaseMain());
        assertTrue(HealthPurificationPreferences.read(null, local).releaseMain());
        assertFalse(HealthPurificationPreferences.read(prefs(new HashMap<>(Map.of(HealthPurificationConfig.RELEASE_MAIN, "true")), false), local).releaseMain());
        assertEquals(HealthPurificationConfig.DEFAULT, HealthPurificationPreferences.read(null, prefs(new HashMap<>(), true)));
    }

    @Test public void mirrorPreservesRollbackJournalAndUnrelatedHostSettings() {
        Map<String, Object> data = new HashMap<>(Map.of("periodic_owned", true, "host_setting", 42));
        SharedPreferences local = prefs(data, false);
        var config = new HealthPurificationConfig(true, false, true, false, true, false, 24, 2);
        HealthPurificationPreferences.mirror(config, local);
        assertEquals(config, HealthPurificationPreferences.read(null, local));
        assertEquals(true, data.get("periodic_owned"));
        assertEquals(42, data.get("host_setting"));
        HealthPurificationPreferences.mirror(HealthPurificationConfig.DEFAULT, local);
        assertEquals(HealthPurificationConfig.DEFAULT, HealthPurificationPreferences.read(null, local));
        assertEquals(true, data.get("periodic_owned"));
    }

    private static SharedPreferences prefs(Map<String, Object> data, boolean unavailable) {
        return (SharedPreferences) Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                    if (unavailable) throw new IllegalStateException("Framework unavailable");
                    if (method.getName().equals("getAll")) return new HashMap<>(data);
                    if (method.getName().equals("edit")) {
                        Map<String, Object> pending = new HashMap<>();
                        return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                                new Class<?>[]{SharedPreferences.Editor.class}, (editor, operation, values) -> {
                                    if (operation.getName().startsWith("put")) { pending.put((String) values[0], values[1]); return editor; }
                                    if (operation.getName().equals("apply")) { data.putAll(pending); return null; }
                                    throw new UnsupportedOperationException(operation.getName());
                                });
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}

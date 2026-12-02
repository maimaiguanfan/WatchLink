package io.github.watchlink.xposed;

import android.content.SharedPreferences;
import io.github.watchlink.setup.HealthPurificationConfig;
import java.util.Map;

/** Per-process fallback: a readable remote snapshot, including absent keys, always wins. */
final class HealthPurificationPreferences {
    static HealthPurificationConfig read(SharedPreferences remote, SharedPreferences local) {
        if (remote != null) {
            try { return HealthPurificationConfig.read(remote.getAll()); }
            catch (RuntimeException ignored) { /* Framework temporarily unavailable. */ }
        }
        try { return HealthPurificationConfig.read(local == null ? Map.of() : local.getAll()); }
        catch (RuntimeException ignored) { return HealthPurificationConfig.DEFAULT; }
    }

    static void mirror(HealthPurificationConfig c, SharedPreferences local) {
        SharedPreferences.Editor editor = local.edit();
        for (String key : HealthPurificationConfig.SWITCH_KEYS) editor.putBoolean(key, c.enabled(key));
        editor.putInt(HealthPurificationConfig.CLOUD_HOURS, c.cloudHours())
                .putInt(HealthPurificationConfig.TOKEN_HOURS, c.tokenHours()).apply();
    }

    private HealthPurificationPreferences() {}
}

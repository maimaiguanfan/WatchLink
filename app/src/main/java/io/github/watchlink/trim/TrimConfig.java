package io.github.watchlink.trim;

import android.content.Context;
import io.github.watchlink.setup.HealthTrimConfig;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Live configuration view for the trim submodules. Unlike WristKit's file-backed store,
 * the state is pushed from WatchLink's RemotePreferences by {@link HealthTrimBridge}.
 */
final class TrimConfig {
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile HealthTrimConfig state = HealthTrimConfig.DEFAULT;
    private volatile Context app;

    void update(HealthTrimConfig next) {
        state = next == null ? HealthTrimConfig.DEFAULT : next;
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (Throwable ignored) {
            }
        }
    }

    void attach(Context context) {
        if (context != null) app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
    }

    Context app() {
        return app;
    }

    void addListener(Runnable listener) {
        if (listener != null) listeners.add(listener);
    }

    HealthTrimConfig state() {
        return state;
    }

    boolean isEnabled() {
        return state.enabled();
    }

    boolean layout(String key) {
        return key != null && state.layoutKeys().contains(key);
    }

    boolean layout(String key, boolean defaultValue) {
        return layout(key);
    }

    boolean isSportTabHidden(int pageId) {
        return state.sportKeys().contains("tab/" + pageId);
    }

    boolean sportItem(String itemKey) {
        return sportItem(itemKey, null, false);
    }

    /**
     * WristKit's per-item default (some banners/tails were on by default) is intentionally
     * dropped: WatchLink never hides anything until the user enables the matching group.
     */
    boolean sportItem(String itemKey, String legacyLayoutKey, boolean defaultValue) {
        HealthTrimConfig current = state;
        if (!current.enabled()) return false;
        if (itemKey != null && current.sportKeys().contains(itemKey)) return true;
        return legacyLayoutKey != null && current.layoutKeys().contains(legacyLayoutKey);
    }

    int countActiveTrimRules() {
        return state.activeRuleCount();
    }
}

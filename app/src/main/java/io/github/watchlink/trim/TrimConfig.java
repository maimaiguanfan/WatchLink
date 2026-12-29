package io.github.watchlink.trim;

import android.content.Context;
import android.view.View;
import io.github.watchlink.setup.HealthTrimCatalog;
import io.github.watchlink.setup.HealthTrimConfig;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Live configuration view for the trim submodules. Unlike WristKit's file-backed store,
 * the state is pushed from WatchLink's RemotePreferences by {@link HealthTrimBridge}.
 * Group switches act as presets; individual {@code health_trim_item.*} switches override them.
 */
final class TrimConfig {
    enum Area { HOME, SPORT, DEVICE, MINE, DETAIL, ARK, WEIGHT }
    private record Snapshot(HealthTrimConfig state, EnumSet<Area> areas) {}

    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Map<View, View.OnLayoutChangeListener> layouts = new WeakHashMap<>();
    private volatile Snapshot snapshot = new Snapshot(HealthTrimConfig.DEFAULT, EnumSet.noneOf(Area.class));
    private volatile Context app;

    void update(HealthTrimConfig next) {
        HealthTrimConfig state = next == null ? HealthTrimConfig.DEFAULT : next;
        snapshot = new Snapshot(state, activeAreas(state));
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Use effective rules, including individual overrides, rather than the preset switches. */
    private static EnumSet<Area> activeAreas(HealthTrimConfig config) {
        EnumSet<Area> areas = EnumSet.noneOf(Area.class);
        if (!config.enabled()) return areas;
        for (HealthTrimCatalog.Section section : HealthTrimCatalog.sections()) {
            for (HealthTrimCatalog.Item item : section.items) {
                boolean on = config.ruleEnabled(item.kind, item.key, item.legacyKey);
                if (item.extraKeys != null) {
                    for (String key : item.extraKeys) on |= config.layoutRule(key);
                }
                if (!on) continue;
                if (item.kind == HealthTrimCatalog.Kind.DETAIL) {
                    if (item.key.equals("HOME_RING_BUTTONS")) areas.add(Area.HOME);
                    else if (item.key.startsWith("HEART_") || item.key.startsWith("MOOD_")) areas.add(Area.ARK);
                    else if (item.key.equals("WEIGHT_TAIL")) areas.add(Area.WEIGHT);
                    else areas.add(Area.DETAIL);
                } else {
                    switch (section.page) {
                        case HealthTrimCatalog.PAGE_HOME, HealthTrimCatalog.PAGE_BOTTOM -> areas.add(Area.HOME);
                        case HealthTrimCatalog.PAGE_SPORT -> areas.add(Area.SPORT);
                        case HealthTrimCatalog.PAGE_DEVICE -> areas.add(Area.DEVICE);
                        case HealthTrimCatalog.PAGE_MINE -> areas.add(Area.MINE);
                    }
                }
            }
        }
        return areas;
    }

    boolean active(Area area) {
        return snapshot.areas().contains(area);
    }

    boolean hasRules() {
        return !snapshot.areas().isEmpty();
    }

    /** Additive per-view listeners avoid replacing the host's single hierarchy listener. */
    void observeLayout(Area area, View view, Consumer<View> action) {
        if (!active(area) || layouts.containsKey(view)) return;
        View.OnLayoutChangeListener listener = (target, l, t, r, b, ol, ot, orr, ob) -> {
            if (!active(area)) return;
            try {
                action.accept(target);
            } catch (RuntimeException | LinkageError error) {
                TrimLog.failure("LAYOUT_" + area, error);
            }
        };
        view.addOnLayoutChangeListener(listener);
        layouts.put(view, listener);
    }

    void clearObservers() {
        layouts.forEach(View::removeOnLayoutChangeListener);
        layouts.clear();
        listeners.clear();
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
        return snapshot.state();
    }

    boolean isEnabled() {
        return state().enabled();
    }

    boolean layout(String key) {
        return state().layoutRule(key);
    }

    boolean layout(String key, boolean defaultValue) {
        return layout(key);
    }

    boolean isSportTabHidden(int pageId) {
        return state().sportRule("tab/" + pageId, null);
    }

    boolean sportItem(String itemKey) {
        return sportItem(itemKey, null, false);
    }

    /**
     * WristKit's per-item default (some banners/tails were on by default) is intentionally
     * dropped: WatchLink never hides anything until the user enables the matching group or item.
     */
    boolean sportItem(String itemKey, String legacyLayoutKey, boolean defaultValue) {
        return state().sportRule(itemKey, legacyLayoutKey);
    }

    int countActiveTrimRules() {
        return state().activeRuleCount();
    }
}

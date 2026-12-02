package io.github.watchlink.xposed;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Process-local UI evidence. Tokens invalidate asynchronous cleanup across launches and rotations. */
final class HealthBackgroundState {
    private final Set<Object> visible = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Object> launching = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Object> external = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean transition;
    private boolean recreating;
    private boolean known;
    private boolean lifecycleObserved;
    private long generation;
    synchronized void settingsChanged() { generation++; }

    synchronized void created(Object activity) {
        lifecycleObserved = true;
        known = true;
        transition = false;
        recreating = false;
        external.clear(); // A Health activity took over an internal route.
        launching.add(activity);
        generation++;
    }
    synchronized void started(Object activity) {
        lifecycleObserved = true;
        known = true;
        launching.remove(activity);
        visible.add(activity);
        generation++;
    }
    synchronized void resumed(Object activity) {
        external.remove(activity);
        started(activity);
    }
    synchronized void stopped(Object activity, boolean changingConfigurations) {
        lifecycleObserved = true;
        visible.remove(activity);
        launching.remove(activity);
        // onStop can be the first callback after hot reload into an existing Activity.
        transition = false;
        recreating |= changingConfigurations;
        known = true;
        generation++;
    }
    synchronized void destroyed(Object activity) {
        lifecycleObserved = true;
        visible.remove(activity);
        launching.remove(activity);
        external.remove(activity);
        generation++;
    }
    synchronized boolean external(Object activity) {
        if (!visible.contains(activity) && !launching.contains(activity)) return false;
        external.add(activity);
        generation++;
        return true;
    }
    synchronized void cancelExternal(Object activity) { external.remove(activity); generation++; }
    synchronized boolean classify(boolean activity) {
        if (known) return false; // A real lifecycle callback supersedes historical startup metadata.
        known = true;
        transition = activity; // Activity startup is protected until its first lifecycle callback.
        generation++;
        return true;
    }
    synchronized boolean foreground() {
        return transition || recreating || !visible.isEmpty() || !launching.isEmpty() || !external.isEmpty();
    }
    synchronized boolean coldSession() { return !lifecycleObserved; }
    synchronized long revision() { return generation; }
    synchronized boolean canConfirmCached() {
        return !recreating && visible.isEmpty() && launching.isEmpty() && external.isEmpty();
    }
    /** A fresh AMS cached/no-active-service observation can replace missing/stale startup metadata.
     * Never replace a real UI, an authorization lease, or evidence collected before a new event.
     */
    synchronized boolean confirmCached(long revision) {
        if (revision != generation || !canConfirmCached()) return false;
        if (!known || transition) { known = true; transition = false; generation++; }
        return true;
    }
    synchronized long backgroundToken() { return known && !foreground() ? generation : -1; }
    synchronized boolean accepts(long token) { return token >= 0 && token == backgroundToken(); }
}

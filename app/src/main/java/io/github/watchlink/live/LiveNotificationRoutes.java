package io.github.watchlink.live;

import java.util.HashMap;
import java.util.Map;

/** Snapshot ownership for a notification generation. New posts/removals cancel the old generation. */
public final class LiveNotificationRoutes {
    public enum Route { LIVE, PENDING, NATIVE }
    private final Map<String, Route> routes = new HashMap<>();
    private boolean overflow;
    public synchronized void pending(String key) { put(key, Route.PENDING); }
    public synchronized void nativeOnly(String key) { put(key, Route.NATIVE); }
    private void put(String key, Route route) {
        if (routes.containsKey(key) || routes.size() < 512) routes.put(key, route);
        else overflow = true;
    }
    public synchronized void admitted(String key) { routes.remove(key); }
    public synchronized void cancel(String key) { routes.remove(key); }
    public synchronized Route route(String key) { return routes.getOrDefault(key, Route.LIVE); }
    // An untracked native fallback cannot safely be taken over by a snapshot.
    public synchronized boolean snapshotAllowed() { return !overflow; }
}

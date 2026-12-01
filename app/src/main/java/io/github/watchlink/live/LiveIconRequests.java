package io.github.watchlink.live;

import java.util.HashMap;
import java.util.Map;

/** Worker-confined bounded trigger ledger. A completed trigger is NOT a device acknowledgement. */
public final class LiveIconRequests {
    public static final int CAPACITY = 64;
    private record Attempt(int count, long retryAt, boolean pending, boolean triggered) {}
    private final Map<String, Attempt> entries = new HashMap<>();

    public boolean begin(String pkg, long now) {
        Attempt old = entries.get(pkg);
        if (old != null && (old.pending || old.triggered || old.count >= 3 || now < old.retryAt)) return false;
        if (old == null && entries.size() >= CAPACITY) return false;
        entries.put(pkg, new Attempt(old == null ? 1 : old.count + 1, 0, true, false));
        return true;
    }

    public void complete(String pkg, boolean triggered, long now) {
        Attempt old = entries.get(pkg);
        if (old != null) entries.put(pkg, new Attempt(old.count, now + 30_000L, false, triggered));
    }

    public void clear() { entries.clear(); }
}

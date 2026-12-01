package io.github.watchlink.live;

import java.util.HashSet;
import java.util.Set;

/** Prevents a delayed snapshot from undoing live events observed since the request. */
public final class LiveRefreshSession {
    private final String token;
    private final long started;
    private final Set<String> changed = new HashSet<>();
    private boolean overflow;
    public LiveRefreshSession(String token, long started) { this.token = token; this.started = started; }
    public void changed(String key) {
        if (changed.size() >= 128) overflow = true;
        else changed.add(key);
    }
    public boolean accepts(String reply, long now) {
        return !overflow && token.equals(reply) && now >= started && now - started < 15_000L;
    }
    public boolean untouched(String key) { return !changed.contains(key); }
    public Set<String> changedKeys() { return Set.copyOf(changed); }
}

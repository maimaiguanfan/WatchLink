package io.github.watchlink.notify;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bounded, process-local notification identities. Submission is not a watch acknowledgement. */
public final class NotificationRemovalLedger {
    public static final int LIMIT = 256;
    private static final long TTL = 24 * 60 * 60_000L;
    public record Identity(String key, String pkg, int id, long postTime, int type,
                           String channel, String category) {
        // Never expose notification keys (which can contain tags or account identifiers) in logs.
        @Override public String toString() { return "NotificationIdentity"; }
    }
    private static final class State {
        final long postTime;
        final int id;
        boolean removed;
        long touched;
        final Map<Integer, Identity> submitted = new LinkedHashMap<>();
        State(int id, long postTime, long now) { this.id = id; this.postTime = postTime; touched = now; }
    }
    private final Map<String, State> states = new LinkedHashMap<>();
    private String target;

    /** Connection epochs deliberately invalidate deliveries even when reconnecting to the same watch. */
    public synchronized void target(String next) {
        if (!java.util.Objects.equals(target, next)) {
            target = next;
            for (State state : states.values()) state.submitted.clear();
        }
    }
    private State state(String key, int id, long postTime, long now) {
        states.entrySet().removeIf(e -> now - e.getValue().touched >= TTL);
        if (key == null || key.isEmpty() || key.length() > 1024 || postTime <= 0) return null;
        State old = states.get(key);
        if (old != null && (old.postTime > postTime || (old.postTime == postTime && old.id != id))) return null;
        if (old == null || old.postTime < postTime) {
            old = new State(id, postTime, now);
            states.put(key, old);
        }
        old.touched = now;
        while (states.size() > LIMIT) states.remove(states.keySet().iterator().next());
        return old;
    }
    public synchronized boolean source(String key, int id, long postTime, boolean removed, long now) {
        State state = state(key, id, postTime, now);
        if (state == null) return false;
        // A delayed duplicate posted event must not resurrect an already removed generation.
        state.removed |= removed;
        return true;
    }
    public synchronized boolean removed(String key, long postTime) {
        State state = states.get(key);
        return state != null && (state.postTime > postTime || (state.postTime == postTime && state.removed));
    }
    public synchronized void submitted(Identity identity, String device, long now) {
        if (device == null || !device.equals(target)) return;
        State state = state(identity.key(), identity.id(), identity.postTime(), now);
        if (state != null && state.submitted.size() < 4) state.submitted.put(identity.type(), identity);
    }
    public synchronized List<Identity> pending(String key, long postTime, String device, long now) {
        if (device == null || !device.equals(target)) return List.of();
        State state = states.get(key);
        if (state == null || !state.removed || state.postTime != postTime || now - state.touched >= TTL) return List.of();
        return new ArrayList<>(state.submitted.values());
    }
    public synchronized Identity nativeIdentity(String key, String pkg, int id, int type, String device) {
        if (device == null || !device.equals(target)) return null;
        State state = states.get(key);
        Identity identity = state == null ? null : state.submitted.get(type);
        return identity != null && identity.id() == id && identity.pkg().equals(pkg) ? identity : null;
    }
    public synchronized boolean canDelete(Identity identity, String device, long now) {
        return pending(identity.key(), identity.postTime(), device, now).contains(identity);
    }
    public synchronized void deleted(Identity identity, String device) {
        if (device == null || !device.equals(target)) return;
        State state = states.get(identity.key());
        if (state != null && identity.equals(state.submitted.get(identity.type()))) state.submitted.remove(identity.type());
    }
    public synchronized void clear() { states.clear(); target = null; }
    public synchronized int size() { return states.size(); }
}

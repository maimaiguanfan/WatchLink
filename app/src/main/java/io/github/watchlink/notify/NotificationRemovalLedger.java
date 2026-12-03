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
        long postTime;
        final int id;
        boolean removed;
        long touched;
        final Map<Integer, Identity> submitted = new LinkedHashMap<>();
        final Map<Integer, Integer> attempts = new LinkedHashMap<>();
        State(int id, long postTime, long now) { this.id = id; this.postTime = postTime; touched = now; }
    }
    private final Map<String, State> states = new LinkedHashMap<>();
    private String target;
    private long submissionRevision;
    private long sourceSession;

    /** Connection epochs deliberately invalidate deliveries even when reconnecting to the same watch. */
    public synchronized void target(String next) {
        // Initial discovery may finish after the first native send. It is safe to
        // adopt that send; an observed disconnect or switch must fence it out.
        if (next == null || target != null && !java.util.Objects.equals(target, next)) submissionRevision++;
        if (!java.util.Objects.equals(target, next)) {
            target = next;
            for (State state : states.values()) { state.submitted.clear(); state.attempts.clear(); }
        }
    }
    public synchronized long submissionRevision() { return submissionRevision; }

    /** Daemon restarts don't invalidate sends witnessed by this still-running PhoneService. */
    public synchronized boolean sourceSession(long session) {
        if (session <= 0 || session < sourceSession) return false;
        sourceSession = session;
        return true;
    }

    /** Worker-side adoption after validating the actual native destination. */
    public synchronized boolean submitted(Identity identity, String device, long revision, long now) {
        if (revision != submissionRevision || device == null || !device.equals(target)) return false;
        submitted(identity, device, now);
        State state = states.get(identity.key());
        return state != null && identity.equals(state.submitted.get(identity.type()));
    }
    private State state(String key, int id, long postTime, long now) {
        states.entrySet().removeIf(e -> now - e.getValue().touched >= TTL);
        if (key == null || key.isEmpty() || key.length() > 1024 || postTime <= 0) return null;
        State old = states.get(key);
        if (old != null && (old.postTime > postTime || old.id != id)) return null;
        if (old == null) {
            old = new State(id, postTime, now);
            states.put(key, old);
        } else if (old.postTime < postTime) {
            // A phone-only update is not proof that the old notification disappeared on the watch.
            old.postTime = postTime;
            old.removed = false;
            old.attempts.clear();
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
        State current = states.get(identity.key());
        // An older send can finish after a newer, filtered source update. Keep that real delivery.
        long sourceTime = current == null ? identity.postTime() : Math.max(current.postTime, identity.postTime());
        State state = state(identity.key(), identity.id(), sourceTime, now);
        if (state == null) return;
        Identity previous = state.submitted.get(identity.type());
        if (previous != null && previous.postTime() > identity.postTime()) return;
        if (previous != null || state.submitted.size() < 4) {
            state.submitted.put(identity.type(), identity);
            if (!identity.equals(previous)) state.attempts.remove(identity.type());
        }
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
        return canDelete(identity, identity.postTime(), device, now);
    }
    public synchronized boolean canDelete(Identity identity, long sourceGeneration, String device, long now) {
        return pending(identity.key(), sourceGeneration, device, now).contains(identity);
    }
    public synchronized long removedGeneration(String key) {
        State state = states.get(key);
        return state != null && state.removed ? state.postTime : 0;
    }
    /** Retry only witnessed removals with budget left in the same connection. */
    public synchronized Map<String, Long> pendingRemovals(String device, long now) {
        Map<String, Long> result = new LinkedHashMap<>();
        if (device == null || !device.equals(target)) return result;
        for (var entry : states.entrySet()) {
            State state = entry.getValue();
            if (!state.removed || now - state.touched >= TTL) continue;
            for (int type : state.submitted.keySet()) {
                if (state.attempts.getOrDefault(type, 0) < 2) {
                    result.put(entry.getKey(), state.postTime);
                    break;
                }
            }
        }
        return result;
    }
    /** At most two precise submissions per source generation and route, including failures. */
    public synchronized boolean beginAttempt(Identity identity, long sourceGeneration, String device, long now) {
        if (!canDelete(identity, sourceGeneration, device, now)) return false;
        State state = states.get(identity.key());
        int count = state.attempts.getOrDefault(identity.type(), 0);
        if (count >= 2) return false;
        state.attempts.put(identity.type(), count + 1);
        return true;
    }
    public synchronized void clear() { states.clear(); target = null; submissionRevision++; }
    public synchronized int size() { return states.size(); }
}

package io.github.watchlink.notify;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bounded, single-owner handoff. A late peer cannot claim a notification already returned to native. */
public final class NotificationHandoff<T> {
    private record Pending<T>(String key, String session, T value, long deadline) {}
    private final Map<Long, Pending<T>> pending = new LinkedHashMap<>();
    private final int capacity;
    private final long timeoutMs;
    private final long leaseMs;
    private long sequence;
    private String session;
    private long readyUntil;
    private boolean closed;

    public NotificationHandoff(int capacity, long timeoutMs, long leaseMs) {
        if (capacity <= 0 || timeoutMs <= 0 || leaseMs < timeoutMs) throw new IllegalArgumentException();
        this.capacity = capacity;
        this.timeoutMs = timeoutMs;
        this.leaseMs = leaseMs;
    }

    /** Session changes and explicit unavailability return unclaimed notifications to their owner. */
    public synchronized List<T> updatePeer(String next, boolean ready, long now) {
        if (closed) return List.of();
        List<T> released = new ArrayList<>();
        if (!ready || next == null) released = drain();
        else {
            // An offer made without a fresh lease can be accepted by the newly confirmed peer.
            var it = pending.values().iterator();
            while (it.hasNext()) {
                Pending<T> item = it.next();
                if (item.session() != null && !item.session().equals(next)) {
                    released.add(item.value());
                    it.remove();
                }
            }
        }
        session = ready ? next : null;
        readyUntil = session == null ? 0 : now + leaseMs;
        return released;
    }

    public synchronized boolean isReady(long now) {
        return !closed && session != null && now >= 0 && now < readyUntil;
    }

    public synchronized String session(long token) {
        Pending<T> item = pending.get(token);
        return item == null ? null : item.session();
    }

    /** Zero means the caller retains ownership and must use the native path. */
    public synchronized long offer(String key, T value, long now) {
        if (closed || key == null || value == null) return 0;
        remove(key); // A newer Android update supersedes its pending predecessor.
        if (pending.size() >= capacity) return 0;
        long token = ++sequence;
        pending.put(token, new Pending<>(key, isReady(now) ? session : null, value, now + timeoutMs));
        return token;
    }

    public synchronized T claim(long token, String peer, long now) {
        Pending<T> item = pending.get(token);
        if (closed || item == null || peer == null || peer.isEmpty() || now >= item.deadline()
                || (item.session() != null && !item.session().equals(peer))) return null;
        pending.remove(token);
        return item.value();
    }

    public synchronized T release(long token) {
        Pending<T> item = pending.remove(token);
        return item == null ? null : item.value();
    }

    public synchronized boolean contains(long token) { return pending.containsKey(token); }

    /** Dismissal cancels both late claims and native fallback. */
    public synchronized void remove(String key) {
        pending.values().removeIf(item -> item.key().equals(key));
    }

    public synchronized List<T> drain() {
        List<T> out = new ArrayList<>();
        for (Pending<T> item : pending.values()) out.add(item.value());
        pending.clear();
        return out;
    }

    public synchronized List<T> close() {
        closed = true;
        session = null;
        return drain();
    }
}

package io.github.watchlink.live;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Submission state, independent of capture deduplication. All times are monotonic. */
public final class LiveWindowDelivery {
    public static final int MAX_ENTRIES = 64;
    public static final int MAX_ATTEMPTS = 4;
    private static final long RETAIN_MS = LiveWindowTracker.DEFAULT_ORPHAN_TIMEOUT_MS;
    public record Attempt(String key, long revision, LiveWindowPayload payload) {}
    private static final class Entry {
        LiveWindowPayload desired;
        String submitted;
        long revision, due, seen;
        int attempts;
        boolean pending, needsConfirmation;
    }
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private long revision;
    private boolean connected = true;

    public boolean offer(LiveWindowPayload payload, long now) {
        if (payload.operation() != LiveWindowPayload.OP_CLOSE) entries.remove(retirementKey(payload));
        return offer(payload, now, payload.stableKey());
    }

    /** Keep both old proxy and business-package closures when their source key is identical. */
    public boolean offerRetirement(LiveWindowPayload payload, long now) {
        Entry old = entries.get(payload.stableKey());
        if (old != null && old.desired.packageName().equals(payload.packageName())) entries.remove(payload.stableKey());
        return offer(payload.withOperation(LiveWindowPayload.OP_CLOSE), now, retirementKey(payload));
    }

    private static String retirementKey(LiveWindowPayload p) {
        return "retire:" + p.packageName() + ":" + p.stableKey();
    }

    private boolean offer(LiveWindowPayload payload, long now, String queueKey) {
        Entry e = entries.get(queueKey);
        if (e == null) {
            prune(now);
            if (entries.size() >= MAX_ENTRIES) return false;
            e = new Entry(); entries.put(queueKey, e);
        }
        boolean close = payload.operation() == LiveWindowPayload.OP_CLOSE;
        boolean changed = e.desired == null || close != (e.desired.operation() == LiveWindowPayload.OP_CLOSE)
                || !payload.contentFingerprint().equals(e.desired.contentFingerprint());
        if (changed) {
            e.revision = ++revision; e.attempts = 0; e.due = now;
        }
        e.desired = payload; e.seen = now;
        e.pending = close || !payload.contentFingerprint().equals(e.submitted);
        if (close) {
            e.needsConfirmation = false;
            if (e.attempts >= MAX_ATTEMPTS) { e.attempts = 0; e.due = now; }
        }
        return true;
    }

    /** Fresh source input replaces an older retry, including a throttled capture update. */
    public void confirm(LiveWindowPayload payload, long now) {
        if (payload.operation() == LiveWindowPayload.OP_CLOSE) return;
        entries.remove(retirementKey(payload));
        Entry e = entries.get(payload.stableKey());
        if (e == null) return;
        // Reusing a key after CLOSE is a new occurrence; its old CLOSE must not run later.
        boolean reopening = e.desired.operation() == LiveWindowPayload.OP_CLOSE;
        if (reopening || (connected && e.needsConfirmation)) {
            e.submitted = null; e.needsConfirmation = false;
            e.revision = ++revision; e.attempts = 0; e.due = now;
            e.pending = true;
        }
        if (e.pending || e.needsConfirmation) {
            offer(payload, now);
            if (e.attempts >= MAX_ATTEMPTS) { e.attempts = 0; e.due = now; }
        }
        e.seen = now;
    }

    public void connection(boolean value, long now) {
        if (connected == value) return;
        connected = value;
        for (Entry e : entries.values()) {
            e.revision = ++revision;
            if (e.desired.operation() != LiveWindowPayload.OP_CLOSE) {
                // Never replay an open from pre-disconnect memory without source confirmation.
                e.needsConfirmation = true;
            } else if (value) { e.attempts = 0; e.due = now; }
        }
    }

    public List<Attempt> due(long now) {
        List<Attempt> result = new ArrayList<>();
        if (!connected) return result;
        // Clean up terminated instances before creating/updating cards.
        for (boolean closing : new boolean[]{true, false}) {
            for (var item : entries.entrySet()) {
                Entry e = item.getValue();
                if (!e.pending || e.needsConfirmation || e.attempts >= MAX_ATTEMPTS || now < e.due
                        || closing != (e.desired.operation() == LiveWindowPayload.OP_CLOSE)) continue;
                LiveWindowPayload p = e.desired;
                if (!closing) p = p.withOperation(e.submitted == null ? LiveWindowPayload.OP_CREATE : LiveWindowPayload.OP_UPDATE);
                result.add(new Attempt(item.getKey(), e.revision, p));
            }
        }
        return result;
    }

    public void complete(Attempt attempt, boolean submitted, long now) {
        Entry e = entries.get(attempt.key());
        if (e == null || e.revision != attempt.revision()) return;
        if (submitted) {
            if (attempt.payload().operation() == LiveWindowPayload.OP_CLOSE) entries.remove(attempt.key());
            else { e.submitted = attempt.payload().contentFingerprint(); e.pending = false; e.attempts = 0; }
        } else {
            e.attempts++;
            e.due = now + (1_000L << Math.min(2, e.attempts - 1));
        }
    }

    public long nextDelay(long now) {
        if (!connected) return -1;
        long delay = Long.MAX_VALUE;
        for (Entry e : entries.values()) {
            if (e.pending && !e.needsConfirmation && e.attempts < MAX_ATTEMPTS)
                delay = Math.min(delay, Math.max(0, e.due - now));
        }
        // A failed journal handoff must remain eligible for another attempt.
        if (delay == Long.MAX_VALUE && !exhaustedClosures().isEmpty()) return 300_000L;
        return delay == Long.MAX_VALUE ? -1 : delay;
    }

    public void prune(long now) {
        entries.values().removeIf(e -> (e.desired.operation() == LiveWindowPayload.OP_CLOSE || e.needsConfirmation)
                && e.attempts < MAX_ATTEMPTS && now - e.seen >= RETAIN_MS);
    }
    public void requireConfirmation(String key) {
        Entry e = entries.get(key);
        if (e != null && e.desired.operation() != LiveWindowPayload.OP_CLOSE) e.needsConfirmation = true;
    }
    public boolean canAdmit(String key, int reserve, long now) {
        prune(now);
        return entries.size() + reserve - (entries.containsKey(key) ? 1 : 0) <= MAX_ENTRIES;
    }
    public int size() { return entries.size(); }
    public boolean pending(String key) { Entry e = entries.get(key); return e != null && e.pending; }
    public List<Attempt> exhaustedClosures() {
        List<Attempt> result = new ArrayList<>();
        for (var item : entries.entrySet()) {
            Entry e = item.getValue();
            if (e.pending && e.desired.operation() == LiveWindowPayload.OP_CLOSE && e.attempts >= MAX_ATTEMPTS)
                result.add(new Attempt(item.getKey(), e.revision, e.desired));
        }
        return result;
    }
    public void clear() { entries.clear(); }
}

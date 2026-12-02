package io.github.watchlink.live;

import java.util.HashSet;
import java.util.Set;

/** Prevents a delayed snapshot from undoing live events observed since the request. */
public final class LiveRefreshSession {
    public record Snapshot(java.util.List<LiveWindowPayload> payloads, Set<String> retained,
                           boolean complete, int page, int pages) {
        public Snapshot { payloads = java.util.List.copyOf(payloads); retained = Set.copyOf(retained); }
        public Snapshot(java.util.List<LiveWindowPayload> payloads, Set<String> retained, boolean complete) {
            this(payloads, retained, complete, 0, 1);
        }
    }
    private final String token;
    private final long started;
    private final Set<String> changed = new HashSet<>();
    private boolean overflow;
    private final java.util.Map<String, Long> observations = new java.util.HashMap<>();
    public LiveRefreshSession(String token, long started) { this.token = token; this.started = started; }
    public long started() { return started; }
    public void changed(String key) {
        if (changed.size() >= 128) overflow = true;
        else changed.add(key);
    }
    public void changed(LiveWindowPayload p) {
        changed(p.stableKey());
        if (!overflow) observations.merge(p.stableKey(), p.observedElapsed(), Math::max);
    }
    public boolean mayApply(LiveWindowPayload p) {
        return untouched(p.stableKey()) || p.observedElapsed() > observations.getOrDefault(p.stableKey(), Long.MAX_VALUE);
    }
    private final java.util.Map<Integer, Snapshot> pages = new java.util.HashMap<>();
    private int expectedPages;
    public Snapshot collect(Snapshot page) {
        if (overflow || page.pages() < 1 || page.pages() > 4 || page.page() < 0 || page.page() >= page.pages()) return null;
        if (expectedPages != 0 && expectedPages != page.pages()) { overflow = true; return null; }
        expectedPages = page.pages();
        Snapshot previous = pages.putIfAbsent(page.page(), page);
        if (previous != null && !previous.equals(page)) { overflow = true; return null; }
        if (pages.size() != expectedPages) return null;
        java.util.List<LiveWindowPayload> payloads = new java.util.ArrayList<>();
        for (int i = 0; i < expectedPages; i++) {
            var part = pages.get(i);
            if (part.complete() != page.complete() || !part.retained().equals(page.retained())) { overflow = true; return null; }
            payloads.addAll(part.payloads());
        }
        if (payloads.size() > 128) { overflow = true; return null; }
        return new Snapshot(java.util.List.copyOf(payloads), page.retained(), page.complete());
    }
    public boolean accepts(String reply, long now) {
        return !overflow && token.equals(reply) && now >= started && now - started < 15_000L;
    }
    public boolean untouched(String key) { return !changed.contains(key); }
    public Set<String> changedKeys() { return Set.copyOf(changed); }
}

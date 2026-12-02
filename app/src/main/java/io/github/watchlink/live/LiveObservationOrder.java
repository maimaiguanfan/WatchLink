package io.github.watchlink.live;

import java.util.LinkedHashMap;
import java.util.Map;

/** Per-source capture order; native close identities and source aliases remain separate. */
public final class LiveObservationOrder {
    private record Presence(java.util.Set<String> keys, long started) {}
    private final Map<String, Presence> snapshots = new java.util.HashMap<>();
    public void snapshot(String source, java.util.Set<String> present, long started) {
        snapshots.put(source, new Presence(java.util.Set.copyOf(present), started));
    }
    private final Map<String, Long> latest = new LinkedHashMap<>();
    public boolean isCurrent(LiveWindowPayload p) {
        if (p.observedElapsed() < 0) return true; // Locally generated controls/tests.
        Presence snapshot = snapshots.get(p.source());
        if (!p.isGameFlashback() && p.operation() != LiveWindowPayload.OP_CLOSE && snapshot != null
                && p.observedElapsed() <= snapshot.started && !snapshot.keys.contains(p.stableKey())) return false;
        return p.observedElapsed() >= latest.getOrDefault(p.source() + ":" + p.stableKey(), -1L);
    }
    public boolean accept(LiveWindowPayload p) {
        if (!isCurrent(p)) return false;
        if (p.observedElapsed() < 0) return true;
        String key = p.source() + ":" + p.stableKey();
        latest.remove(key); latest.put(key, p.observedElapsed());
        while (latest.size() > 512) latest.remove(latest.keySet().iterator().next());
        return true;
    }
    public void clear() { latest.clear(); snapshots.clear(); }
}

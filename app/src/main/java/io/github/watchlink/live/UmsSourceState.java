package io.github.watchlink.live;

import java.util.*;

/** Worker-confined UMS identities. A type is a category, never an instance identifier. */
public final class UmsSourceState {
    public record Selector(int type, String widget) {
        public Selector { widget = widget == null ? "" : widget; }
    }
    public record Snapshot(List<LiveWindowPayload> payloads, Set<String> retained, boolean complete) {}
    private static final int LIMIT = 128;
    private static final class Push {
        Selector selector;
        LiveWindowPayload payload;
        String decision;
        String decisionAtPush;
        long seen;
        Push(Selector selector, LiveWindowPayload payload, long now) {
            this.selector = selector; this.payload = payload; seen = now;
        }
    }
    private final Map<String, Push> pushes = new LinkedHashMap<>();
    private final Map<String, LiveWindowPayload> decisions = new LinkedHashMap<>();
    private final Set<String> retired = new HashSet<>();

    public LiveWindowPayload push(Selector selector, LiveWindowPayload payload, long now) {
        Push p = pushes.get(payload.stableKey());
        if (p == null) {
            if (pushes.size() >= LIMIT) return null;
            p = new Push(selector, payload, now); pushes.put(payload.stableKey(), p);
        } else {
            if (!p.payload.taskIdentity().equals(payload.taskIdentity())) p.decision = null;
            p.selector = selector; p.payload = payload; p.seen = now;
        }
        // Fully identified decisions can be forwarded immediately; unidentified UI templates only
        // invalidate the provider snapshot. They must not create a second, uncloseable watch card.
        if (!payload.stableKey().contains("ums:push:")) p.decision = payload.stableKey();
        bind(p);
        if (p.decision == null && !payload.isGameFlashback()) return null;
        LiveWindowPayload baseline = decisions.get(p.decision);
        p.decisionAtPush = baseline == null ? null : baseline.contentFingerprint();
        return payload.withStableKey(p.decision == null ? payload.stableKey() : p.decision);
    }

    private void bind(Push push) {
        if (decisions.containsKey(push.payload.stableKey())) { push.decision = push.payload.stableKey(); return; }
        if (push.decision != null) return;
        LiveWindowPayload match = null;
        for (LiveWindowPayload row : decisions.values()) {
            if (!sameTask(push.payload, row)) continue;
            if (match != null) return; // Ambiguity is not evidence for merging two orders.
            match = row;
        }
        if (match != null) {
            push.decision = match.stableKey();
            retired.add(push.payload.stableKey());
        }
    }
    public static boolean sameTask(LiveWindowPayload a, LiveWindowPayload b) {
        if (!a.packageName().equals(b.packageName()) || !a.businessKind().equals(b.businessKind())) return false;
        if (!a.taskIdentity().isEmpty() || !b.taskIdentity().isEmpty())
            return !a.taskIdentity().isEmpty() && a.taskIdentity().equals(b.taskIdentity());
        if (!a.pickupIdentity().isEmpty() || !b.pickupIdentity().isEmpty())
            return !a.pickupIdentity().isEmpty() && a.pickupIdentity().equals(b.pickupIdentity());
        // Text/ETA similarity alone cannot establish that two simultaneous orders are the same.
        return a.stableKey().equals(b.stableKey());
    }
    public Snapshot scan(List<LiveWindowPayload> rows, Set<String> unknown, boolean complete, long now) {
        if (complete) decisions.clear();
        for (LiveWindowPayload p : rows) {
            if (decisions.size() < LIMIT || decisions.containsKey(p.stableKey())) decisions.put(p.stableKey(), p);
            else complete = false;
        }
        Map<String, LiveWindowPayload> result = new LinkedHashMap<>();
        for (LiveWindowPayload p : rows) result.put(p.stableKey(), p);
        Map<String, Long> selectedPushTimes = new HashMap<>();
        Iterator<Push> it = pushes.values().iterator();
        while (it.hasNext()) {
            Push p = it.next(); bind(p);
            LiveWindowPayload current = decisions.get(p.decision);
            if (current != null && !sameTask(p.payload, current)) { it.remove(); continue; }
            if (now - p.seen >= LiveWindowTracker.DEFAULT_ORPHAN_TIMEOUT_MS
                    || (complete && p.decision != null && !result.containsKey(p.decision) && !unknown.contains(p.decision))) {
                it.remove(); continue;
            }
            // A live push can precede the provider update. Re-reading the unchanged row is not
            // evidence that its old template is newer; a genuinely changed row ends this hold.
            LiveWindowPayload row = decisions.get(p.decision);
            if (p.decisionAtPush != null && row != null) {
                if (!p.decisionAtPush.equals(row.contentFingerprint())) p.decisionAtPush = null;
                else if (result.containsKey(p.decision) && p.seen >= selectedPushTimes.getOrDefault(p.decision, Long.MIN_VALUE)) {
                    result.put(p.decision, p.payload.withStableKey(p.decision));
                    selectedPushTimes.put(p.decision, p.seen);
                }
            }
            // A mapped push is represented by its authoritative decision row, including its removal.
            if (p.decision == null && p.payload.isGameFlashback()) result.putIfAbsent(p.payload.stableKey(), p.payload);
            else if (p.decision != null && !result.containsKey(p.decision) && !complete) unknown.add(p.decision);
        }
        Set<String> retained = new HashSet<>(unknown);
        retained.addAll(result.keySet());
        return new Snapshot(List.copyOf(result.values()), Set.copyOf(retained), complete);
    }
    public Set<String> remove(Selector selector) {
        List<Push> matches = new ArrayList<>();
        for (Push p : pushes.values()) if (p.selector.equals(selector)) matches.add(p);
        if (matches.size() != 1) return Set.of(); // Removal lacks cardId; a shared type/widget must be reconciled.
        Push p = matches.get(0); pushes.remove(p.payload.stableKey());
        return Set.of(p.decision == null ? p.payload.stableKey() : p.decision);
    }
    public Set<String> takeRetired() { Set<String> keys = Set.copyOf(retired); retired.clear(); return keys; }
    public void clearGroup(boolean games) {
        pushes.values().removeIf(p -> p.payload.isGameFlashback() == games);
        decisions.values().removeIf(p -> p.isGameFlashback() == games);
        retired.removeIf(key -> key.startsWith(LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX) == games);
    }
    public void clear() { pushes.clear(); decisions.clear(); retired.clear(); }
}

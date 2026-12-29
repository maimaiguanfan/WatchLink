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
        boolean observedInDecision;
        Push(Selector selector, LiveWindowPayload payload, long now) {
            this.selector = selector; this.payload = payload; seen = now;
        }
    }
    private final Map<String, Push> pushes = new LinkedHashMap<>();
    private final Map<String, LiveWindowPayload> decisions = new LinkedHashMap<>();
    private record Tombstone(LiveWindowPayload removed, long until) {}
    private final Map<String, Tombstone> tombstones = new LinkedHashMap<>();
    private static final long PUSH_VISIBILITY_GRACE_MS = 5_000L;
    // Only a new, identified push can renew this lease. Re-reading an empty provider cannot.
    static final long ORDER_PUSH_TIMEOUT_MS = 5 * 60_000L;
    private static final long DELETE_HOLD_MS = 30_000L;
    public boolean known(String key) {
        return tombstones.containsKey(key) || decisions.containsKey(key) || pushes.containsKey(key)
                || pushes.values().stream().anyMatch(p -> key.equals(p.decision));
    }
    private static boolean sameGeneration(LiveWindowPayload a, LiveWindowPayload b) {
        return a.packageName().equals(b.packageName()) && a.businessKind().equals(b.businessKind())
                && a.taskIdentity().equals(b.taskIdentity()) && a.deliveryIdentity().equals(b.deliveryIdentity())
                && a.pickupIdentity().equals(b.pickupIdentity());
    }
    private final Set<String> retired = new HashSet<>();

    private static boolean identifiedDelivery(LiveWindowPayload p) {
        return LiveWindowPayload.SOURCE_UMS.equals(p.source()) && LiveDeliverySources.eligible(p)
                && PantanalFluidParser.isConcretePackage(p.packageName())
                && (DeliveryIdentity.valid(p.deliveryIdentity())
                || !p.stableKey().startsWith("ums:push:") && DeliveryIdentity.valid(p.taskIdentity()));
    }

    private static boolean awaitingOrderRow(Push push) {
        return !push.observedInDecision && identifiedDelivery(push.payload)
                && (push.decision != null || push.payload.stableKey().startsWith("ums:push:order:"));
    }

    private boolean freeUnboundSlot() {
        // A template that never qualified for display has no watch card to retire.
        Iterator<Push> it = pushes.values().iterator();
        while (it.hasNext()) {
            Push p = it.next();
            if (p.decision == null && !p.payload.isGameFlashback() && !awaitingOrderRow(p)) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    public long nextOrderExpiryDelay(long now) {
        long delay = Long.MAX_VALUE;
        for (Push p : pushes.values()) {
            if (awaitingOrderRow(p))
                delay = Math.min(delay, ORDER_PUSH_TIMEOUT_MS - (now - p.seen));
        }
        return delay == Long.MAX_VALUE ? -1L : Math.max(0, delay);
    }

    public LiveWindowPayload push(Selector selector, LiveWindowPayload payload, long now) {
        // A real subsequent push is a new observation, unlike a reread of an unchanged database row.
        tombstones.remove(payload.stableKey());
        retired.remove(payload.stableKey());
        if (DeliveryIdentity.valid(payload.deliveryIdentity()))
            tombstones.remove("ums:push:order:" + payload.deliveryIdentity());
        Push p = pushes.get(payload.stableKey());
        if (p == null) {
            if (pushes.size() >= LIMIT && !freeUnboundSlot()) return null;
            p = new Push(selector, payload, now); pushes.put(payload.stableKey(), p);
        } else {
            if (!sameTask(p.payload, payload)) {
                p.decision = null;
                p.observedInDecision = false;
                p.decisionAtPush = null;
            }
            p.selector = selector; p.payload = payload; p.seen = now;
        }
        // Fully identified decisions can be forwarded immediately; unidentified UI templates only
        // invalidate the provider snapshot. They must not create a second, uncloseable watch card.
        if (p.decision == null && !payload.stableKey().contains("ums:push:")) p.decision = payload.stableKey();
        bind(p);
        if (p.decision != null) tombstones.remove(p.decision);
        LiveWindowPayload baseline = decisions.get(p.decision);
        p.observedInDecision = baseline != null && sameTask(payload, baseline);
        if (p.decision == null && !payload.isGameFlashback() && !awaitingOrderRow(p)) return null;
        p.decisionAtPush = baseline == null ? null : baseline.contentFingerprint();
        return payload.withStableKey(p.decision == null ? payload.stableKey() : p.decision);
    }

    private void bind(Push push) {
        if (decisions.containsKey(push.payload.stableKey())) { push.decision = push.payload.stableKey(); return; }
        // A predicted instance can be replaced by a different provider key. Only an exact
        // order match may move it, and a decision already observed owns its removal.
        if (push.decision != null && (push.observedInDecision || !identifiedDelivery(push.payload)
                || !DeliveryIdentity.valid(push.payload.deliveryIdentity()))) return;
        LiveWindowPayload match = null;
        for (LiveWindowPayload row : decisions.values()) {
            if (!sameTask(push.payload, row) || push.decision != null
                    && !push.payload.deliveryIdentity().equals(row.deliveryIdentity())) continue;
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
        return scan(rows, unknown, Set.of(), complete, now);
    }
    public Snapshot scan(List<LiveWindowPayload> rows, Set<String> unknown, Set<String> withdrawn,
                         boolean complete, long now) {
        Set<String> unknownKeys = new HashSet<>(unknown);
        Set<String> present = new HashSet<>();
        for (LiveWindowPayload p : rows) present.add(p.stableKey());
        boolean authoritative = complete;
        tombstones.entrySet().removeIf(e -> now >= e.getValue().until
                || authoritative && !identifiedDelivery(e.getValue().removed)
                && !present.contains(e.getKey()) && !unknownKeys.contains(e.getKey()));
        List<LiveWindowPayload> accepted = new ArrayList<>();
        for (LiveWindowPayload p : rows) {
            Tombstone t = tombstones.get(p.stableKey());
            // A withdrawn push can still arrive in the next provider result under the service key.
            if (t == null && DeliveryIdentity.valid(p.deliveryIdentity()))
                t = tombstones.get("ums:push:order:" + p.deliveryIdentity());
            if (t != null && sameGeneration(t.removed, p)) { unknownKeys.remove(p.stableKey()); continue; }
            tombstones.remove(p.stableKey()); accepted.add(p);
        }
        unknownKeys.removeAll(tombstones.keySet());
        rows = accepted;
        if (complete) {
            for (String key : withdrawn) {
                if (present.contains(key)) continue;
                unknownKeys.remove(key);
                LiveWindowPayload previous = decisions.remove(key);
                if (previous != null) rememberRemoval(key, previous, now);
            }
        }
        if (complete) decisions.keySet().removeIf(key -> !unknownKeys.contains(key));
        for (LiveWindowPayload p : rows) {
            if (decisions.size() < LIMIT || decisions.containsKey(p.stableKey())) decisions.put(p.stableKey(), p);
            else complete = false;
        }
        Map<String, LiveWindowPayload> result = new LinkedHashMap<>();
        for (LiveWindowPayload p : rows) result.put(p.stableKey(), p);
        Map<String, Long> selectedPushTimes = new HashMap<>();
        Iterator<Push> it = pushes.values().iterator();
        while (it.hasNext()) {
            Push p = it.next();
            bind(p);
            LiveWindowPayload current = decisions.get(p.decision);
            // An inactive/terminal row is a withdrawal, unlike a provider that has not caught up.
            // A live row for the same key takes precedence over an older inactive duplicate.
            if (complete && p.decision != null && withdrawn.contains(p.decision) && !present.contains(p.decision)) {
                rememberRemoval(p.decision, p.payload, now);
                retired.add(p.decision);
                it.remove();
                continue;
            }
            // A service/instance key predicts where the order will appear. Only an actual row
            // confirms it. Unreadable rows and our own push overlays cannot renew the lease.
            if (current != null && !sameTask(p.payload, current)) {
                // The provider can still show the previous order on a reused instance. Only
                // ignore the exact pre-push row, for the same publisher and a bounded time.
                if (awaitingOrderRow(p) && p.payload.packageName().equals(current.packageName())
                        && p.payload.originPackage().equals(current.originPackage())
                        && identifiedDelivery(current) && current.contentFingerprint().equals(p.decisionAtPush)
                        && now - p.seen < ORDER_PUSH_TIMEOUT_MS) {
                    result.put(p.decision, p.payload.withStableKey(p.decision));
                    continue;
                }
                it.remove();
                continue;
            }
            if (current != null && present.contains(p.decision)) p.observedInDecision = true;
            if (awaitingOrderRow(p)) {
                String key = p.decision == null ? p.payload.stableKey() : p.decision;
                if (now - p.seen >= ORDER_PUSH_TIMEOUT_MS) {
                    unknownKeys.remove(key);
                    retired.add(key);
                    it.remove();
                } else {
                    result.putIfAbsent(key, p.payload.withStableKey(key));
                }
                continue;
            }
            if (complete && p.decision != null && !result.containsKey(p.decision)
                    && !unknownKeys.contains(p.decision) && !p.observedInDecision
                    && now - p.seen < PUSH_VISIBILITY_GRACE_MS) {
                result.put(p.decision, p.payload.withStableKey(p.decision));
                continue;
            }
            if (now - p.seen >= LiveWindowTracker.DEFAULT_ORPHAN_TIMEOUT_MS
                    || (complete && p.decision != null && !result.containsKey(p.decision) && !unknownKeys.contains(p.decision))) {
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
            if (p.decision == null && p.payload.isGameFlashback())
                result.putIfAbsent(p.payload.stableKey(), p.payload);
            else if (p.decision != null && !result.containsKey(p.decision) && !complete) unknownKeys.add(p.decision);
        }
        Set<String> retained = new HashSet<>(unknownKeys);
        retained.addAll(result.keySet());
        // A refresh-only scan may have queued a retirement before the live sender ran.
        retired.removeAll(retained);
        return new Snapshot(List.copyOf(result.values()), Set.copyOf(retained), complete);
    }
    public Set<String> remove(Selector selector) { return remove(selector, 0); }
    public Set<String> remove(Selector selector, long now) {
        return remove(selector, "", now);
    }
    public Set<String> remove(Selector selector, String capturedKey, long now) {
        List<Push> matches = new ArrayList<>();
        for (Push p : pushes.values()) {
            if (!p.selector.equals(selector)) continue;
            String key = !capturedKey.isEmpty() && p.payload.isGameFlashback()
                    ? LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX + capturedKey : capturedKey;
            if (!key.isEmpty() && !key.equals(p.payload.stableKey()) && !key.equals(p.decision)) continue;
            matches.add(p);
        }
        if (matches.isEmpty()) return Set.of();
        Push p = matches.get(0);
        String key = p.decision == null ? p.payload.stableKey() : p.decision;
        // An order-only push and a later instance push can share the same decision. A shared
        // widget is insufficient unless every match resolves to the very same task and key.
        for (Push candidate : matches) {
            String target = candidate.decision == null ? candidate.payload.stableKey() : candidate.decision;
            if (!key.equals(target) || !sameTask(p.payload, candidate.payload)) return Set.of();
        }
        pushes.values().removeIf(candidate -> (key.equals(candidate.decision) || key.equals(candidate.payload.stableKey()))
                && sameTask(p.payload, candidate.payload));
        rememberRemoval(key, p.payload, now);
        decisions.remove(key);
        return Set.of(key);
    }
    private void rememberRemoval(String key, LiveWindowPayload payload, long now) {
        Tombstone deletion = new Tombstone(payload, now + DELETE_HOLD_MS);
        rememberRemoval(key, deletion);
        if (DeliveryIdentity.valid(payload.deliveryIdentity()))
            rememberRemoval("ums:push:order:" + payload.deliveryIdentity(), deletion);
    }
    private void rememberRemoval(String key, Tombstone deletion) {
        if (tombstones.size() >= LIMIT && !tombstones.containsKey(key))
            tombstones.remove(tombstones.keySet().iterator().next());
        tombstones.put(key, deletion);
    }
    public Set<String> takeRetired() { Set<String> keys = Set.copyOf(retired); retired.clear(); return keys; }
    public void clearGroup(boolean games) {
        pushes.values().removeIf(p -> p.payload.isGameFlashback() == games);
        decisions.values().removeIf(p -> p.isGameFlashback() == games);
        tombstones.values().removeIf(t -> t.removed.isGameFlashback() == games);
        retired.removeIf(key -> key.startsWith(LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX) == games);
    }
    public void clear() { pushes.clear(); decisions.clear(); tombstones.clear(); retired.clear(); }
}

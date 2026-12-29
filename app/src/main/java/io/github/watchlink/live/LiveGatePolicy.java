package io.github.watchlink.live;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.function.Function;

/**
 * Pure per-source gate decision for outgoing live-window traffic.
 * Only an explicit {@link SourceGate#OFF} vetoes a card create/update; removals, closes and
 * game-flashback cards always pass so the watch can retire what is already showing.
 */
public final class LiveGatePolicy {
    private LiveGatePolicy() {}

    public static boolean shouldSend(LiveWindowPayload payload, boolean removal, SourceGate gate) {
        if (payload == null) return false;
        if (removal) return true;
        if (payload.operation() == LiveWindowPayload.OP_CLOSE) return true;
        if (payload.isGameFlashback()) return true;
        return gate != SourceGate.OFF;
    }

    /** Snapshot replies share the push policy. Do not renew a blocked card via retained keys. */
    public static UmsSourceState.Snapshot forRefresh(UmsSourceState.Snapshot scan, Function<String, SourceGate> gates) {
        var retained = new HashSet<>(scan.retained());
        retained.removeIf(key -> !key.startsWith("ums:"));
        var allowed = new ArrayList<LiveWindowPayload>();
        for (var card : scan.payloads()) {
            if (card.isGameFlashback()) continue;
            if (shouldSend(card, false, gates.apply(LiveGateKey.prefKeyOf(card)))) allowed.add(card);
            else retained.remove(card.stableKey());
        }
        return new UmsSourceState.Snapshot(allowed, retained, scan.complete());
    }
}

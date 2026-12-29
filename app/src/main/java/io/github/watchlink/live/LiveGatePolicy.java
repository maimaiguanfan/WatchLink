package io.github.watchlink.live;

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
}

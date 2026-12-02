package io.github.watchlink.live;

import java.util.*;
import java.util.function.Predicate;

/** Only relevant cards consume snapshot capacity; every cursor row can be inspected. */
public final class UmsDecisionScan {
    private final List<LiveWindowPayload> rows = new ArrayList<>();
    private final Set<String> retained = new HashSet<>();
    private final Predicate<LiveWindowPayload> enabled;
    private boolean complete = true;
    public UmsDecisionScan(Predicate<LiveWindowPayload> enabled) { this.enabled = enabled; }
    public void accept(PantanalFluidParser.Capture capture) {
        if (capture.excluded()) return;
        LiveWindowPayload p = capture.payload();
        if (p == null) {
            if (retained.size() <= 126) {
                retained.add(capture.stableKey());
                retained.add(LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX + capture.stableKey());
            } else complete = false;
        } else if (enabled.test(p)) {
            if (rows.size() < 128) rows.add(p); else complete = false;
        }
    }
    public UmsSourceState.Snapshot finish(boolean cursorComplete) {
        return new UmsSourceState.Snapshot(List.copyOf(rows), Set.copyOf(retained), complete && cursorComplete);
    }
}

package io.github.watchlink.live;

import java.util.*;
import java.util.function.Predicate;

/** Only relevant cards consume snapshot capacity; every cursor row can be inspected. */
public final class UmsDecisionScan {
    private final List<LiveWindowPayload> rows = new ArrayList<>();
    private final Set<String> retained = new HashSet<>();
    private final Set<String> withdrawn = new HashSet<>();
    private final Predicate<LiveWindowPayload> enabled;
    private boolean complete = true;
    private final Predicate<String> known;
    public UmsDecisionScan(Predicate<LiveWindowPayload> enabled) { this(enabled, key -> false); }
    public UmsDecisionScan(Predicate<LiveWindowPayload> enabled, Predicate<String> known) {
        this.enabled = enabled; this.known = known;
    }
    public void inactive(long service, String instance) {
        if (service > 0 && instance != null && !instance.isBlank())
            withdraw(PantanalFluidParser.buildDecisionStableKey(service, instance, ""));
    }
    private void withdraw(String key) {
        String normalized = LiveWindowPayload.normalizeStableKey(key);
        if (!normalized.isEmpty() && known.test(normalized) && withdrawn.size() < 128) withdrawn.add(normalized);
    }
    public Set<String> withdrawn() { return Set.copyOf(withdrawn); }

    public void accept(PantanalFluidParser.Capture capture) {
        if (capture.excluded()) { withdraw(capture.stableKey()); return; }
        LiveWindowPayload p = capture.payload();
        if (p == null) {
            for (String key : new String[]{capture.stableKey(),
                    LiveWindowPayload.normalizeStableKey(LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX + capture.stableKey())}) {
                if (!known.test(key)) continue;
                if (retained.size() < 128 || retained.contains(key)) retained.add(key);
                else complete = false;
            }
        } else if (enabled.test(p)) {
            if (rows.size() < 128) rows.add(p); else complete = false;
        }
    }
    public UmsSourceState.Snapshot finish(boolean cursorComplete) {
        return new UmsSourceState.Snapshot(List.copyOf(rows), Set.copyOf(retained), complete && cursorComplete);
    }
}

package io.github.watchlink.xposed;

import io.github.watchlink.validation.DailyAlarmWire;
import io.github.watchlink.validation.PhoneRingWire;

/** Bounded IPC retries/status queries; never renews the original ring's freshness. */
final class AlarmDeliveryRetry {
    static final long INTERVAL = 2_000;
    enum Step { SEND, WAIT, EXPIRED, COMPLETE }
    private final long at, start;
    private long last = -1;
    private boolean complete;

    AlarmDeliveryRetry(long at, long start) { this.at = at; this.start = start; }

    void confirmed() { complete = true; }

    Step poll(long wall, long elapsed) {
        if (complete) return Step.COMPLETE;
        if (!DailyAlarmWire.inWindow(at, start, PhoneRingWire.MAX_AGE, wall, elapsed)) return Step.EXPIRED;
        if (last >= 0 && elapsed - last < INTERVAL) return Step.WAIT;
        last = elapsed;
        return Step.SEND;
    }
}

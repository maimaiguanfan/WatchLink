package io.github.watchlink.trim;

import io.github.watchlink.alarm.probe.ProbeLog;

/** Trim diagnostics adapter: fixed rule codes only, never view text or user data. */
final class TrimLog {
    static void mark(String code) {
        if (code != null && !code.isEmpty()) ProbeLog.info("HEALTH_TRIM_" + code);
    }

    static void failure(String operation, Throwable error) {
        if (operation != null && error != null) ProbeLog.failure("HEALTH_TRIM_" + operation, error);
    }

    private TrimLog() {}
}

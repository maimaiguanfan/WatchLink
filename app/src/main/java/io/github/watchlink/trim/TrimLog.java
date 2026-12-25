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

    /** Submodule startup trace (rule names and page identifiers only). */
    static void logAndRecord(String message) {
        if (message == null || message.isEmpty()) return;
        ProbeLog.info("HEALTH_TRIM_DETAIL " + (message.length() > 300 ? message.substring(0, 300) : message));
    }

    private TrimLog() {}
}

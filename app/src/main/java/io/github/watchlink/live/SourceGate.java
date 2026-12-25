package io.github.watchlink.live;

import java.util.Locale;

/**
 * Per-source live-window gate state. Three-state on purpose: {@link #UNSET} keeps the
 * upstream behavior (follow the global switch and Health's native decisions), while
 * {@link #OFF} and {@link #ON} are explicit user choices for one source.
 */
public enum SourceGate {
    UNSET, OFF, ON;

    public static final String VALUE_OFF = "off";
    public static final String VALUE_ON = "on";

    public static SourceGate parse(String raw) {
        if (raw == null) return UNSET;
        String value = raw.trim().toLowerCase(Locale.US);
        if (VALUE_OFF.equals(value)) return OFF;
        if (VALUE_ON.equals(value)) return ON;
        return UNSET;
    }

    /** Stored preference value, or empty for {@link #UNSET} (key removed). */
    public String encode() {
        return switch (this) {
            case OFF -> VALUE_OFF;
            case ON -> VALUE_ON;
            default -> "";
        };
    }
}

package io.github.watchlink.live;

import io.github.watchlink.setup.WatchLinkPrefs;
import java.util.Locale;

/**
 * Canonical per-source gate key shared by the UMS sender and the Health receiver.
 * Uses only fields both processes see on a {@link LiveWindowPayload}; no serviceId needed.
 * Concrete packages use {@code pkg:<lowercased package>}; cards whose display package is a
 * generic UMS/SystemUI placeholder fall back to {@code key:<stableKey>}.
 */
public final class LiveGateKey {
    public static final String PKG_PREFIX = "pkg:";
    public static final String STABLE_KEY_PREFIX = "key:";

    private LiveGateKey() {}

    /** Independent timer and game features never participate in per-source settings. */
    public static String of(LiveWindowPayload card) {
        if (card == null || card.isGameFlashback()
                || !(LiveWindowPayload.SOURCE_UMS.equals(card.source()) || LiveWindowPayload.SOURCE_DAEMON.equals(card.source()))) return null;
        String pkg = card.packageName();
        if (PantanalFluidParser.isConcretePackage(pkg)) {
            return PKG_PREFIX + pkg.trim().toLowerCase(Locale.US);
        }
        String stableKey = card.sourceKey();
        if (stableKey == null || stableKey.isBlank()) return null;
        return STABLE_KEY_PREFIX + stableKey;
    }

    /**
     * The settings app writes "off" or "on" to this shared key. An absent key inherits the
     * selected scope. Both host processes read it.
     */
    public static String prefKey(String gateKey) {
        if (gateKey == null) return null;
        if (gateKey.startsWith(PKG_PREFIX)) {
            String rest = gateKey.substring(PKG_PREFIX.length());
            return rest.isEmpty() ? null : WatchLinkPrefs.LIVE_GATE_PKG_PREFIX + rest;
        }
        if (gateKey.startsWith(STABLE_KEY_PREFIX)) {
            String rest = gateKey.substring(STABLE_KEY_PREFIX.length());
            return rest.isEmpty() ? null : WatchLinkPrefs.LIVE_GATE_KEY_PREFIX + rest;
        }
        return null;
    }

    /** Inverse of {@link #prefKey(String)}: the gate key stored under a preference key, or null. */
    public static String fromPrefKey(String prefKey) {
        if (prefKey == null) return null;
        if (prefKey.startsWith(WatchLinkPrefs.LIVE_GATE_PKG_PREFIX)) {
            String rest = prefKey.substring(WatchLinkPrefs.LIVE_GATE_PKG_PREFIX.length());
            return rest.isEmpty() ? null : PKG_PREFIX + rest;
        }
        if (prefKey.startsWith(WatchLinkPrefs.LIVE_GATE_KEY_PREFIX)) {
            String rest = prefKey.substring(WatchLinkPrefs.LIVE_GATE_KEY_PREFIX.length());
            return rest.isEmpty() ? null : STABLE_KEY_PREFIX + rest;
        }
        return null;
    }

    /** Preference key for a payload's source, or null when it has no usable gate key. */
    public static String prefKeyOf(LiveWindowPayload card) {
        return prefKey(of(card));
    }
}

package io.github.watchlink.live;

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

    /** Returns null when the payload has neither a concrete package nor a stable key. */
    public static String of(LiveWindowPayload card) {
        if (card == null) return null;
        String pkg = card.packageName();
        if (PantanalFluidParser.isConcretePackage(pkg)) {
            return PKG_PREFIX + pkg.trim().toLowerCase(Locale.US);
        }
        String stableKey = card.stableKey();
        if (stableKey == null || stableKey.isBlank()) return null;
        return STABLE_KEY_PREFIX + stableKey;
    }
}

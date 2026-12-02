package io.github.watchlink.live;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Explicit order identity only; never infer an order from an app name, merchant or notification ID. */
public final class DeliveryIdentity {
    private DeliveryIdentity() {}
    public static boolean valid(String value) { return value != null && value.matches("[a-f0-9]{64}"); }
    public static String order(String pkg, String order) {
        if (pkg == null || pkg.isBlank() || LiveWindowPayload.DEFAULT_PACKAGE.equals(pkg)
                || order == null || order.isBlank() || order.length() > 256) return "";
        return digest(pkg + '\0' + order.trim());
    }
    static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : bytes) hex.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}

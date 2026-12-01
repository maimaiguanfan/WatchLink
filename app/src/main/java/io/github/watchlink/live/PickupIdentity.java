package io.github.watchlink.live;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Correlation evidence captured before the watch's lossy ten-cell formatting. Never log it. */
public final class PickupIdentity {
    private static final Pattern LABEL = Pattern.compile(
            "(?:取餐码|取餐号|取单码|取件码|取货码)\\s*[:：#]?\\s*([A-Za-z0-9]+(?:[-·][A-Za-z0-9]+)*)(?![A-Za-z0-9])");
    private static final Set<String> GENERIC = Set.of("微信", "美团", "饿了么", "订单更新", "取餐提醒", "取餐通知", "请取餐", "待取餐");
    private PickupIdentity() {}
    public static boolean valid(String identity) { return identity != null && identity.matches("[0-9a-f]{64}"); }

    public static String fromText(String pkg, String title, String text, String capTitle, String capContent) {
        Set<String> codes = new HashSet<>();
        for (String part : new String[]{title, text, capTitle, capContent}) {
            var matcher = LABEL.matcher(part == null ? "" : part);
            while (matcher.find()) codes.add(matcher.group(1).toUpperCase(Locale.ROOT));
        }
        if (codes.size() != 1) return "";
        String code = codes.iterator().next();
        String context = LABEL.matcher(title == null ? "" : title).replaceAll("").trim();
        if (context.isEmpty() || GENERIC.contains(context))
            context = LABEL.matcher(capTitle == null ? "" : capTitle).replaceAll("").trim();
        return structured(pkg, code, context);
    }

    public static String structured(String pkg, String rawCode, String rawContext) {
        pkg = LiveWindowPayload.normalizePackage(pkg);
        if (LiveWindowPayload.DEFAULT_PACKAGE.equals(pkg)) return "";
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase(Locale.ROOT);
        String context = rawContext == null ? "" : Normalizer.normalize(rawContext, Normalizer.Form.NFKC)
                .replaceAll("\\s+", "").replaceAll("^[·|:：,，;；]+|[·|:：,，;；]+$", "").toLowerCase(Locale.ROOT);
        if (!code.matches("(?=.{1,32}$)(?=.*[0-9])[A-Z0-9]+(?:[-·][A-Z0-9]+)*")
                || context.isEmpty() || context.length() > 160 || GENERIC.contains(context)
                || context.equalsIgnoreCase(code) || context.contains("…")) return "";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (pkg + "\n" + context + "\n" + code).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) hex.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}

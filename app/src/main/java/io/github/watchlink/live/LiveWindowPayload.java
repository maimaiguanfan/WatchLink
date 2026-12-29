package io.github.watchlink.live;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * Normalized, sanitized live-window payload and WATCH 6 Pro SmartEdge (5.55.2) JSON encoder.
 * Pure Java so both Android hosts and JVM unit tests verify exact wire formatting.
 */
public record LiveWindowPayload(
        String source,
        String stableKey,
        String packageName,
        String title,
        String text,
        String capsuleTitle,
        String capsuleContent,
        String eventType,
        int progress,
        int operation,
        String pickupIdentity,
        String businessKind,
        String deliveryIdentity,
        String originPackage,
        String taskIdentity,
        long observedElapsed,
        String sourceKey) {

    public LiveWindowPayload(String source, String stableKey, String packageName, String title, String text,
            String capsuleTitle, String capsuleContent, String eventType, int progress, int operation,
            String pickupIdentity, String businessKind, String deliveryIdentity, String originPackage,
            String taskIdentity, long observedElapsed) {
        this(source, stableKey, packageName, title, text, capsuleTitle, capsuleContent, eventType, progress,
                operation, pickupIdentity, businessKind, deliveryIdentity, originPackage, taskIdentity, observedElapsed, stableKey);
    }

    public LiveWindowPayload(String source, String stableKey, String packageName, String title, String text,
            String capsuleTitle, String capsuleContent, String eventType, int progress, int operation) {
        this(source, stableKey, packageName, title, text, capsuleTitle, capsuleContent, eventType, progress, operation, "");
    }

    public LiveWindowPayload(String source, String stableKey, String packageName, String title, String text,
            String capsuleTitle, String capsuleContent, String eventType, int progress, int operation,
            String pickupIdentity) {
        this(source, stableKey, packageName, title, text, capsuleTitle, capsuleContent,
                eventType, progress, operation, pickupIdentity, "");
    }

    public LiveWindowPayload(String source, String stableKey, String packageName, String title, String text,
            String capsuleTitle, String capsuleContent, String eventType, int progress, int operation,
            String pickupIdentity, String businessKind) {
        this(source, stableKey, packageName, title, text, capsuleTitle, capsuleContent,
                eventType, progress, operation, pickupIdentity, businessKind, "", packageName);
    }

    public LiveWindowPayload(String source, String stableKey, String packageName, String title, String text,
            String capsuleTitle, String capsuleContent, String eventType, int progress, int operation,
            String pickupIdentity, String businessKind, String deliveryIdentity, String originPackage) {
        this(source, stableKey, packageName, title, text, capsuleTitle, capsuleContent, eventType,
                progress, operation, pickupIdentity, businessKind, deliveryIdentity, originPackage, "");
    }

    public LiveWindowPayload(String source, String stableKey, String packageName, String title, String text,
            String capsuleTitle, String capsuleContent, String eventType, int progress, int operation,
            String pickupIdentity, String businessKind, String deliveryIdentity, String originPackage, String taskIdentity) {
        this(source, stableKey, packageName, title, text, capsuleTitle, capsuleContent, eventType, progress,
                operation, pickupIdentity, businessKind, deliveryIdentity, originPackage, taskIdentity, -1L);
    }

    /** Capture time, not transport/flush time. Delayed sends must preserve this value. */
    public LiveWindowPayload withObservation(long elapsed) {
        return new LiveWindowPayload(source, stableKey, packageName, title, text, capsuleTitle,
                capsuleContent, eventType, progress, operation, pickupIdentity, businessKind,
                deliveryIdentity, originPackage, taskIdentity, elapsed, sourceKey);
    }

    public LiveWindowPayload withTaskIdentity(String identity) {
        return new LiveWindowPayload(source, stableKey, packageName, title, text, capsuleTitle,
                capsuleContent, eventType, progress, operation, pickupIdentity, businessKind,
                deliveryIdentity, originPackage, identity, observedElapsed, sourceKey);
    }

    public LiveWindowPayload withDeliveryIdentity(String identity, String origin) {
        return new LiveWindowPayload(source, stableKey, packageName, title, text, capsuleTitle,
                capsuleContent, eventType, progress, operation, pickupIdentity, businessKind, identity, origin, taskIdentity, observedElapsed, sourceKey);
    }

    public LiveWindowPayload withPackageName(String pkg) {
        return new LiveWindowPayload(source, stableKey, pkg, title, text, capsuleTitle,
                capsuleContent, eventType, progress, operation, pickupIdentity, businessKind, "", originPackage, "", observedElapsed, sourceKey);
    }

    public LiveWindowPayload withBusinessKind(String kind) {
        return new LiveWindowPayload(source, stableKey, packageName, title, text, capsuleTitle,
                capsuleContent, eventType, progress, operation, pickupIdentity, kind, deliveryIdentity, originPackage, taskIdentity, observedElapsed, sourceKey);
    }

    public static final int OP_CREATE = 0;
    public static final int OP_UPDATE = 1;
    public static final int OP_CLOSE = 2;

    public static final String SOURCE_UMS = "UMS";
    public static final String SOURCE_DAEMON = "DAEMON";
    public static final String SOURCE_CLOCK_TIMER = "CLOCK_TIMER";
    public static final String CLOCK_TIMER_KEY_PREFIX = "clock-timer:";
    public static final String GAME_FLASHBACK_KEY_PREFIX = "game-fb:";
    public static final String SOURCE_TEST = "TEST";

    // Verified against Huawei Health 17.0.10.330 Lctp.b & live WATCH 6 Pro testing (OTHER is dropped!).
    public static final String EVENT_DELIVERY = "DELIVERY";
    public static final String EVENT_TAXI = "TAXI";
    public static final String EVENT_PICK_UP = "PICK_UP";
    public static final String EVENT_QUEUE = "QUEUE";

    public static final String DEFAULT_PACKAGE = "com.oplus.pantanal.ums";

    private static final int PROGRESS_COLOR = 0xFF317AF7;
    private static final int PROGRESS_BG_COLOR = 0x19000000;
    // Bound IPC volume (32 cards per refresh page), not the watch's display width.
    private static final int MAX_TITLE_LEN = 256;
    private static final int MAX_TEXT_LEN = 512;
    private static final int MAX_KEY_LEN = 160;

    public LiveWindowPayload {
        if (!PickupIdentity.valid(pickupIdentity)) {
            pickupIdentity = EVENT_PICK_UP.equals(eventType) && operation != OP_CLOSE
                    ? PickupIdentity.fromText(packageName, title, text, capsuleTitle, capsuleContent) : "";
        }
        taskIdentity = DeliveryIdentity.valid(taskIdentity) ? taskIdentity : "";
        deliveryIdentity = DeliveryIdentity.valid(deliveryIdentity) ? deliveryIdentity : "";
        originPackage = normalizePackage(originPackage == null ? packageName : originPackage);
        source = normalizeSource(source);
        stableKey = normalizeStableKey(stableKey);
        // Health correlates multiple source cards under one watch ID. Only those internal
        // identities retain their input key. Wire payloads always derive it from the actual key.
        sourceKey = stableKey.startsWith("delivery:") || stableKey.startsWith("pickup:") || stableKey.startsWith("task:")
                ? normalizeStableKey(sourceKey) : stableKey;
        packageName = normalizePackage(packageName);
        title = sanitizeText(title, MAX_TITLE_LEN);
        text = sanitizeText(text, MAX_TEXT_LEN);
        if (title.isEmpty() && !text.isEmpty()) {
            title = truncate(text, MAX_TITLE_LEN);
        }
        capsuleTitle = sanitizeText(capsuleTitle, MAX_TITLE_LEN);
        if (capsuleTitle.isEmpty()) capsuleTitle = truncate(title, MAX_TITLE_LEN);
        capsuleContent = sanitizeText(capsuleContent, MAX_TEXT_LEN);
        if (capsuleContent.isEmpty()) capsuleContent = truncate(text.isEmpty() ? title : text, MAX_TEXT_LEN);
        eventType = normalizeEvent(eventType);
        businessKind = normalizeBusiness(businessKind, source, stableKey, eventType);
        progress = progress < 0 ? -1 : Math.min(100, progress);
        operation = (operation == OP_CREATE || operation == OP_UPDATE || operation == OP_CLOSE)
                ? operation : OP_UPDATE;
    }

    public boolean isValidForOpenOrUpdate() {
        return !stableKey.isEmpty() && (!title.isEmpty() || !text.isEmpty());
    }

    public boolean isGameFlashback() {
        return stableKey.startsWith(GAME_FLASHBACK_KEY_PREFIX);
    }

    public LiveWindowPayload withOperation(int newOp) {
        return new LiveWindowPayload(
                source, stableKey, packageName, title, text,
                capsuleTitle, capsuleContent, eventType, progress, newOp, pickupIdentity, businessKind, deliveryIdentity, originPackage, taskIdentity, observedElapsed, sourceKey);
    }

    public LiveWindowPayload withStableKey(String newKey) {
        return new LiveWindowPayload(
                source, newKey, packageName, title, text,
                capsuleTitle, capsuleContent, eventType, progress, operation, pickupIdentity, businessKind, deliveryIdentity, originPackage, taskIdentity, observedElapsed, sourceKey);
    }

    public LiveWindowPayload withPickupIdentity(String identity) {
        return new LiveWindowPayload(source, stableKey, packageName, title, text,
                capsuleTitle, capsuleContent, eventType, progress, operation, identity, businessKind, deliveryIdentity, originPackage, taskIdentity, observedElapsed, sourceKey);
    }

    public int notificationId() {
        return stableNotificationId(stableKey);
    }

    public String notificationKey() {
        return "0|" + packageName + "|" + notificationId() + "|watchlink-live|0";
    }

    /** Returns an opaque content fingerprint for deduplication (never contains raw text). */
    public String contentFingerprint() {
        String raw = businessKind + "\n" + packageName + "\n" + eventType + "\n" + title + "\n" + text + "\n"
                + capsuleTitle + "\n" + capsuleContent + "\n" + progress + "\n" + deliveryIdentity + "\n" + originPackage + "\n" + taskIdentity;
        return sha256Hex(raw).substring(0, 24);
    }

    /**
     * Encodes the verified SmartEdge JSON consumed by Huawei Health HandleIntentService / HwNotificationLiveMgr.
     * Standard live-window cards (Fluid Cloud, promoted notifications, timers) always stay silent
     * ({@code capsuleRemind=false}); only explicit alert paths such as game revive reminders opt in via
     * {@link #toSmartEdgeJson(boolean)}.
     */
    public String toSmartEdgeJson() {
        return toSmartEdgeJson(false);
    }

    /** Encodes SmartEdge JSON with an explicit {@code capsuleRemind} flag (used for game revive vibration alerts). */
    public String toSmartEdgeJson(boolean capsuleRemind) {
        return encodeSmartEdge(capsuleRemind, notificationId());
    }

    /** Reuses the verified CLOSE encoder with the exact persisted native ID. */
    public static String closeNativeCardJson(String pkg, int nativeId, String event) {
        LiveWindowPayload close = new LiveWindowPayload(SOURCE_UMS, "", pkg, "", "", "", "",
                event, -1, OP_CLOSE);
        return close.encodeSmartEdge(false, nativeId);
    }

    private String encodeSmartEdge(boolean capsuleRemind, int nativeId) {
        String key = "0|" + packageName + "|" + nativeId + "|watchlink-live|0";
        boolean hasProgress = progress >= 0;
        int liveType = hasProgress ? 3 : 1;
        // Health renders both members of each pair. Parser fallbacks can legitimately populate
        // both with the same status; suppress the duplicate only at the presentation boundary.
        // Keep the normalized payload intact for game state, fingerprints and host IPC rebuilds.
        String displayText = title.equals(text) ? "" : text;
        String displayCapsuleTitle = capsuleTitle.equals(capsuleContent) ? "" : capsuleTitle;

        StringBuilder sb = new StringBuilder(384);
        sb.append('{');
        field(sb, "packageName", packageName); sb.append(',');
        fieldInt(sb, "notificationId", nativeId); sb.append(',');
        field(sb, "notificationKey", key); sb.append(',');
        field(sb, "title", title); sb.append(',');
        field(sb, "text", displayText); sb.append(',');
        fieldInt(sb, "notification.live.operation", operation); sb.append(',');
        fieldLong(sb, "notification.live.keepTime", 0L); sb.append(',');
        fieldInt(sb, "notification.live.type", liveType); sb.append(',');
        field(sb, "notification.live.event", eventType); sb.append(',');
        field(sb, "notification.live.titleOverlay", title); sb.append(',');
        field(sb, "notification.live.contentOverlay", displayText); sb.append(',');
        fieldBool(sb, "notification.live.externalEnable", false); sb.append(',');
        field(sb, "notification.live.externalTitle", ""); sb.append(',');
        field(sb, "notification.live.externalBody", ""); sb.append(',');

        SimpleJson.appendQuoted(sb, "notification.live.feature");
        sb.append(":{");
        if (hasProgress) {
            fieldInt(sb, "notification.live.feature.progressType", 0); sb.append(',');
            fieldInt(sb, "notification.live.feature.indicatorType", 1); sb.append(',');
            fieldInt(sb, "notification.live.feature.progress", progress); sb.append(',');
            fieldInt(sb, "notification.live.feature.progressColor", PROGRESS_COLOR); sb.append(',');
            fieldInt(sb, "notification.live.feature.progressBgColor", PROGRESS_BG_COLOR);
        } else {
            field(sb, "notification.live.feature.titleText", displayCapsuleTitle); sb.append(',');
            field(sb, "notification.live.feature.contentText", capsuleContent);
        }
        sb.append("},");

        SimpleJson.appendQuoted(sb, "notification.live.capsule");
        sb.append(":{");
        fieldInt(sb, "notification.live.capsuleStatus", operation == OP_CLOSE ? 0 : 1); sb.append(',');
        fieldInt(sb, "notification.live.capsuleType", 1); sb.append(',');
        field(sb, "notification.live.capsuleTitle", displayCapsuleTitle); sb.append(',');
        field(sb, "notification.live.capsuleContent", capsuleContent); sb.append(',');
        fieldBool(sb, "notification.live.capsuleRemind", operation != OP_CLOSE && capsuleRemind);
        sb.append("}}");
        return sb.toString();
    }

    /** Never emits raw text or titles in toString() to prevent accidental log leaks. */
    @Override public String toString() {
        return "LiveWindowPayload(source=" + source
                + ", business=" + businessKind + ", event=" + eventType
                + ", op=" + operation
                + ", progress=" + progress + ")";
    }

    private static String normalizeBusiness(String raw, String source, String key, String event) {
        if (SOURCE_CLOCK_TIMER.equals(source)) return "TIMER";
        if (key.startsWith(GAME_FLASHBACK_KEY_PREFIX)) return "GAME_FLASHBACK";
        if (raw == null) return event;
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "NAVIGATION", "FLIGHT", "TRAIN", "MOVIE", "DELIVERY", "TAXI", "PICK_UP", "QUEUE" -> raw.trim().toUpperCase(Locale.ROOT);
            default -> event;
        };
    }

    public static String normalizeEvent(String raw) {
        if (raw == null) return EVENT_PICK_UP;
        return switch (raw.trim().toUpperCase(Locale.US)) {
            case EVENT_DELIVERY -> EVENT_DELIVERY;
            case EVENT_TAXI -> EVENT_TAXI;
            case EVENT_QUEUE -> EVENT_QUEUE;
            case EVENT_PICK_UP -> EVENT_PICK_UP;
            default -> EVENT_PICK_UP;
        };
    }

    public static String normalizeSource(String raw) {
        if (raw == null) return SOURCE_UMS;
        return switch (raw.trim().toUpperCase(Locale.US)) {
            case SOURCE_DAEMON -> SOURCE_DAEMON;
            case SOURCE_CLOCK_TIMER -> SOURCE_CLOCK_TIMER;
            case SOURCE_TEST -> SOURCE_TEST;
            default -> SOURCE_UMS;
        };
    }

    public static String normalizePackage(String pkg) {
        if (pkg != null) {
            String trimmed = pkg.trim();
            if (trimmed.length() <= 96 && trimmed.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) {
                return trimmed;
            }
        }
        return DEFAULT_PACKAGE;
    }

    public static int stableNotificationId(String key) {
        byte[] hash = sha256Bytes(key == null ? "" : key);
        return 0x40000000
                | ((hash[0] & 0x3F) << 24)
                | ((hash[1] & 0xFF) << 16)
                | ((hash[2] & 0xFF) << 8)
                | (hash[3] & 0xFF);
    }

    public static String opName(int op) {
        return switch (op) {
            case OP_CREATE -> "CREATE";
            case OP_CLOSE -> "CLOSE";
            default -> "UPDATE";
        };
    }

    public static String normalizeStableKey(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        if (trimmed.length() > MAX_KEY_LEN) {
            if (trimmed.startsWith(GAME_FLASHBACK_KEY_PREFIX)) {
                String base = trimmed.substring(GAME_FLASHBACK_KEY_PREFIX.length());
                String normalized = normalizeStableKey(base);
                if (normalized.length() + GAME_FLASHBACK_KEY_PREFIX.length() <= MAX_KEY_LEN)
                    return GAME_FLASHBACK_KEY_PREFIX + normalized;
                String origin = base.startsWith("ums:") ? "ums:" : base.startsWith("daemon:") ? "daemon:" : "";
                return GAME_FLASHBACK_KEY_PREFIX + origin + "h:" + sha256Hex(base).substring(0, 32);
            }
            String prefix = "";
            for (String candidate : new String[]{"game-fb:ums:", "game-fb:daemon:", "clock-timer:",
                    "ums:", "daemon:", "delivery:", "pickup:", "task:"}) {
                if (trimmed.startsWith(candidate)) { prefix = candidate; break; }
            }
            return prefix + "h:" + sha256Hex(trimmed).substring(0, 32);
        }
        return trimmed;
    }

    static String sanitizeText(String raw, int maxLen) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        boolean prevSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t') c = ' ';
            if (c < 0x20 || c == 0x7F) continue;
            if (c == ' ') {
                if (sb.length() == 0 || prevSpace) continue;
                prevSpace = true;
            } else {
                prevSpace = false;
            }
            sb.append(c);
            if (sb.length() > maxLen) break;
        }
        int end = sb.length();
        while (end > 0 && sb.charAt(end - 1) == ' ') end--;
        return truncate(sb.substring(0, end), maxLen);
    }

    private static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) return s == null ? "" : s;
        int end = maxLen - 1;
        if (end > 0 && Character.isHighSurrogate(s.charAt(end - 1))) end--;
        // Never publish a cut-off ticket, parcel or flight identifier as a usable code.
        if (identifierChar(s.charAt(end))) {
            while (end > 0 && identifierChar(s.charAt(end - 1))) end--;
        }
        return s.substring(0, end).trim() + "…";
    }

    private static boolean identifierChar(char c) {
        return c >= '0' && c <= '9' || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c == '-' || c == '·';
    }

    private static void field(StringBuilder sb, String key, String value) {
        SimpleJson.appendQuoted(sb, key);
        sb.append(':');
        SimpleJson.appendQuoted(sb, value);
    }

    private static void fieldInt(StringBuilder sb, String key, int value) {
        SimpleJson.appendQuoted(sb, key);
        sb.append(':').append(value);
    }

    private static void fieldLong(StringBuilder sb, String key, long value) {
        SimpleJson.appendQuoted(sb, key);
        sb.append(':').append(value);
    }

    private static void fieldBool(StringBuilder sb, String key, boolean value) {
        SimpleJson.appendQuoted(sb, key);
        sb.append(':').append(value);
    }

    private static byte[] sha256Bytes(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String sha256Hex(String value) {
        byte[] hash = sha256Bytes(value);
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
            hex.append(Character.forDigit(b & 0xF, 16));
        }
        return hex.toString();
    }
}

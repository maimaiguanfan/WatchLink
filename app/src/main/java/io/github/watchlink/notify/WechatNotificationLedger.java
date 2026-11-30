package io.github.watchlink.notify;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Bounded in-memory identities and fingerprints. Never retains message text or persists keys. */
public final class WechatNotificationLedger {
    public record Entry(int id, String proxyKey, String fingerprint, int deliveredType) {
        public int notificationId(int type) { return type == 127 ? id ^ 0x00800000 : id; }
        public String notificationKey(int type) { return proxyKey + ':' + type; }
    }
    private final Map<String, Entry> entries = new LinkedHashMap<>(32, .75f, true);
    private final String session = UUID.randomUUID().toString();
    private int sequence;

    public synchronized Entry offer(String key, String title, String text, long when) {
        String fingerprint = digest(title + '\0' + text + '\0' + when);
        Entry old = entries.get(key);
        if (old != null && old.fingerprint().equals(fingerprint)) return null;
        Entry next = old == null
                ? new Entry(0x574D0000 + (++sequence & 0xffff), "watchlink:wechat:" + session + ':' + sequence, fingerprint, 0)
                : new Entry(old.id(), old.proxyKey(), fingerprint, old.deliveredType());
        entries.put(key, next);
        while (entries.size() > 128) entries.remove(entries.keySet().iterator().next());
        return next;
    }
    public synchronized Entry remove(String key) { return entries.remove(key); }
    public synchronized boolean containsProxy(String key) {
        return key != null && entries.values().stream().anyMatch(e -> e.proxyKey().equals(key));
    }
    public synchronized Entry current(String key, String fingerprint) {
        for (Entry entry : entries.values()) {
            if (entry.proxyKey().equals(key) && entry.fingerprint().equals(fingerprint)) return entry;
        }
        return null;
    }
    /** Returns the previous delivery route; rejects removed or superseded staged notifications. */
    public synchronized Entry delivered(String key, String fingerprint, int type) {
        if (type != 3 && type != 127) throw new IllegalArgumentException("Unsupported notification type");
        for (Map.Entry<String, Entry> item : entries.entrySet()) {
            Entry old = item.getValue();
            if (old.proxyKey().equals(key) && old.fingerprint().equals(fingerprint)) {
                item.setValue(new Entry(old.id(), key, fingerprint, type));
                return old;
            }
        }
        return null;
    }
    /** Invalidate queued proxies before disabling; return only identities needed for cleanup. */
    public synchronized java.util.List<Entry> drain() {
        java.util.List<Entry> old = new java.util.ArrayList<>(entries.values());
        entries.clear();
        return old;
    }
    public synchronized void clear() { entries.clear(); }
    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(64);
            for (byte b : bytes) out.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}

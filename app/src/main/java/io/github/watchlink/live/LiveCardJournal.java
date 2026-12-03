package io.github.watchlink.live;

import java.util.*;
import java.util.function.Predicate;

/** Worker-confined, write-ahead close identities. No source keys, order IDs or presentation text. */
public final class LiveCardJournal {
    public static final int CAPACITY = 128;
    public record Card(String device, String pkg, int id, String event) {
        public Card {
            if (device == null || !device.matches("[0-9a-f]{64}")
                    || pkg == null || !pkg.equals(LiveWindowPayload.normalizePackage(pkg))
                    || id < 0x40000000 || event == null || !event.equals(LiveWindowPayload.normalizeEvent(event)))
                throw new IllegalArgumentException("Invalid close identity");
        }
        public static Card of(String device, LiveWindowPayload p) {
            return new Card(device, p.packageName(), p.notificationId(), p.eventType());
        }
        public String encode() { return device + "|" + pkg + "|" + id + "|" + event; }
        public String closeJson() { return LiveWindowPayload.closeNativeCardJson(pkg, id, event); }
    }
    @FunctionalInterface public interface Store { boolean write(Set<String> values); }
    private final Store store;
    private final Set<Card> records = new LinkedHashSet<>();
    private final Set<Card> recovery = new LinkedHashSet<>();
    private String retryDevice;
    private int failures;
    private long retryAt;

    public LiveCardJournal(Set<String> saved, Store store) {
        this.store = store;
        // The writer never evicts an unclosed identity. Ignore malformed persisted data.
        for (String value : saved) {
            try {
                String[] fields = value.split("\\|", -1);
                if (fields.length == 4) records.add(new Card(fields[0], fields[1], Integer.parseInt(fields[2]), fields[3]));
            } catch (RuntimeException ignored) { }
        }
        recovery.addAll(records);
    }
    private boolean save(Set<Card> next) {
        Set<String> encoded = new HashSet<>();
        for (Card card : next) encoded.add(card.encode());
        try { if (!store.write(Set.copyOf(encoded))) return false; }
        catch (RuntimeException error) { return false; }
        records.clear(); records.addAll(next); return true;
    }
    public boolean contains(Card card) { return records.contains(card); }
    public boolean canRecord(Card card) { return records.contains(card) || records.size() < CAPACITY; }
    /** Must succeed before submitting CREATE/UPDATE. A failed send leaves a safe extra CLOSE. */
    public boolean beforeOpen(Card card) {
        if (blocked(card.device()) || !canRecord(card)) return false;
        if (records.contains(card)) return true;
        Set<Card> next = new LinkedHashSet<>(records); next.add(card); return save(next);
    }
    public boolean closed(Card card) {
        if (!records.contains(card)) { recovery.remove(card); return true; }
        Set<Card> next = new LinkedHashSet<>(records); next.remove(card);
        if (!save(next)) { recovery.add(card); return false; }
        recovery.remove(card); return true;
    }
    /** Transfer a failed close to durable recovery while this process is still alive. */
    public boolean requireClose(Card card) {
        if (!records.contains(card)) {
            if (!canRecord(card)) return false;
            Set<Card> next = new LinkedHashSet<>(records);
            next.add(card);
            if (!save(next)) return false;
        }
        recovery.add(card);
        return true;
    }
    public boolean blocked(String device) { return recovery.stream().anyMatch(c -> c.device().equals(device)); }
    /** Also used on an in-process watch handover: close old published identities before reuse. */
    public void requireRecovery(String device) {
        records.stream().filter(c -> c.device().equals(device)).forEach(recovery::add);
    }
    public void reconnect() { retryDevice = null; failures = 0; retryAt = 0; }
    public boolean recover(String device, long now, Predicate<Card> submitClose) {
        if (device == null) return false;
        if (!device.equals(retryDevice)) { retryDevice = device; failures = 0; retryAt = 0; }
        if (!blocked(device)) return true;
        if (now < retryAt) return false;
        boolean failed = false;
        for (Card card : List.copyOf(recovery)) {
            if (!device.equals(card.device())) continue;
            boolean submitted;
            try { submitted = submitClose.test(card); } catch (RuntimeException error) { submitted = false; }
            if (!submitted || !closed(card)) { failed = true; break; }
        }
        if (failed) {
            failures++;
            retryAt = now + (failures < 4 ? (1_000L << (failures - 1)) : 300_000L);
        }
        return !blocked(device);
    }
    public long nextDelay(String device, long now) {
        if (device == null || !blocked(device)) return -1;
        return device.equals(retryDevice) ? Math.max(0, retryAt - now) : 0;
    }
    public int size() { return records.size(); }
}

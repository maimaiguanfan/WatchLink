package io.github.watchlink.xposed;

import java.util.LinkedHashMap;
import java.util.Map;

/** Desired-operation generations: stale successes never acknowledge a newer configuration. */
final class HealthWorkOperationQueue {
    record Operation(String key, String value, long generation) {}
    private final Map<String, Operation> desired = new LinkedHashMap<>();
    private final Map<String, Operation> pending = new LinkedHashMap<>();
    private final Map<String, Operation> running = new LinkedHashMap<>();
    private long generation;
    Operation want(String key, String value, String confirmed) {
        Operation old = desired.get(key);
        Operation next = old != null && old.value().equals(value) ? old : new Operation(key, value, ++generation);
        desired.put(key, next);
        if ((!value.equals(confirmed) || running.containsKey(key) && !next.equals(running.get(key)))
                && !next.equals(running.get(key))) pending.put(key, next);
        else pending.remove(key);
        return next;
    }
    void forget(String key) { desired.remove(key); pending.remove(key); }
    Map<String, Operation> take() {
        Map<String, Operation> batch = new LinkedHashMap<>();
        for (var entry : pending.entrySet()) if (!running.containsKey(entry.getKey())) batch.put(entry.getKey(), entry.getValue());
        for (var entry : batch.entrySet()) { pending.remove(entry.getKey()); running.put(entry.getKey(), entry.getValue()); }
        return batch;
    }
    boolean finish(Operation op, boolean success) {
        running.remove(op.key(), op);
        boolean current = op.equals(desired.get(op.key()));
        if (current && !success) pending.put(op.key(), op);
        return current && success;
    }
    boolean pending() { return !pending.isEmpty(); }
}

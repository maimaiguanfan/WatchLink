package io.github.watchlink.setup;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/** Immutable owner-UI configuration. Unavailable reads must leave the previous snapshot intact. */
public final class SettingsSnapshot {
    public static final SettingsSnapshot UNKNOWN = new SettingsSnapshot(Map.of());
    private final Map<String, Object> values;

    private SettingsSnapshot(Map<String, ?> source) {
        Map<String, Object> copy = new HashMap<>();
        source.forEach((key, value) -> {
            if (value instanceof Boolean || value instanceof Integer || value instanceof String)
                copy.put(key, value);
        });
        this.values = Map.copyOf(copy);
    }

    public static SettingsSnapshot read(Map<String, ?> values) {
        return new SettingsSnapshot(values);
    }

    /** Apply only values whose persistence has been confirmed; never mutate an already published view. */
    public SettingsSnapshot withValues(Map<String, ?> changes) {
        Map<String, Object> next = new HashMap<>(values);
        next.putAll(changes);
        return new SettingsSnapshot(next);
    }

    /** Drop one confirmed-removed key; never mutates an already published view. */
    public SettingsSnapshot without(String key) {
        if (!values.containsKey(key)) return this;
        Map<String, Object> next = new HashMap<>(values);
        next.remove(key);
        return new SettingsSnapshot(next);
    }

    /** Every string value stored under keys starting with the prefix, ordered by key. */
    public Map<String, String> strings(String prefix) {
        Map<String, String> result = new TreeMap<>();
        if (prefix == null) return result;
        values.forEach((key, value) -> {
            if (key.startsWith(prefix) && value instanceof String text) result.put(key, text);
        });
        return result;
    }

    /** Every boolean value stored under keys starting with the prefix, ordered by key. */
    public Map<String, Boolean> booleans(String prefix) {
        Map<String, Boolean> result = new TreeMap<>();
        if (prefix == null) return result;
        values.forEach((key, value) -> {
            if (key.startsWith(prefix) && value instanceof Boolean flag) result.put(key, flag);
        });
        return result;
    }

    public Boolean toggle(String key) {
        Object value = values.get(key);
        // Missing remote keys may still have a confirmed host-local fallback.
        return value instanceof Boolean enabled ? enabled : null;
    }

    public Integer integer(String key) {
        return values.get(key) instanceof Integer number ? number : null;
    }

    public String string(String key) {
        return values.get(key) instanceof String text ? text : null;
    }

    public HealthPurificationConfig purification() { return HealthPurificationConfig.read(values); }
}

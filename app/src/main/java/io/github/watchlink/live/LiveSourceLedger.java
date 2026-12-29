package io.github.watchlink.live;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runtime learner mapping a Pantanal serviceId to the real source app package.
 *
 * Two signals vote per observation: the decision row's hostPackage (+2) and the
 * ui-data {@code dataSourcePkgName} (+1). The winning package (highest weight, then
 * newest lastSeen, then package name) feeds the display-package chain, so the watch shows
 * the real app name and icon instead of falling back to the generic UMS package.
 *
 * Polling decision snapshots repeat the same observation; per-package weights only grow once
 * per {@link #OBSERVATION_COOLDOWN_MS}, are capped at {@link #MAX_PACKAGE_WEIGHT}, and
 * candidates not seen for a while decay with a 7-day half-life, so one bad observation cannot
 * permanently outrank the real source. Persisted lastSeen/weightAt are written on weight changes
 * (throttled) and on shutdown.
 *
 * Pure Java with a replaceable {@link Backend} so JVM tests run without Android.
 * When no backend is installed every entry point is a no-op and reads return null,
 * keeping existing unit tests and processes without the UMS hook unaffected.
 */
public final class LiveSourceLedger {
    public static final int HOST_PACKAGE_WEIGHT = 2;
    public static final int DATA_SOURCE_PACKAGE_WEIGHT = 1;
    public static final int MAX_PACKAGE_WEIGHT = 64;
    public static final long OBSERVATION_COOLDOWN_MS = 60_000L;
    private static final long WEIGHT_HALF_LIFE_MS = 7L * 24 * 3600_000L;
    private static final int MAX_PACKAGES_PER_SERVICE = 8;
    private static final long FLUSH_INTERVAL_MS = 30_000L;
    private static final int FLUSH_PENDING_THRESHOLD = 16;
    /** lastSeen-only refreshes (e.g. after the weight cap) are persisted at a slower cadence. */
    private static final long TOUCH_FLUSH_INTERVAL_MS = 5 * 60_000L;

    /** Persistence seam; the hook process backs it with a file in the UMS no-backup dir. */
    public interface Backend {
        /** Returns the persisted blob, or null/empty when nothing was stored yet. */
        String read();

        /** Persists the whole blob (small: one short line per learned package). */
        void write(String blob);
    }

    /** One learned package candidate for a service: weight and last observation time. */
    public record SourceWeight(String pkg, int weight, long lastSeen) {}

    private static final class Entry {
        final int weight;
        final long lastSeen;
        /** When weight last grew; cooldown is measured from here, not from lastSeen. */
        final long lastWeightAt;

        Entry(int weight, long lastSeen, long lastWeightAt) {
            this.weight = weight;
            this.lastSeen = lastSeen;
            this.lastWeightAt = lastWeightAt;
        }
    }

    private static final Object LOCK = new Object();
    private static Backend backend;
    private static boolean loaded;
    private static boolean dirty;
    private static boolean touched;
    private static int pendingChanges;
    private static long lastFlushMs;
    private static final Map<Long, Map<String, Entry>> entries = new HashMap<>();

    private LiveSourceLedger() {}

    public static void install(Backend newBackend) {
        synchronized (LOCK) {
            backend = newBackend;
            loaded = false;
            dirty = false;
            touched = false;
            pendingChanges = 0;
            lastFlushMs = 0L;
            entries.clear();
        }
    }

    public static boolean installed() {
        synchronized (LOCK) {
            return backend != null;
        }
    }

    /** Persists pending changes (if any) and detaches the backend; later calls are no-ops. */
    public static void shutdown() {
        synchronized (LOCK) {
            if (dirty || touched) flushLocked(System.currentTimeMillis());
            backend = null;
            loaded = false;
            dirty = false;
            touched = false;
            pendingChanges = 0;
            lastFlushMs = 0L;
            entries.clear();
        }
    }

    public static void observe(long serviceId, String hostPackage, String dataSourcePackage) {
        observe(serviceId, hostPackage, dataSourcePackage, System.currentTimeMillis());
    }

    /** Records one observation at {@code now}. Ignored when the ledger is not installed. */
    public static void observe(long serviceId, String hostPackage, String dataSourcePackage, long now) {
        if (serviceId <= 0) return;
        synchronized (LOCK) {
            if (backend == null) return;
            ensureLoadedLocked();
            String host = normalizePackage(hostPackage);
            String source = normalizePackage(dataSourcePackage);
            if (host != null && source != null && host.equals(source)) {
                // Same app reported by both signals: count it once with host strength.
                source = null;
            }
            if (host == null && source == null) return;
            Map<String, Entry> service = entries.computeIfAbsent(serviceId, ignored -> new LinkedHashMap<>());
            boolean changed = decayService(service, now);
            if (host != null) changed |= addWeight(service, host, HOST_PACKAGE_WEIGHT, now);
            if (source != null) changed |= addWeight(service, source, DATA_SOURCE_PACKAGE_WEIGHT, now);
            if (changed) trim(service);
            if (changed) {
                dirty = true;
                pendingChanges++;
                if (pendingChanges >= FLUSH_PENDING_THRESHOLD || now - lastFlushMs >= FLUSH_INTERVAL_MS) {
                    flushLocked(now);
                }
            } else if (touched && now - lastFlushMs >= TOUCH_FLUSH_INTERVAL_MS) {
                // Keep persisted lastSeen fresh so a restart does not treat an active source as stale.
                flushLocked(now);
            }
        }
    }

    /** Best learned package for {@code serviceId}, or null when nothing was learned. */
    public static String bestPkg(long serviceId) {
        if (serviceId <= 0) return null;
        synchronized (LOCK) {
            if (backend == null) return null;
            ensureLoadedLocked();
            Map<String, Entry> service = entries.get(serviceId);
            if (service == null || service.isEmpty()) return null;
            String best = null;
            Entry bestEntry = null;
            for (Map.Entry<String, Entry> item : service.entrySet()) {
                Entry value = item.getValue();
                if (bestEntry == null || value.weight > bestEntry.weight
                        || (value.weight == bestEntry.weight && value.lastSeen > bestEntry.lastSeen)
                        || (value.weight == bestEntry.weight && value.lastSeen == bestEntry.lastSeen
                        && item.getKey().compareTo(best) < 0)) {
                    best = item.getKey();
                    bestEntry = value;
                }
            }
            return best;
        }
    }

    /** Snapshot of all learned services, best candidate first per service. */
    public static Map<Long, List<SourceWeight>> snapshot() {
        synchronized (LOCK) {
            if (backend == null) return Map.of();
            ensureLoadedLocked();
            Map<Long, List<SourceWeight>> out = new LinkedHashMap<>();
            for (Map.Entry<Long, Map<String, Entry>> item : entries.entrySet()) {
                List<SourceWeight> list = new ArrayList<>(item.getValue().size());
                for (Map.Entry<String, Entry> e : item.getValue().entrySet()) {
                    list.add(new SourceWeight(e.getKey(), e.getValue().weight, e.getValue().lastSeen));
                }
                list.sort(Comparator.comparingInt(SourceWeight::weight).reversed()
                        .thenComparing(Comparator.comparingLong(SourceWeight::lastSeen).reversed())
                        .thenComparing(SourceWeight::pkg));
                out.put(item.getKey(), List.copyOf(list));
            }
            return out;
        }
    }

    /** Forces a flush of pending writes; no-op when nothing changed or not installed. */
    public static void flush() {
        synchronized (LOCK) {
            flushLocked(System.currentTimeMillis());
        }
    }

    /** Lazily decays a service's candidates: half-life 7 days since last observation. */
    private static boolean decayService(Map<String, Entry> service, long now) {
        boolean changed = false;
        for (Map.Entry<String, Entry> item : service.entrySet()) {
            Entry old = item.getValue();
            int next = decayed(old.weight, old.lastSeen, now);
            if (next != old.weight) {
                item.setValue(new Entry(next, old.lastSeen, old.lastWeightAt));
                changed = true;
            }
        }
        return changed;
    }

    private static int decayed(int weight, long lastSeen, long now) {
        long elapsed = now - lastSeen;
        if (elapsed < WEIGHT_HALF_LIFE_MS || weight <= 1) return weight;
        long halvings = elapsed / WEIGHT_HALF_LIFE_MS;
        if (halvings >= 31) return 1;
        return (int) Math.max(1L, weight >> halvings);
    }

    private static boolean addWeight(Map<String, Entry> service, String pkg, int weight, long now) {
        Entry old = service.get(pkg);
        if (old == null) {
            service.put(pkg, new Entry(Math.min(MAX_PACKAGE_WEIGHT, weight), now, now));
            touched = true;
            return true;
        }
        long seen = Math.max(old.lastSeen, now);
        if (now - old.lastWeightAt >= OBSERVATION_COOLDOWN_MS) {
            int next = Math.min(MAX_PACKAGE_WEIGHT, old.weight + weight);
            if (next != old.weight) {
                service.put(pkg, new Entry(next, seen, now));
                touched = true;
                return true;
            }
        }
        if (seen != old.lastSeen) {
            service.put(pkg, new Entry(old.weight, seen, old.lastWeightAt));
            touched = true;
        }
        return false;
    }

    private static void trim(Map<String, Entry> service) {
        if (service.size() <= MAX_PACKAGES_PER_SERVICE) return;
        List<String> ordered = new ArrayList<>(service.keySet());
        ordered.sort((a, b) -> {
            Entry x = service.get(a);
            Entry y = service.get(b);
            int byWeight = Integer.compare(y.weight, x.weight);
            if (byWeight != 0) return byWeight;
            int bySeen = Long.compare(y.lastSeen, x.lastSeen);
            return bySeen != 0 ? bySeen : a.compareTo(b);
        });
        for (String pkg : ordered.subList(MAX_PACKAGES_PER_SERVICE, ordered.size())) {
            service.remove(pkg);
        }
    }

    private static String normalizePackage(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim().toLowerCase(Locale.US);
        if (trimmed.isEmpty()) return null;
        if (!PantanalFluidParser.isConcretePackage(trimmed)) return null;
        if (PantanalFluidParser.isExcludedPackage(trimmed)) return null;
        return trimmed;
    }

    private static void flushLocked(long now) {
        lastFlushMs = now;
        if (backend == null || (!dirty && !touched)) return;
        String blob;
        try {
            blob = encode();
        } catch (RuntimeException ignored) {
            return;
        }
        try {
            backend.write(blob);
            dirty = false;
            touched = false;
            pendingChanges = 0;
        } catch (RuntimeException ignored) {
            // Keep dirty so a later observation or shutdown retries the write.
        }
    }

    private static void ensureLoadedLocked() {
        if (loaded || backend == null) return;
        loaded = true;
        try {
            String blob = backend.read();
            if (blob != null && !blob.isBlank()) decode(blob);
        } catch (RuntimeException ignored) {
            // A corrupt or unreadable blob starts the ledger empty; learning simply restarts.
        }
    }

    private static String encode() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<Long, Map<String, Entry>> sid : entries.entrySet()) {
            for (Map.Entry<String, Entry> item : sid.getValue().entrySet()) {
                if (out.length() > 0) out.append('\n');
                out.append(sid.getKey()).append('|').append(item.getKey()).append('|')
                        .append(item.getValue().weight).append('|').append(item.getValue().lastSeen)
                        .append('|').append(item.getValue().lastWeightAt);
            }
        }
        return out.toString();
    }

    private static void decode(String blob) {
        for (String line : blob.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String[] parts = trimmed.split("\\|");
            if (parts.length != 4 && parts.length != 5) continue;
            try {
                long sid = Long.parseLong(parts[0]);
                String pkg = normalizePackage(parts[1]);
                int weight = Integer.parseInt(parts[2]);
                long lastSeen = Long.parseLong(parts[3]);
                long lastWeightAt = parts.length == 5 ? Long.parseLong(parts[4]) : lastSeen;
                if (sid <= 0 || pkg == null || weight <= 0) continue;
                if (lastWeightAt < 0) lastWeightAt = lastSeen;
                int capped = Math.min(MAX_PACKAGE_WEIGHT, weight);
                long weightAt = Math.min(lastWeightAt, lastSeen);
                entries.computeIfAbsent(sid, ignored -> new LinkedHashMap<>())
                        .merge(pkg, new Entry(capped, lastSeen, weightAt),
                                (a, b) -> new Entry(Math.min(MAX_PACKAGE_WEIGHT, a.weight + b.weight),
                                        Math.max(a.lastSeen, b.lastSeen),
                                        Math.max(a.lastWeightAt, b.lastWeightAt)));
            } catch (NumberFormatException ignored) {
                // Skip a malformed line; other services still load.
            }
        }
    }
}

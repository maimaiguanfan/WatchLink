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
 * newest lastSeen) feeds the display-package chain, so the watch shows the real app
 * name and icon instead of falling back to the generic UMS package.
 *
 * Pure Java with a replaceable {@link Backend} so JVM tests run without Android.
 * When no backend is installed every entry point is a no-op and reads return null,
 * keeping existing unit tests and processes without the UMS hook unaffected.
 */
public final class LiveSourceLedger {
    public static final int HOST_PACKAGE_WEIGHT = 2;
    public static final int DATA_SOURCE_PACKAGE_WEIGHT = 1;
    private static final int MAX_PACKAGES_PER_SERVICE = 8;
    private static final long FLUSH_INTERVAL_MS = 5_000L;
    private static final int FLUSH_PENDING_THRESHOLD = 8;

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

        Entry(int weight, long lastSeen) {
            this.weight = weight;
            this.lastSeen = lastSeen;
        }
    }

    private static final Object LOCK = new Object();
    private static Backend backend;
    private static boolean loaded;
    private static boolean dirty;
    private static int pendingChanges;
    private static long lastFlushMs;
    private static final Map<Long, Map<String, Entry>> entries = new HashMap<>();

    private LiveSourceLedger() {}

    public static void install(Backend newBackend) {
        synchronized (LOCK) {
            backend = newBackend;
            loaded = false;
            dirty = false;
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
            flushLocked();
            backend = null;
            loaded = false;
            dirty = false;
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
            if (host != null) addWeight(service, host, HOST_PACKAGE_WEIGHT, now);
            if (source != null) addWeight(service, source, DATA_SOURCE_PACKAGE_WEIGHT, now);
            trim(service);
            dirty = true;
            pendingChanges++;
            if (pendingChanges >= FLUSH_PENDING_THRESHOLD || now - lastFlushMs >= FLUSH_INTERVAL_MS) {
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
                        || (value.weight == bestEntry.weight && value.lastSeen > bestEntry.lastSeen)) {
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

    /** Forces a flush of pending writes; no-op when nothing is dirty or not installed. */
    public static void flush() {
        synchronized (LOCK) {
            flushLocked();
        }
    }

    private static void addWeight(Map<String, Entry> service, String pkg, int weight, long now) {
        Entry old = service.get(pkg);
        service.put(pkg, new Entry((old == null ? 0 : old.weight) + weight, now));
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

    private static void flushLocked() {
        flushLocked(System.currentTimeMillis());
    }

    private static void flushLocked(long now) {
        lastFlushMs = now;
        if (backend == null || !dirty) return;
        String blob;
        try {
            blob = encode();
        } catch (RuntimeException ignored) {
            return;
        }
        try {
            backend.write(blob);
            dirty = false;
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
                        .append(item.getValue().weight).append('|').append(item.getValue().lastSeen);
            }
        }
        return out.toString();
    }

    private static void decode(String blob) {
        for (String line : blob.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String[] parts = trimmed.split("\\|");
            if (parts.length != 4) continue;
            try {
                long sid = Long.parseLong(parts[0]);
                String pkg = normalizePackage(parts[1]);
                int weight = Integer.parseInt(parts[2]);
                long lastSeen = Long.parseLong(parts[3]);
                if (sid <= 0 || pkg == null || weight <= 0) continue;
                entries.computeIfAbsent(sid, ignored -> new LinkedHashMap<>())
                        .merge(pkg, new Entry(weight, lastSeen),
                                (a, b) -> new Entry(a.weight + b.weight, Math.max(a.lastSeen, b.lastSeen)));
            } catch (NumberFormatException ignored) {
                // Skip a malformed line; other services still load.
            }
        }
    }
}

package io.github.watchlink.live;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Scans the UMS upk store ({@code <files>/store/*.upk}) inside the UMS process and publishes
 * the parsed catalog: field profiles for card mapping and official card identities for the
 * source list. No root, no su: the store is the UMS process's own directory.
 *
 * A fingerprint over the sorted file list (name|size|mtime) drives rescans. The caller checks
 * periodically (and on card events), so a changed store is picked up quickly; an unchanged store
 * is rescanned at most every 6 hours. The first check in each process always scans: the
 * published catalog lives in memory, so a process restart must not skip the rebuild while the
 * persisted fingerprint still matches. Missing/unreadable stores and scans yielding no card
 * at all leave the previous catalog untouched and are retried on the next check.
 */
public final class UpkScanner {
    public static final long RESCAN_INTERVAL_MS = 6L * 3600_000L;
    public static final String STORE_DIR_NAME = "store";
    private static final int MAX_UPK_BYTES = 8 * 1024 * 1024;

    /** Small persistence seam for the scan fingerprint/timestamp (backed by SharedPreferences). */
    public interface StateStore {
        String fingerprint();

        long scannedAt();

        void save(String fingerprint, long scannedAt);
    }

    /** Process-local catalog: profiles (serviceId -> slot candidates), cards (identity) and icon refs. */
    public record Catalog(Map<String, UpkArchive.Profile> profiles, Map<String, UpkArchive.Card> cards,
                          Map<String, UpkArchive.IconRef> icons) {
        public static final Catalog EMPTY = new Catalog(Map.of(), Map.of());

        public Catalog(Map<String, UpkArchive.Profile> profiles, Map<String, UpkArchive.Card> cards) {
            this(profiles, cards, Map.of());
        }

        public Catalog {
            profiles = Map.copyOf(profiles);
            cards = Map.copyOf(cards);
            icons = Map.copyOf(icons);
        }

        public UpkArchive.Profile profile(String serviceId) {
            return profiles.get(serviceId);
        }

        public UpkArchive.Card card(String serviceId) {
            return cards.get(serviceId);
        }

        public UpkArchive.IconRef icon(String serviceId) {
            return icons.get(serviceId);
        }
    }

    private static volatile Catalog published = Catalog.EMPTY;
    private static volatile boolean profileEnabled = true;

    private final File storeDir;
    private final StateStore state;
    private final LongSupplier clock;
    private final long rescanIntervalMs;
    /** True once a scan ran in this process instance; guards the persisted skip state. */
    private volatile boolean scannedInProcess;

    public UpkScanner(File storeDir, StateStore state, LongSupplier clock, long rescanIntervalMs) {
        this.storeDir = storeDir;
        this.state = state;
        this.clock = clock;
        this.rescanIntervalMs = rescanIntervalMs;
    }

    public static File storeDir(File filesDir) {
        return new File(filesDir, STORE_DIR_NAME);
    }

    /** The last catalog published in this process. */
    public static Catalog current() {
        return published;
    }

    public static void publish(Catalog catalog) {
        published = catalog == null ? Catalog.EMPTY : catalog;
    }

    public static void clearPublished() {
        published = Catalog.EMPTY;
    }

    /** Kill-switch for slot-profile mapping: false keeps the pure heuristic parser path. */
    public static boolean profileEnabled() {
        return profileEnabled;
    }

    public static void setProfileEnabled(boolean enabled) {
        profileEnabled = enabled;
    }

    /**
     * Rescans when this process has not scanned yet, the store fingerprint changed, or the
     * throttle window elapsed. Returns the new catalog, or null when the store is unavailable
     * or the scan was skipped.
     */
    public Catalog scanIfNeeded() {
        File[] files = upkFiles();
        if (files == null) return null;
        String fingerprint = fingerprint(files);
        long now = clock.getAsLong();
        if (scannedInProcess && state != null) {
            try {
                long elapsed = now - state.scannedAt();
                if (elapsed >= 0 && elapsed < rescanIntervalMs && fingerprint.equals(state.fingerprint())) {
                    return null;
                }
            } catch (RuntimeException ignored) {
                // Corrupt or unreadable scan metadata must not disable future catalog updates.
            }
        }
        return scan(files, fingerprint, now);
    }

    /** True once a scan completed in this process instance (the in-memory catalog is trustworthy). */
    public boolean scannedInProcess() {
        return scannedInProcess;
    }

    /** Rescans unconditionally; null when the store is unreadable or yields no card. */
    public Catalog scanNow() {
        File[] files = upkFiles();
        if (files == null) return null;
        return scan(files, fingerprint(files), clock.getAsLong());
    }

    private File[] upkFiles() {
        File[] files = storeDir == null ? null
                : storeDir.listFiles((dir, name) -> name.endsWith(".upk") && !name.startsWith("."));
        if (files == null) return null;
        Arrays.sort(files, Comparator.comparing(File::getName));
        return files;
    }

    private Catalog scan(File[] files, String fingerprint, long now) {
        Map<String, UpkArchive.Profile> profiles = new LinkedHashMap<>();
        Map<String, UpkArchive.Card> cards = new LinkedHashMap<>();
        Map<String, UpkArchive.IconRef> icons = new LinkedHashMap<>();
        for (File file : files) {
            if (Thread.currentThread().isInterrupted()) return null;
            byte[] bytes = readBounded(file);
            if (bytes == null) continue;
            UpkArchive.Parsed parsed = UpkArchive.parse(bytes);
            UpkArchive.Card card = parsed.card();
            if (card == null || card.serviceId().isEmpty()) continue;
            if (cards.put(card.serviceId(), card) != null) {
                // During a store update two versions may coexist. Keep all fields from
                // the same file, including missing icons or profiles.
                profiles.remove(card.serviceId());
                icons.remove(card.serviceId());
            }
            if (parsed.profile() != null && !parsed.profile().isEmpty()) {
                profiles.put(card.serviceId(), parsed.profile());
            }
            if (parsed.iconEntry() != null && !parsed.iconEntry().isEmpty()) {
                icons.put(card.serviceId(), new UpkArchive.IconRef(file.getName(), parsed.iconEntry()));
            }
        }
        Catalog catalog = new Catalog(profiles, cards, icons);
        // An empty result (store still empty, or every file unreadable/corrupt) is not a
        // trustworthy catalog: keep the previous one, do not mark scanned, and retry on the
        // next check instead of overwriting the UI snapshot or skipping for 6 hours.
        if (cards.isEmpty() || Thread.currentThread().isInterrupted()) return null;
        publish(catalog);
        scannedInProcess = true;
        if (state != null) {
            try {
                state.save(fingerprint, now);
            } catch (RuntimeException ignored) {
                // A failed state write only costs a rescan on the next call.
            }
        }
        return catalog;
    }

    /** SHA-256 over sorted name|size|mtime lines; changes whenever the store content changes. */
    public static String fingerprint(File[] sortedFiles) {
        StringBuilder lines = new StringBuilder();
        for (File file : sortedFiles) {
            lines.append(file.getName()).append('|').append(file.length()).append('|')
                    .append(file.lastModified()).append('\n');
        }
        return sha256(lines.toString());
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) hex.append(String.format(Locale.ROOT, "%02x", b));
            return hex.toString();
        } catch (NoSuchAlgorithmException unavailable) {
            return Integer.toHexString(value.hashCode());
        }
    }

    private static byte[] readBounded(File file) {
        if (file == null || !file.isFile() || file.length() <= 0 || file.length() > MAX_UPK_BYTES) {
            return null;
        }
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(file.length(), 1 << 20));
            byte[] buffer = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buffer)) > 0) {
                total += n;
                if (total > MAX_UPK_BYTES) return null;
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }
}

package io.github.watchlink.live;

import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class UpkScannerTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static final class MemoryState implements UpkScanner.StateStore {
        String fingerprint = "";
        long scannedAt;

        @Override public String fingerprint() {
            return fingerprint;
        }

        @Override public long scannedAt() {
            return scannedAt;
        }

        @Override public void save(String newFingerprint, long at) {
            fingerprint = newFingerprint;
            scannedAt = at;
        }
    }

    @After public void tearDown() {
        UpkScanner.clearPublished();
    }

    private static void write(File dir, String name, byte[] bytes) throws Exception {
        Files.write(new File(dir, name).toPath(), bytes);
    }

    @Test public void scansUpkFilesAndPublishesCatalog() throws Exception {
        File store = temp.newFolder("store");
        write(store, "a.upk", UpkTestFixtures.gameUpk());
        write(store, "b.upk", UpkTestFixtures.simpleUpk("9001", "降雨提醒"));
        MemoryState state = new MemoryState();
        UpkScanner scanner = new UpkScanner(store, state, () -> 1_000L, UpkScanner.RESCAN_INTERVAL_MS);

        UpkScanner.Catalog catalog = scanner.scanIfNeeded();
        assertNotNull(catalog);
        assertEquals(2, catalog.cards().size());
        assertEquals("游戏倒计时", catalog.card("536878737").name());
        assertEquals("降雨提醒", catalog.card("9001").name());
        assertNotNull(catalog.profile("536878737"));
        assertNull(catalog.profile("9001"));
        assertSame(catalog, UpkScanner.current());
        assertEquals(1_000L, state.scannedAt);
        assertFalse(state.fingerprint.isEmpty());
    }

    @Test public void skipsWhenFingerprintUnchangedWithinInterval() throws Exception {
        File store = temp.newFolder("store");
        write(store, "a.upk", UpkTestFixtures.gameUpk());
        MemoryState state = new MemoryState();
        AtomicLong clock = new AtomicLong(1_000L);
        UpkScanner scanner = new UpkScanner(store, state, clock::get, UpkScanner.RESCAN_INTERVAL_MS);
        assertNotNull(scanner.scanIfNeeded());
        assertNull(scanner.scanIfNeeded());
        clock.set(1_000L + UpkScanner.RESCAN_INTERVAL_MS - 1);
        assertNull(scanner.scanIfNeeded());
        clock.set(1_000L + UpkScanner.RESCAN_INTERVAL_MS);
        assertNotNull(scanner.scanIfNeeded());
    }

    @Test public void firstScanInNewProcessIsNotSkippedByPersistedState() throws Exception {
        File store = temp.newFolder("restart-store");
        write(store, "a.upk", UpkTestFixtures.gameUpk());
        MemoryState state = new MemoryState();
        UpkScanner first = new UpkScanner(store, state, () -> 1_000L, UpkScanner.RESCAN_INTERVAL_MS);
        assertNotNull(first.scanIfNeeded());
        assertNotNull(state.fingerprint);
        UpkScanner.clearPublished();

        // Simulated process restart: same persisted fingerprint/timestamp, fresh in-memory catalog.
        clockless:
        {
            UpkScanner restarted = new UpkScanner(store, state, () -> 2_000L, UpkScanner.RESCAN_INTERVAL_MS);
            assertFalse(restarted.scannedInProcess());
            UpkScanner.Catalog catalog = restarted.scanIfNeeded();
            assertNotNull(catalog);
            assertTrue(restarted.scannedInProcess());
            assertEquals("游戏倒计时", catalog.card("536878737").name());
            assertNotNull(UpkScanner.current().card("536878737"));
            // After the first scan the persisted fingerprint suppresses repeats again.
            assertNull(restarted.scanIfNeeded());
        }
    }

    @Test public void rescansWhenStoreChangesWithinInterval() throws Exception {
        File store = temp.newFolder("store");
        write(store, "a.upk", UpkTestFixtures.gameUpk());
        MemoryState state = new MemoryState();
        UpkScanner scanner = new UpkScanner(store, state, () -> 1_000L, UpkScanner.RESCAN_INTERVAL_MS);
        assertNotNull(scanner.scanIfNeeded());
        assertNull(scanner.scanIfNeeded());
        write(store, "b.upk", UpkTestFixtures.simpleUpk("9001", "降雨提醒"));
        UpkScanner.Catalog rescan = scanner.scanIfNeeded();
        assertNotNull(rescan);
        assertEquals(2, rescan.cards().size());
    }

    @Test public void missingMetadataAndClockRollbackCannotSuspendScanning() throws Exception {
        File store = temp.newFolder("clock-store");
        write(store, "a.upk", UpkTestFixtures.gameUpk());
        UpkScanner noState = new UpkScanner(store, null, () -> 1_000L, UpkScanner.RESCAN_INTERVAL_MS);
        assertNotNull(noState.scanIfNeeded());
        assertNotNull(noState.scanIfNeeded());
        AtomicLong clock = new AtomicLong(2_000L);
        UpkScanner scanner = new UpkScanner(store, new MemoryState(), clock::get, UpkScanner.RESCAN_INTERVAL_MS);
        assertNotNull(scanner.scanIfNeeded());
        clock.set(1_000L);
        assertNotNull(scanner.scanIfNeeded());
    }

    @Test public void replacementCardDoesNotInheritOldIconsAndFields() throws Exception {
        File store = temp.newFolder("replacement-store");
        write(store, "v1.upk", UpkTestFixtures.upk(UpkTestFixtures.GAME_CONFIG,
                java.util.Map.of("pages/index.json", UpkTestFixtures.GAME_PAGE),
                java.util.Map.of("assets/images/logo.png", new byte[]{1})));
        write(store, "v2.upk", UpkTestFixtures.simpleUpk("536878737", "新版"));
        UpkScanner scanner = new UpkScanner(store, new MemoryState(), () -> 1_000L, UpkScanner.RESCAN_INTERVAL_MS);
        UpkScanner.Catalog catalog = scanner.scanIfNeeded();
        assertEquals("新版", catalog.card("536878737").name());
        assertNull(catalog.profile("536878737"));
        assertNull(catalog.icon("536878737"));
    }

    @Test public void missingStoreLeavesStateUntouched() {
        File store = temp.getRoot().toPath().resolve("missing").toFile();
        MemoryState state = new MemoryState();
        UpkScanner scanner = new UpkScanner(store, state, () -> 1_000L, UpkScanner.RESCAN_INTERVAL_MS);
        assertNull(scanner.scanIfNeeded());
        assertEquals(0L, state.scannedAt);
    }

    @Test public void emptyStoreDoesNotPublishOrPersistState() throws Exception {
        File store = temp.newFolder("empty-store");
        MemoryState state = new MemoryState();
        UpkScanner scanner = new UpkScanner(store, state, () -> 1_000L, UpkScanner.RESCAN_INTERVAL_MS);
        assertNull(scanner.scanIfNeeded());
        assertFalse(scanner.scannedInProcess());
        assertEquals(0L, state.scannedAt);
        assertEquals("", state.fingerprint);
        assertSame(UpkScanner.Catalog.EMPTY, UpkScanner.current());
    }

    @Test public void allCorruptStoreLeavesStateUntouched() throws Exception {
        File store = temp.newFolder("corrupt-store");
        write(store, "a-bad.upk", "garbage".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        MemoryState state = new MemoryState();
        UpkScanner scanner = new UpkScanner(store, state, () -> 1_000L, UpkScanner.RESCAN_INTERVAL_MS);
        assertNull(scanner.scanIfNeeded());
        assertFalse(scanner.scannedInProcess());
        assertEquals(0L, state.scannedAt);
    }

    @Test public void corruptFileIsSkippedWithoutFailingTheScan() throws Exception {
        File store = temp.newFolder("store");
        write(store, "a-bad.upk", "garbage".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        write(store, "b-good.upk", UpkTestFixtures.simpleUpk("9001", "降雨提醒"));
        MemoryState state = new MemoryState();
        UpkScanner scanner = new UpkScanner(store, state, () -> 1_000L, UpkScanner.RESCAN_INTERVAL_MS);
        UpkScanner.Catalog catalog = scanner.scanIfNeeded();
        assertNotNull(catalog);
        assertEquals(1, catalog.cards().size());
        assertEquals("降雨提醒", catalog.card("9001").name());
    }

    @Test public void scanRecordsOfficialIconReferenceForCards() throws Exception {
        File store = temp.newFolder("icon-store");
        String config = """
                {"identifier":{"id":"8001","url":"com.oplus.clock","name":"时钟计时",
                 "icons":["@image:images/timerLogo.png"]},
                 "intent":{"domain":"tips"}}
                """;
        byte[] bytes = UpkTestFixtures.upk(config, null,
                java.util.Map.of("assets/images/timerLogo.png", new byte[]{1, 2, 3}));
        write(store, "clock-card.upk", bytes);
        MemoryState state = new MemoryState();
        UpkScanner scanner = new UpkScanner(store, state, () -> 1_000L, UpkScanner.RESCAN_INTERVAL_MS);

        UpkScanner.Catalog catalog = scanner.scanIfNeeded();
        assertNotNull(catalog);
        UpkArchive.IconRef ref = catalog.icon("8001");
        assertNotNull(ref);
        assertEquals("clock-card.upk", ref.upkName());
        assertEquals("assets/images/timerLogo.png", ref.entryName());
        assertEquals(ref, UpkScanner.current().icon("8001"));
    }
}

package io.github.watchlink.live;

import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

public class LiveSourceLedgerTest {
    private static final class MemoryBackend implements LiveSourceLedger.Backend {
        String blob = "";
        int writes;

        @Override public String read() {
            return blob;
        }

        @Override public void write(String value) {
            blob = value;
            writes++;
        }
    }

    @After public void tearDown() {
        LiveSourceLedger.shutdown();
    }

    @Test public void notInstalledIsNoOp() {
        LiveSourceLedger.observe(42L, "com.jingdong.app.mall", "com.jingdong.app.mall");
        assertNull(LiveSourceLedger.bestPkg(42L));
        assertTrue(LiveSourceLedger.snapshot().isEmpty());
        assertFalse(LiveSourceLedger.installed());
    }

    @Test public void gameOnlyModeIgnoresObservationsAndKeepsPriorSettingsAvailableToPicker() {
        MemoryBackend storage = new MemoryBackend();
        LiveSourceLedger.install(storage);
        LiveSourceLedger.observe(10L, "com.example.first", "");
        int before = storage.writes;
        LiveSourceLedger.setLearningEnabled(false);
        assertFalse(LiveSourceLedger.installed());
        LiveSourceLedger.observe(11L, "com.example.second", "");
        assertEquals(before, storage.writes);
        assertEquals(java.util.Set.of(10L), LiveSourceLedger.snapshot().keySet());
        LiveSourceLedger.setLearningEnabled(true);
        assertTrue(LiveSourceLedger.installed());
        LiveSourceLedger.observe(11L, "com.example.second", "");
        assertEquals("com.example.second", LiveSourceLedger.bestPkg(11L));
    }

    @Test public void hostPackageOutweighsDataSourcePackage() {
        LiveSourceLedger.install(new MemoryBackend());
        LiveSourceLedger.observe(500L, "com.jingdong.app.mall", "com.taobao.taobao", 1_000L);
        assertEquals("com.jingdong.app.mall", LiveSourceLedger.bestPkg(500L));
    }

    @Test public void ignoresGenericAndInvalidPackages() {
        LiveSourceLedger.install(new MemoryBackend());
        LiveSourceLedger.observe(600L, "com.oplus.pantanal.ums", "   ", 1_000L);
        assertNull(LiveSourceLedger.bestPkg(600L));
        LiveSourceLedger.observe(600L, "com.oplus.pantanal.ums", "com.jingdong.app.mall", 2_000L);
        assertEquals("com.jingdong.app.mall", LiveSourceLedger.bestPkg(600L));
        LiveSourceLedger.observe(0L, "com.sankuai.meituan", "", 3_000L);
        assertNull(LiveSourceLedger.bestPkg(0L));
    }

    @Test public void samePackageFromBothSignalsIsCountedOnce() {
        LiveSourceLedger.install(new MemoryBackend());
        LiveSourceLedger.observe(610L, "com.sankuai.meituan", "com.sankuai.meituan", 1_000L);
        List<LiveSourceLedger.SourceWeight> candidates = LiveSourceLedger.snapshot().get(610L);
        assertNotNull(candidates);
        assertEquals(1, candidates.size());
        assertEquals("com.sankuai.meituan", candidates.get(0).pkg());
        assertEquals(LiveSourceLedger.HOST_PACKAGE_WEIGHT, candidates.get(0).weight());
    }

    @Test public void weightsAccumulateAndFlipWinner() {
        LiveSourceLedger.install(new MemoryBackend());
        long step = LiveSourceLedger.OBSERVATION_COOLDOWN_MS;
        LiveSourceLedger.observe(700L, "com.a.app", "com.b.app", 1_000L);
        assertEquals("com.a.app", LiveSourceLedger.bestPkg(700L));
        LiveSourceLedger.observe(700L, "com.b.app", "", 1_000L + step);
        // B has 1+2=3 > A 2; another round for A brings it back ahead.
        assertEquals("com.b.app", LiveSourceLedger.bestPkg(700L));
        LiveSourceLedger.observe(700L, "com.a.app", "", 1_000L + step * 2);
        assertEquals("com.a.app", LiveSourceLedger.bestPkg(700L));
    }

    @Test public void pollingWithinCooldownDoesNotInflateWeight() {
        LiveSourceLedger.install(new MemoryBackend());
        long t = 10_000_000L;
        for (int i = 0; i < 20; i++) {
            LiveSourceLedger.observe(701L, "com.a.app", "", t + i * 1_000L);
        }
        List<LiveSourceLedger.SourceWeight> candidates = LiveSourceLedger.snapshot().get(701L);
        assertEquals(1, candidates.size());
        assertEquals(LiveSourceLedger.HOST_PACKAGE_WEIGHT, candidates.get(0).weight());
        // lastSeen still follows the latest observation for tie-breaking.
        assertEquals(t + 19_000L, candidates.get(0).lastSeen());
    }

    @Test public void repeatedObservationsRespectWeightCap() {
        LiveSourceLedger.install(new MemoryBackend());
        long t = 20_000_000L;
        for (int i = 0; i < 80; i++) {
            LiveSourceLedger.observe(702L, "com.a.app", "", t + i * LiveSourceLedger.OBSERVATION_COOLDOWN_MS);
        }
        assertEquals(LiveSourceLedger.MAX_PACKAGE_WEIGHT,
                LiveSourceLedger.snapshot().get(702L).get(0).weight());
    }

    @Test public void staleCandidateDecaysSoNewerSourceCanOvertake() {
        LiveSourceLedger.install(new MemoryBackend());
        long t = 30_000_000L;
        LiveSourceLedger.observe(703L, "com.a.app", "", t);
        long week = 7L * 24 * 3600_000L;
        LiveSourceLedger.observe(703L, "com.b.app", "", t + 8 * week);
        assertEquals("com.b.app", LiveSourceLedger.bestPkg(703L));
        assertEquals(1, LiveSourceLedger.snapshot().get(703L).get(1).weight());
    }

    @Test public void eachElapsedWeekDecaysOnlyOnceEvenAcrossRestart() {
        MemoryBackend backend = new MemoryBackend();
        backend.blob = "703|com.a.app|32|1000|1000";
        LiveSourceLedger.install(backend);
        long week = 7L * 24 * 3600_000L;
        long first = 1_000L + week + 10_000L;
        LiveSourceLedger.observe(703L, "com.b.app", "", first);
        LiveSourceLedger.observe(703L, "com.b.app", "", first + 1_000L);
        assertEquals(16, LiveSourceLedger.snapshot().get(703L).get(0).weight());
        LiveSourceLedger.shutdown();
        LiveSourceLedger.install(backend);
        LiveSourceLedger.observe(703L, "com.b.app", "", first + 2_000L);
        assertEquals(16, LiveSourceLedger.snapshot().get(703L).get(0).weight());
        LiveSourceLedger.observe(703L, "com.b.app", "", 1_000L + 2 * week);
        LiveSourceLedger.SourceWeight winner = LiveSourceLedger.snapshot().get(703L).get(0);
        assertEquals("com.a.app", winner.pkg());
        assertEquals(8, winner.weight());
        assertEquals(1_000L, winner.lastSeen());
    }

    @Test public void pollingWithinCooldownFlushesPendingChangesAtTheNormalInterval() {
        MemoryBackend backend = new MemoryBackend();
        LiveSourceLedger.install(backend);
        LiveSourceLedger.observe(1L, "com.first", "", 100_000L);
        LiveSourceLedger.observe(2L, "com.second", "", 101_000L);
        assertEquals(1, backend.writes);
        LiveSourceLedger.observe(2L, "com.second", "", 131_000L);
        assertEquals(2, backend.writes);
        assertTrue(backend.blob.contains("2|com.second|"));
    }

    @Test public void persistedLedgerFitsBackendAndRetainsRecentSources() {
        MemoryBackend backend = new MemoryBackend();
        LiveSourceLedger.install(backend);
        for (long i = 1; i <= 800; i++) {
            LiveSourceLedger.observe(i, "com.example." + "a".repeat(70), "com.second", 100_000L + i);
        }
        LiveSourceLedger.shutdown();
        assertTrue(backend.blob.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                <= LiveSourceLedger.MAX_BLOB_BYTES);
        LiveSourceLedger.install(backend);
        assertNull(LiveSourceLedger.bestPkg(1L));
        assertEquals(2, LiveSourceLedger.snapshot().get(800L).size());
        assertEquals("com.example." + "a".repeat(70), LiveSourceLedger.bestPkg(800L));
    }

    @Test public void equalWeightAndTimeTieBreakMatchesSnapshotOrdering() {
        LiveSourceLedger.install(new MemoryBackend());
        LiveSourceLedger.observe(704L, "com.b.app", "", 1_000L);
        LiveSourceLedger.observe(704L, "com.a.app", "", 1_000L);
        assertEquals("com.a.app", LiveSourceLedger.bestPkg(704L));
        assertEquals(List.of("com.a.app", "com.b.app"),
                LiveSourceLedger.snapshot().get(704L).stream()
                        .map(LiveSourceLedger.SourceWeight::pkg).toList());
    }

    @Test public void lastSeenRefreshesPersistAfterWeightCap() {
        MemoryBackend backend = new MemoryBackend();
        LiveSourceLedger.install(backend);
        long t = 100_000_000L;
        long step = LiveSourceLedger.OBSERVATION_COOLDOWN_MS;
        int rounds = LiveSourceLedger.MAX_PACKAGE_WEIGHT / LiveSourceLedger.HOST_PACKAGE_WEIGHT;
        for (int i = 0; i < rounds; i++) {
            LiveSourceLedger.observe(706L, "com.a.app", "", t + i * step);
        }
        assertEquals(LiveSourceLedger.MAX_PACKAGE_WEIGHT,
                LiveSourceLedger.snapshot().get(706L).get(0).weight());
        long late = t + rounds * step + 10_000L;
        LiveSourceLedger.observe(706L, "com.a.app", "", late);
        long later = late + 5 * 60_000L + 1_000L;
        LiveSourceLedger.observe(706L, "com.a.app", "", later);
        assertTrue("expected persisted lastSeen " + later + " in " + backend.blob,
                backend.blob.contains("|" + later));
    }

    @Test public void legacyFourFieldBlobStillLoads() {
        MemoryBackend backend = new MemoryBackend();
        backend.blob = "705|com.a.app|3|1000";
        LiveSourceLedger.install(backend);
        assertEquals("com.a.app", LiveSourceLedger.bestPkg(705L));
        assertEquals(3, LiveSourceLedger.snapshot().get(705L).get(0).weight());
        LiveSourceLedger.observe(705L, "com.a.app", "", 1_000L + LiveSourceLedger.OBSERVATION_COOLDOWN_MS);
        assertEquals(5, LiveSourceLedger.snapshot().get(705L).get(0).weight());
    }

    @Test public void equalWeightsPreferNewestObservation() {
        LiveSourceLedger.install(new MemoryBackend());
        LiveSourceLedger.observe(710L, "", "com.a.app", 1_000L);
        LiveSourceLedger.observe(710L, "", "com.b.app", 2_000L);
        assertEquals("com.b.app", LiveSourceLedger.bestPkg(710L));
        LiveSourceLedger.observe(710L, "", "com.a.app", 3_000L);
        assertEquals("com.a.app", LiveSourceLedger.bestPkg(710L));
    }

    @Test public void normalizesCaseAndTrims() {
        LiveSourceLedger.install(new MemoryBackend());
        LiveSourceLedger.observe(720L, "  Com.JingDong.App.Mall ", "", 1_000L);
        assertEquals("com.jingdong.app.mall", LiveSourceLedger.bestPkg(720L));
    }

    @Test public void capsCandidatesPerService() {
        LiveSourceLedger.install(new MemoryBackend());
        for (int i = 0; i < 12; i++) {
            LiveSourceLedger.observe(730L, "com.app.p" + i, "", 1_000L + i);
        }
        List<LiveSourceLedger.SourceWeight> candidates = LiveSourceLedger.snapshot().get(730L);
        assertEquals(8, candidates.size());
        // Dedicated host weights are equal; the newest observations survive trimming.
        assertEquals("com.app.p11", LiveSourceLedger.bestPkg(730L));
    }

    @Test public void persistsAcrossShutdownAndReload() {
        MemoryBackend backend = new MemoryBackend();
        LiveSourceLedger.install(backend);
        LiveSourceLedger.observe(800L, "com.sankuai.meituan", "", 1_000L);
        LiveSourceLedger.shutdown();
        assertTrue(backend.blob.contains("800|com.sankuai.meituan|2|1000"));
        LiveSourceLedger.install(backend);
        assertEquals("com.sankuai.meituan", LiveSourceLedger.bestPkg(800L));
    }

    @Test public void corruptBackendStartsEmptyAndKeepsLearning() {
        MemoryBackend backend = new MemoryBackend();
        backend.blob = "not-a-ledger\nbroken|line\n800|bad pkg|2|1";
        LiveSourceLedger.install(backend);
        assertNull(LiveSourceLedger.bestPkg(800L));
        LiveSourceLedger.observe(800L, "com.taobao.taobao", "", 1_000L);
        assertEquals("com.taobao.taobao", LiveSourceLedger.bestPkg(800L));
    }

    @Test public void snapshotOrdersBestCandidateFirst() {
        LiveSourceLedger.install(new MemoryBackend());
        LiveSourceLedger.observe(900L, "com.a.app", "com.b.app", 1_000L);
        Map<Long, List<LiveSourceLedger.SourceWeight>> snapshot = LiveSourceLedger.snapshot();
        assertEquals(List.of("com.a.app", "com.b.app"),
                snapshot.get(900L).stream().map(LiveSourceLedger.SourceWeight::pkg).toList());
    }
}

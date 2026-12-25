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
        LiveSourceLedger.observe(700L, "com.a.app", "com.b.app", 1_000L);
        assertEquals("com.a.app", LiveSourceLedger.bestPkg(700L));
        LiveSourceLedger.observe(700L, "com.b.app", "", 2_000L);
        LiveSourceLedger.observe(700L, "com.b.app", "", 3_000L);
        assertEquals("com.b.app", LiveSourceLedger.bestPkg(700L));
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

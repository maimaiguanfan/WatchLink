package io.github.watchlink.live;

import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

public class LiveSourceLearningTest {
    private static final class MemoryBackend implements LiveSourceLedger.Backend {
        String blob = "";

        @Override public String read() {
            return blob;
        }

        @Override public void write(String value) {
            blob = value;
        }
    }

    private static final String ORDER_ROW = "{\"orderId\":\"123456789\",\"mainContent\":\"骑手已取餐\","
            + "\"subContent\":\"预计8分钟送达\",\"dataSourcePkgName\":\"com.jingdong.app.mall\"}";

    @After public void tearDown() {
        LiveSourceLedger.shutdown();
    }

    @Test public void withoutLedgerTheParserKeepsLegacyPackageAndKey() {
        PantanalFluidParser.Capture capture = PantanalFluidParser.captureDecisionRow(
                900L, "", "com.oplus.pantanal.ums", "LIFE", "takeout", ORDER_ROW, "");
        assertNotNull(capture.payload());
        assertEquals(LiveWindowPayload.DEFAULT_PACKAGE, capture.payload().packageName());
        assertEquals("ums:900:default", capture.stableKey());
        assertNull(capture.legacyStableKey());
    }

    @Test public void learnedPackageUpgradesDisplayPackageAndExposesLegacyKey() {
        LiveSourceLedger.install(new MemoryBackend());
        PantanalFluidParser.Capture capture = PantanalFluidParser.captureDecisionRow(
                900L, "", "com.oplus.pantanal.ums", "LIFE", "takeout", ORDER_ROW, "");
        assertNotNull(capture.payload());
        assertEquals("com.jingdong.app.mall", capture.payload().packageName());
        assertTrue(capture.stableKey().startsWith("ums:order:"));
        assertEquals("ums:900:default", capture.legacyStableKey());
        assertEquals("com.jingdong.app.mall", LiveSourceLedger.bestPkg(900L));
    }

    @Test public void alreadyLearnedPackageResolvesWithoutNewLearning() {
        LiveSourceLedger.install(new MemoryBackend());
        LiveSourceLedger.observe(901L, "com.sankuai.meituan", "", 1_000L);
        // No dataSourcePkgName here: the row can only resolve through the ledger.
        String row = "{\"mainContent\":\"骑手已取餐\",\"subContent\":\"预计8分钟送达\"}";
        PantanalFluidParser.Capture capture = PantanalFluidParser.captureDecisionRow(
                901L, "inst-1", "com.oplus.pantanal.ums", "LIFE", "takeout", row, "");
        assertNotNull(capture.payload());
        assertEquals("com.sankuai.meituan", capture.payload().packageName());
        assertEquals("ums:901:inst-1", capture.stableKey());
        assertNull(capture.legacyStableKey());
    }

    @Test public void learnedPackageWithoutOrderKeyKeepsKeyStable() {
        LiveSourceLedger.install(new MemoryBackend());
        String row = "{\"mainContent\":\"骑手已取餐\",\"subContent\":\"预计8分钟送达\","
                + "\"dataSourcePkgName\":\"com.jingdong.app.mall\"}";
        PantanalFluidParser.Capture capture = PantanalFluidParser.captureDecisionRow(
                902L, "inst-2", "com.oplus.pantanal.ums", "LIFE", "takeout", row, "");
        assertNotNull(capture.payload());
        assertEquals("com.jingdong.app.mall", capture.payload().packageName());
        assertEquals("ums:902:inst-2", capture.stableKey());
        assertNull(capture.legacyStableKey());
    }

    @Test public void pushKeyUsesLearnedPackageAndExposesLegacyKey() {
        LiveSourceLedger.install(new MemoryBackend());
        String ui = "{\"ui_data\":{\"serviceId\":268451933,\"fluidTitle\":\"京东外卖\","
                + "\"fluidContent\":\"骑手配送中\",\"dataSourcePkgName\":\"com.jingdong.app.mall\"}}";
        PantanalFluidParser.Capture capture = PantanalFluidParser.capturePushData(
                30001, 77, "jd_takeout", "takeout_card", "jd", ui, "", "");
        assertNotNull(capture.payload());
        assertEquals("com.jingdong.app.mall", capture.payload().packageName());
        assertTrue(capture.stableKey().startsWith("ums:push:cid:77:"));
        assertNotNull(capture.legacyStableKey());
        assertTrue(capture.legacyStableKey().startsWith("ums:push:cid:77:"));
        assertNotEquals(capture.stableKey(), capture.legacyStableKey());
        assertEquals("com.jingdong.app.mall", LiveSourceLedger.bestPkg(268451933L));
    }
}

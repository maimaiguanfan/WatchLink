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

    @Test public void sharedServiceHistoryCannotMoveCurrentCardsIntoAnAllowedPackage() {
        LiveSourceLedger.install(new MemoryBackend());
        long now = System.currentTimeMillis();
        for (int i = 10; i > 0; i--) {
            LiveSourceLedger.observe(907L, "demo.previously.allowed", "", now - i * 120_000L);
        }
        String row = "{\"mainContent\":\"骑手已取餐\",\"subContent\":\"预计8分钟送达\"}";
        var current = PantanalFluidParser.parseDecisionRow(907L, "order", "demo.current", "LIFE", "takeout", row, "");
        assertEquals("pkg:demo.current", LiveGateKey.of(current));
        var source = PantanalFluidParser.parseDecisionRow(907L, "order", LiveWindowPayload.DEFAULT_PACKAGE,
                "LIFE", "takeout", ORDER_ROW, "");
        assertEquals("pkg:com.jingdong.app.mall", LiveGateKey.of(source));
        String push = "{\"ui_data\":{\"serviceId\":907,\"launchPackage\":\"demo.target\","
                + "\"hostPackage\":\"demo.publisher\",\"fluidTitle\":\"外卖\",\"fluidContent\":\"骑手配送中\"}}";
        var target = PantanalFluidParser.parsePushData(30001, 77, "takeout", "takeout_card", "", push, "", "");
        assertEquals("demo.previously.allowed", LiveSourceLedger.bestPkg(907L));
        assertEquals("pkg:demo.target", LiveGateKey.of(target));
        assertEquals("demo.publisher", target.originPackage());
    }

    @Test public void seedlingEnvelopeResolvesServiceAndExplicitOrderWithoutUsingRandomSuffix() {
        LiveSourceLedger.install(new MemoryBackend());
        String data = """
                {"card_unique_key":"13&0&3_sid=7102_rk=_sk=sample",
                 "options":{"dataSourcePkgName":"com.jingdong.app.mall"},
                 "ui_data":{"orderId":"synthetic","mainContent":"商家已出餐"}}
                """;
        var p = PantanalFluidParser.parsePushData(1, 13, "takeout", "", "", data, "", "");
        assertEquals("com.jingdong.app.mall", LiveSourceLedger.bestPkg(7102));
        assertEquals("com.jingdong.app.mall", p.packageName());
        assertEquals("ums:push:order:" + DeliveryIdentity.order(p.packageName(), "synthetic"), p.stableKey());
        var unknownService = PantanalFluidParser.parsePushData(1, 13, "takeout", "", "",
                data.replace("_sid=7102", ""), "", "");
        assertEquals(p.stableKey(), unknownService.stableKey());
        var noOrder = PantanalFluidParser.parsePushData(1, 13, "takeout", "", "",
                data.replace("\"orderId\":\"synthetic\",", ""), "", "");
        assertTrue(noOrder.stableKey().startsWith("ums:push:cid:"));
        assertTrue(noOrder.deliveryIdentity().isEmpty());
        assertNull(PantanalFluidParser.parsePushData(1, 13, "takeout", "", "",
                data.replace("7102", "268451854"), "", ""));
    }

    @Test public void seedlingInstanceMatchesDecisionAndConflictingAliasesNeverSelectAnotherInstance() {
        String raw = """
                {"service_id":"7102", "service_instance_id":"demo",
                 "ui_data":{"launchPackage":"me.ele","mainContent":"商家已出餐"}}
                """;
        var p = PantanalFluidParser.parsePushData(1, 13, "takeout", "", "", raw, "", "");
        var row = PantanalFluidParser.parseDecisionRow(7102, "demo", "me.ele", "", "takeout", raw, "");
        assertEquals("ums:7102:demo", p.stableKey());
        assertEquals(row.stableKey(), p.stableKey());
        assertEquals(row.taskIdentity(), p.taskIdentity());
        var conflict = PantanalFluidParser.parsePushData(1, 13, "takeout", "", "",
                raw.replace("\"ui_data\"", "\"instanceId\":\"other\",\"ui_data\""), "", "");
        assertTrue(conflict.stableKey().startsWith("ums:push:cid:"));
        assertTrue(conflict.taskIdentity().isEmpty());
    }
}

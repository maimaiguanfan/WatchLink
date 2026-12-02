package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic fixtures exercising the already supported field names, not OEM schema claims. */
public class DeliveryParsingTest {
    private static final String APP = "com.sankuai.meituan";
    private static final String PROXY = "example.proxy";
    private static LiveWindowPayload row(String current, String fallback) {
        return PantanalFluidParser.parseDecisionRow(268451901, "instance", PROXY, "LIFE", "takeout", current, fallback);
    }
    private static LiveWindowPayload notification(String config, String text, String big) {
        return PantanalFluidParser.parsePromotedNotification("order-notification", PROXY, "代理应用",
                2, true, "ProgressStyle", config, "外卖进度", text, big, "", "", -1, 0, false);
    }
    @Test public void currentBusinessFieldsBeatStaticParametersEvenAcrossSchemas() {
        var p = row("{\"mainContent\":\"骑手正在送货\",\"subContent\":\"还有5分钟\",\"progress\":8,\"progressCount\":10}",
                "{\"targetPackage\":\"com.sankuai.meituan\",\"orderId\":\"fixture-1\",\"fluidTitle\":\"商家正在备餐\",\"fluidContent\":\"请稍候\",\"capsuleTitle\":\"备餐中\",\"currentProgress\":10}");
        assertEquals(APP, p.packageName());
        assertEquals("骑手正在送货", p.title());
        assertEquals("还有5分钟", p.text());
        assertEquals(80, p.progress());
        assertFalse(p.toSmartEdgeJson().contains("备餐"));
        assertEquals(DeliveryIdentity.order(APP, "fixture-1"), p.deliveryIdentity());
        assertFalse(p.toSmartEdgeJson().contains("fixture-1"));
    }
    @Test public void emptyBusinessUsesParameterTemplateAndMetadataOnlyDoesNotEraseIt() {
        var p = row("{\"orderId\":\"fixture-2\",\"targetPackage\":\"com.sankuai.meituan\"}",
                "{\"mainContent\":\"商家正在备餐\",\"subContent\":\"请稍候\"}");
        assertEquals("商家正在备餐", p.title());
        assertTrue(DeliveryIdentity.valid(p.deliveryIdentity()));
    }
    @Test public void currentRootFieldsBeatEarlierNestedHistoryFields() {
        var p = row("{\"old\":{\"fluidTitle\":\"商家正在备餐\",\"fluidContent\":\"请稍候\"},\"mainContent\":\"骑手正在送货\",\"subContent\":\"5分钟\"}", "");
        assertEquals("骑手正在送货", p.title());
    }
    @Test public void explicitConfigTargetControlsNativePackageAndKeepsProducerIdentity() {
        var p = notification("{\"targetPackage\":\"com.sankuai.meituan\",\"orderId\":\"fixture-1\",\"mainContent\":\"骑手正在送货\",\"subContent\":\"5分钟\"}", "商家正在备餐", "");
        assertEquals(APP, p.packageName());
        assertEquals(PROXY, p.originPackage());
        assertEquals("骑手正在送货", p.title());
        assertTrue(p.notificationKey().contains(APP));
        assertTrue(p.toSmartEdgeJson().contains(APP));
        assertFalse(p.toSmartEdgeJson().contains(PROXY));
        assertEquals("daemon:order-notification", p.stableKey());
    }
    @Test public void oldConfigCannotMaskNewExpandedNotificationStage() {
        var p = notification("{\"targetPackage\":\"com.sankuai.meituan\",\"mainContent\":\"商家正在备餐\"}",
                "商家正在备餐", "骑手正在送货，预计5分钟");
        assertEquals(APP, p.packageName());
        assertTrue(p.text().contains("骑手正在送货"));
        assertFalse(p.toSmartEdgeJson().contains("备餐"));
    }
    @Test public void expandedDeliveryTextBeatsCollapsedOldStatusWithoutConfig() {
        var p = notification(null, "商家正在备餐", "骑手正在送货");
        assertEquals("骑手正在送货", p.text());
        assertEquals("骑手正在送货", p.capsuleContent());
        assertEquals(PROXY, p.packageName());
        assertEquals("", p.deliveryIdentity());
    }
    @Test public void noBusinessPackageIsInferredFromBrandOrTakeoutText() {
        var p = notification("{\"appName\":\"美团\",\"orderId\":\"fixture-3\"}", "美团外卖配送中", "");
        assertEquals(PROXY, p.packageName());
        assertNotEquals(DeliveryIdentity.order(APP, "fixture-3"), p.deliveryIdentity());
    }
    @Test public void conflictingExplicitPackagesDoNotRelabelProxy() {
        var p = notification("{\"targetPackage\":\"com.sankuai.meituan\",\"launchPackage\":\"me.ele\"}", "配送中", "");
        assertEquals(PROXY, p.packageName());
        p = notification("{\"targetPackage\":\"com.sankuai.meituan\",\"nested\":{\"targetPackage\":\"me.ele\"}}", "配送中", "");
        assertEquals(PROXY, p.packageName());
    }
    @Test public void conflictingOrdersCannotBeCorrelated() {
        var p = row("{\"targetPackage\":\"com.sankuai.meituan\",\"orderId\":\"fixture-a\",\"nested\":{\"orderId\":\"fixture-b\"},\"mainContent\":\"配送中\"}", "");
        assertEquals("", p.deliveryIdentity());
    }
    @Test public void identitySurvivesCopiesAndAffectsCaptureDeduplication() {
        var p = notification("{\"targetPackage\":\"com.sankuai.meituan\",\"orderId\":\"fixture-a\"}", "配送中", "");
        var copy = p.withStableKey("delivery:fixture").withOperation(1).withBusinessKind("DELIVERY").withPickupIdentity("");
        assertEquals(p.deliveryIdentity(), copy.deliveryIdentity());
        assertEquals(PROXY, copy.originPackage());
        assertNotEquals(p.contentFingerprint(), p.withDeliveryIdentity(DeliveryIdentity.order(APP, "fixture-b"), PROXY).contentFingerprint());
    }
    @Test public void excludedSoftwareStoreCannotBecomeDeliveryThroughTargetMapping() {
        assertNull(notification("{\"targetPackage\":\"com.heytap.market\"}", "配送中", ""));
    }
    @Test public void historicalTimelineAndEtaAreNotCompletionEvidence() {
        assertEquals(0, DeliveryStage.of("预计5分钟后送达"));
        assertEquals(0, DeliveryStage.of("商家正在备餐 → 配送中 → 已送达"));
        assertEquals(4, DeliveryStage.of("骑手正在送货"));
    }
}

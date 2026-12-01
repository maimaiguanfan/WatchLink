package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

public class LiveSemanticThrottleTest {
    private static LiveWindowPayload card(String key, String kind, String title, String text) {
        return new LiveWindowPayload("UMS", key, "example.app", title, text, title, text,
                kind.equals("NAVIGATION") ? "QUEUE" : kind, -1, 0).withBusinessKind(kind);
    }
    private static LiveWindowPayload nav(String title) { return card("n", "NAVIGATION", title, "进入G104国道"); }

    @Test public void legacyPayloadsAndCopiesRetainBusinessWithoutChangingProtocolFields() {
        var legacy = new LiveWindowPayload("UMS", "k", "example.app", "title", "text", "title", "text", "QUEUE", -1, 0);
        assertEquals("QUEUE", legacy.businessKind());
        assertEquals("QUEUE", legacy.withBusinessKind("unknown").businessKind());
        var navigation = legacy.withBusinessKind("NAVIGATION");
        assertEquals(legacy.toSmartEdgeJson(), navigation.toSmartEdgeJson());
        assertEquals("NAVIGATION", navigation.withOperation(1).withStableKey("copy").withPickupIdentity("").businessKind());
        assertEquals("TIMER", new LiveWindowPayload("CLOCK_TIMER", "clock-timer:k", "example.app", "t", "", "t", "", "QUEUE", -1, 0).businessKind());
        assertEquals("GAME_FLASHBACK", legacy.withStableKey("game-fb:k").businessKind());
    }

    @Test public void coalescesNumericTitleButCrossingsAndTurnsAreImmediate() {
        LiveWindowTracker tracker = new LiveWindowTracker();
        assertNotNull(tracker.onUpsert(nav("350米后右转"), 0));
        assertNull(tracker.onUpsert(nav("340米后右转"), 100));
        assertNull(tracker.onUpsert(nav("330米后右转"), 200));
        assertEquals("330米后右转", tracker.drainPending(2500).get(0).title());
        assertNotNull(tracker.onUpsert(nav("300米后左转"), 2600));
        assertNotNull(tracker.onUpsert(nav("50米后左转"), 2700));
        assertTrue(tracker.drainPending(6000).isEmpty());
        assertTrue(LiveSemanticThrottle.immediate(nav("110米右转"), nav("100米右转")));
        assertTrue(LiveSemanticThrottle.immediate(nav("55米右转"), nav("50米右转")));
    }

    @Test public void unitsAndDecimalDistancesAreNormalizedWithoutNormalizingIdentifiers() {
        assertFalse(LiveSemanticThrottle.immediate(nav("1.2公里右转"), nav("1190米右转")));
        assertFalse(LiveSemanticThrottle.immediate(nav("1.2 km turn right"), nav("1.1 km turn right")));
        assertTrue(LiveSemanticThrottle.immediate(nav("350米右转"),
                card("n", "NAVIGATION", "340米右转", "进入G105国道")));
        assertTrue(LiveSemanticThrottle.immediate(card("t", "TAXI", "司机3分钟到达", "沪A12345"),
                card("t", "TAXI", "司机3分钟到达", "沪A12346")));
        assertTrue(LiveSemanticThrottle.immediate(card("p", "PICK_UP", "取餐码A123", "门店"),
                card("p", "PICK_UP", "取餐码A124", "门店")));
        assertTrue(LiveSemanticThrottle.immediate(card("f", "FLIGHT", "航班MU123", "登机口12"),
                card("f", "FLIGHT", "航班MU123", "登机口13")));
    }

    @Test public void taxiAndDeliveryThresholdsCompareWithLastEmittedFrame() {
        assertTrue(LiveSemanticThrottle.immediate(card("t", "TAXI", "司机距您210米", "3分钟"),
                card("t", "TAXI", "司机距您200米", "3分钟")));
        var ten = card("d", "DELIVERY", "配送中", "10分钟");
        assertFalse(LiveSemanticThrottle.immediate(ten, card("d", "DELIVERY", "配送中", "9分钟")));
        assertTrue(LiveSemanticThrottle.immediate(ten, card("d", "DELIVERY", "配送中", "8分钟")));
        assertTrue(LiveSemanticThrottle.immediate(ten, card("d", "DELIVERY", "已送达", "")));
    }

    @Test public void cardsCloseRevertAndBusinessChangesPreservePendingSemantics() {
        LiveWindowTracker tracker = new LiveWindowTracker();
        tracker.onUpsert(nav("350米右转"), 0);
        assertNull(tracker.onUpsert(nav("340米右转"), 100));
        assertNotNull(tracker.onUpsert(nav("200米右转").withStableKey("other"), 100));
        assertNull(tracker.onUpsert(nav("350米右转"), 200));
        assertTrue(tracker.drainPending(3000).isEmpty());
        assertNull(tracker.onUpsert(nav("340米右转"), 300));
        assertNotNull(tracker.onUpsert(nav("340米右转").withOperation(2), 400));
        assertTrue(tracker.drainPending(3000).isEmpty());
        var p = nav("350米右转");
        assertTrue(LiveSemanticThrottle.immediate(p, p.withBusinessKind("QUEUE")));
        assertNotEquals(p.contentFingerprint(), p.withBusinessKind("QUEUE").contentFingerprint());
        assertEquals("NAVIGATION", p.withOperation(1).withStableKey("x").businessKind());
    }
}

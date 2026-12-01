package io.github.watchlink.live;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static org.junit.Assert.*;

public class DeliveryUpdateTest {
    private static LiveWindowPayload notification() {
        return PantanalFluidParser.parsePromotedNotification("order-notification", "com.sankuai.meituan", "美团",
                2, true, "ProgressStyle", null, "外卖配送中", "预计17:31送达", "", "", "", 50, 100, false);
    }

    private static LiveWindowPayload fluid(String order, int minutes) {
        return PantanalFluidParser.parseDecisionRow(268451901L, order, "com.sankuai.meituan", "LIFE", "takeout",
                "{\"mainContent\":\"配送中\",\"subContent\":\"预计" + minutes
                        + "分钟后送达\",\"capsuleContent1\":\"美团\",\"capsuleContent2\":\""
                        + minutes + "分钟\",\"progress\":5,\"progressCount\":10}", "");
    }

    @Test public void oldAbsoluteTimeNotificationCannotBlockFreshFluidCloudOrAnotherOrder() {
        var tracker = new LiveWindowTracker();
        tracker.onUpsert(notification(), 0);
        var first = fluid("order-a", 17);
        assertFalse(tracker.suppressOtherSource(first));
        var retired = tracker.retireDeliveryFallback(first);
        assertEquals(1, retired.size());
        assertEquals(notification().stableKey(), retired.get(0).stableKey());
        assertEquals(LiveWindowPayload.OP_CLOSE, retired.get(0).operation());
        assertNotNull(tracker.onUpsert(first, 60_000));
        assertTrue(tracker.suppressOtherSource(notification()));
        assertFalse(tracker.suppressOtherSource(fluid("order-a", 16)));
        var update = tracker.onUpsert(fluid("order-a", 16), 120_000);
        assertEquals(LiveWindowPayload.OP_UPDATE, update.operation());
        assertEquals("预计16分钟后送达", update.text());
        assertEquals("16分钟", update.capsuleContent());
        assertFalse(tracker.suppressOtherSource(fluid("order-b", 25)));
        assertNotNull(tracker.onUpsert(fluid("order-b", 25), 121_000));
        assertNull(tracker.onRemove(notification().stableKey()));
        assertTrue(tracker.isActive(first.stableKey()));
        tracker.onRemove(first.stableKey());
        assertTrue(tracker.suppressOtherSource(notification())); // second UMS order still active
        tracker.onRemove(fluid("order-b", 25).stableKey());
        assertFalse(tracker.suppressOtherSource(notification())); // fresh fallback can resume
    }

    @Test public void oneMinuteChangeFlushesWithoutReachingTwoMinuteThresholdOrAnotherEvent() {
        var worker = new LiveWindowFlushTest.Worker();
        var tracker = new LiveWindowTracker();
        var delivery = new LiveWindowDelivery();
        List<LiveWindowPayload> sent = new ArrayList<>();
        try (var flush = new LiveWindowFlush(tracker, worker, () -> worker.now,
                p -> delivery.offer(p, worker.now))) {
            delivery.offer(tracker.onUpsert(fluid("order", 17), 0), 0);
            for (var a : delivery.due(0)) delivery.complete(a, true, 0);
            worker.advance(1000);
            assertNull(tracker.onUpsert(fluid("order", 16), worker.now));
            flush.schedule();
            worker.advance(2500);
            for (var a : delivery.due(worker.now)) { sent.add(a.payload()); delivery.complete(a, true, worker.now); }
            assertEquals(1, sent.size());
            assertEquals("预计16分钟后送达", sent.get(0).text());
            assertEquals(LiveWindowPayload.OP_UPDATE, sent.get(0).operation());
            assertTrue(delivery.due(300_000).isEmpty());
        } finally { worker.shutdownNow(); }
    }

    @Test public void continuousProviderChangesCannotPostponeSnapshotPastFirstDeadline() {
        var worker = new LiveWindowFlushTest.Worker();
        List<Long> reads = new ArrayList<>();
        try (var scheduler = new LiveRefreshScheduler(worker, () -> reads.add(worker.now))) {
            scheduler.request(280);
            for (int at = 20; at < 280; at += 20) { worker.advance(at); scheduler.request(280); }
            worker.advance(280);
            assertEquals(List.of(280L), reads);
            worker.advance(10_000);
            assertEquals(1, reads.size());
            scheduler.request(1000);
            worker.advance(10_100); scheduler.request(100);
            worker.advance(10_200);
            assertEquals(2, reads.size());
            scheduler.request(280); scheduler.close(); worker.advance(20_000);
            assertEquals(2, reads.size());
        } finally { worker.shutdownNow(); }
    }

    @Test public void sourceHandoverDoesNotCloseAnotherAppsDeliveryOrOtherBusiness() {
        var tracker = new LiveWindowTracker();
        var other = new LiveWindowPayload("DAEMON", "daemon:other", "me.ele",
                "配送中", "预计20分钟送达", "配送", "20分钟", "DELIVERY", 50, 0);
        var pickup = new LiveWindowPayload("DAEMON", "daemon:pickup", "com.sankuai.meituan",
                "取餐", "A123", "取餐", "A123", "PICK_UP", -1, 0);
        tracker.onUpsert(notification(), 0);
        tracker.onUpsert(other, 0);
        tracker.onUpsert(pickup, 0);
        assertEquals(1, tracker.retireDeliveryFallback(fluid("order", 17)).size());
        assertTrue(tracker.isActive(other.stableKey()));
        assertTrue(tracker.isActive(pickup.stableKey()));
        tracker.onUpsert(fluid("order", 17), 1);
        assertFalse(tracker.suppressOtherSource(other));
    }

    @Test public void unchangedPeriodicSnapshotDoesNotSendAnotherWatchFrame() {
        var worker = new LiveWindowFlushTest.Worker();
        var tracker = new LiveWindowTracker();
        List<LiveWindowPayload> repeated = new ArrayList<>();
        tracker.onUpsert(fluid("order", 17), 0);
        try (var refresh = new LiveDeliveryRefresh(worker, tracker::hasActiveDelivery, () -> {
            var change = tracker.onUpsert(fluid("order", 17), worker.now);
            if (change != null) repeated.add(change);
        })) {
            refresh.update();
            worker.advance(15_000); worker.advance(30_000); worker.advance(45_000);
            assertTrue(repeated.isEmpty());
            assertTrue(tracker.expireStale(45_001, 30_000).isEmpty());
        } finally { worker.shutdownNow(); }
    }

    @Test public void activeOnlyRefreshSurvivesRepeatedCapturesAndStopsOnDisconnectDisableOrClose() {
        var worker = new LiveWindowFlushTest.Worker();
        var tracker = new LiveWindowTracker();
        var enabled = new AtomicBoolean(true);
        var connected = new AtomicBoolean(true);
        List<Long> reads = new ArrayList<>();
        try (var refresh = new LiveDeliveryRefresh(worker,
                () -> enabled.get() && connected.get() && tracker.hasActiveDelivery(), () -> reads.add(worker.now))) {
            refresh.update(); worker.advance(10_000); assertTrue(reads.isEmpty());
            tracker.onUpsert(fluid("order", 17), worker.now); refresh.update();
            for (int at = 11_000; at < 25_000; at += 1000) {
                worker.advance(at); tracker.onUpsert(fluid("order", 17), worker.now); refresh.update();
            }
            worker.advance(25_000); assertEquals(List.of(25_000L), reads);
            connected.set(false); refresh.update(); worker.advance(50_000); assertEquals(1, reads.size());
            connected.set(true); refresh.update(); worker.advance(65_000); assertEquals(2, reads.size());
            enabled.set(false); refresh.update(); worker.advance(90_000); assertEquals(2, reads.size());
            enabled.set(true); refresh.update();
            tracker.onRemove(fluid("order", 17).stableKey()); refresh.update();
            worker.advance(120_000); assertEquals(2, reads.size());
            tracker.onUpsert(fluid("other", 15), worker.now); refresh.update(); refresh.close();
            worker.advance(150_000); assertEquals(2, reads.size());
        } finally { worker.shutdownNow(); }
    }
}

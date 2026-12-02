package io.github.watchlink.live;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class LivePipelineRegressionTest {
    private static final String PKG = "com.sdu.didi.psnger";
    private static LiveWindowPayload row(int id, String order, String text) {
        return PantanalFluidParser.parseDecisionRow(id, "instance" + id, PKG, "TRAVEL", "taxi",
                "{\"orderId\":\"" + order + "\",\"mainContent\":\"" + text + "\"}", "");
    }
    private static LiveWindowPayload push(int card, String order, String fallback) {
        return PantanalFluidParser.parsePushData(1, card, "taxi", "taxi", "",
                "{\"launchPackage\":\"" + PKG + "\",\"orderId\":\"" + order + "\",\"mainContent\":\"司机距您3分钟\"}", "", fallback);
    }
    private static LiveWindowPayload daemon(String key, String order, String text) {
        return PantanalFluidParser.parsePromotedNotification(key, PKG, "出行", 2, true, "",
                "{\"orderId\":\"" + order + "\",\"plateNumber\":\"TEST123\",\"statusText\":\"" + text + "\"}",
                "订单更新", "查看详情", "", "", "", -1, 0, false);
    }
    @Test public void excludedHistoryDoesNotConsumeActiveCardBudget() {
        var scan = new UmsDecisionScan(p -> true);
        for (int i = 0; i < 1000; i++) scan.accept(new PantanalFluidParser.Capture("ums:excluded" + i, null, true));
        for (int i = 1; i <= 40; i++) scan.accept(new PantanalFluidParser.Capture("", row(i, "a" + i, "司机已到达"), false));
        var result = scan.finish(true);
        assertTrue(result.complete()); assertEquals(40, result.payloads().size());
    }
    @Test public void overflowOrFailedCursorNeverAuthorizesRemoval() {
        var scan = new UmsDecisionScan(p -> true);
        for (int i = 0; i < 129; i++) scan.accept(new PantanalFluidParser.Capture("", row(i, "a" + i, "司机已到达"), false));
        assertFalse(scan.finish(true).complete()); assertEquals(128, scan.finish(true).payloads().size());
        assertFalse(new UmsDecisionScan(p -> true).finish(false).complete());
    }
    @Test public void snapshotCaptureDoesNotConsumeNextLiveUpdate() {
        var state = new UmsSourceState(); var sender = new LiveWindowTracker();
        var old = row(1, "a", "司机距您3分钟"); var next = row(1, "a", "司机已到达");
        sender.onUpsert(old, 0);
        var snapshot = state.scan(List.of(next), new HashSet<>(), true, 10000);
        // The receiver can reject this snapshot; source capture itself has no sender side effects.
        assertEquals(next, snapshot.payloads().get(0));
        assertNotNull(sender.onUpsert(next, 20000));
    }
    @Test public void explicitPushInstanceBeatsCachedKeyAndGamePrefix() {
        var next = PantanalFluidParser.parsePushData(1, 2, "taxi", "taxi", "",
                "{\"serviceId\":91,\"instanceId\":\"B\",\"mainContent\":\"司机已到达\"}", PKG, "game-fb:ums:91:A");
        assertEquals("ums:91:B", next.stableKey()); assertFalse(next.isGameFlashback());
        assertNotEquals(push(1, "a", "").stableKey(), push(2, "b", "ums:old").stableKey());
    }
    @Test public void unknownPushOnlyInvalidatesDecisionSnapshot() {
        var state = new UmsSourceState();
        assertNull(state.push(new UmsSourceState.Selector(1, "taxi"), push(77, "a", ""), 0));
        assertTrue(state.scan(List.of(), new HashSet<>(), true, 1).payloads().isEmpty());
        var decision = row(1, "a", "司机距您3分钟");
        assertEquals(List.of(decision), state.scan(List.of(decision), new HashSet<>(), true, 2).payloads());
        assertEquals(decision.stableKey(), state.push(new UmsSourceState.Selector(1, "taxi"), push(77, "a", ""), 3).stableKey());
        assertTrue(state.scan(List.of(), new HashSet<>(), true, 4).payloads().isEmpty());
    }
    @Test public void sharedCardTypeCannotOverwriteOrRemoveTwoOrders() {
        var state = new UmsSourceState();
        var a = row(1, "a", "司机已到达"); var b = row(2, "b", "司机已到达");
        state.scan(List.of(a,b), new HashSet<>(), true, 0);
        var selector = new UmsSourceState.Selector(1, "taxi");
        assertEquals(a.stableKey(), state.push(selector, push(77, "a", ""), 1).stableKey());
        assertEquals(b.stableKey(), state.push(selector, push(78, "b", ""), 1).stableKey());
        assertTrue(state.remove(selector).isEmpty());
        var remaining = state.scan(List.of(b), new HashSet<>(), true, 2).payloads();
        assertEquals(1, remaining.size()); assertEquals(b.stableKey(), remaining.get(0).stableKey());
        assertEquals(b.taskIdentity(), remaining.get(0).taskIdentity());
    }
    @Test public void widgetDisambiguatesRemovalAndZeroTypeIsSupported() {
        var state = new UmsSourceState(); var a = row(1, "a", "司机已到达"); var b = row(2, "b", "司机已到达");
        state.scan(List.of(a,b), new HashSet<>(), true, 0);
        state.push(new UmsSourceState.Selector(0, "a"), push(77, "a", ""), 1);
        state.push(new UmsSourceState.Selector(0, "b"), push(78, "b", ""), 1);
        assertEquals(Set.of(a.stableKey()), state.remove(new UmsSourceState.Selector(0,"a")));
    }
    @Test public void invalidServiceIdIsStillAValidSnapshotKey() {
        assertTrue(row(0, "a", "司机已到达").stableKey().startsWith("ums:"));
        assertNotEquals(row(0, "a", "司机已到达").stableKey(),
                PantanalFluidParser.parseDecisionRow(0,"another",PKG,"TRAVEL","taxi","{\"mainContent\":\"司机已到达\"}","").stableKey());
    }
    @Test public void taskCorrelationIsSymmetricAndDifferentOrdersRemainIndependent() {
        for (boolean daemonFirst : new boolean[]{false,true}) {
            var state = new LiveTaskSources(); var a = row(1,"a","司机距您3分钟"); var b = daemon("a","a","司机距您3分钟");
            var first = state.upsert(daemonFirst ? b : a, 0).get(0);
            var second = state.upsert(daemonFirst ? a : b, 1).get(0);
            assertEquals(first.stableKey(), second.stableKey());
            assertNotEquals(first.stableKey(), state.upsert(daemon("b","b","司机已到达"),2).get(0).stableKey());
            assertEquals("司机已到达", state.upsert(daemon("a","a","司机已到达"),3).get(0).title());
            assertTrue(state.remove(a.stableKey()).isEmpty());
            assertEquals(LiveWindowPayload.OP_CLOSE, state.remove(b.stableKey()).get(0).operation());
        }
    }
    @Test public void genericAppWideVetoIsGone() {
        var tracker = new LiveWindowTracker(); tracker.onUpsert(daemon("a","a","司机已到达"),0);
        assertFalse(tracker.suppressOtherSource(row(1,"a","司机已到达")));
        assertFalse(tracker.suppressOtherSource(row(2,"b","司机已到达")));
    }
    @Test public void nonDeliveryConfigRetainsStructureAndIdentity() {
        var taxi = daemon("a","a","司机距您3分钟");
        assertNotNull(taxi); assertTrue(taxi.text().contains("TEST123")); assertFalse(taxi.taskIdentity().isEmpty());
        assertEquals(row(1,"a","司机已到达").taskIdentity(),taxi.taskIdentity());
        var pickup = PantanalFluidParser.parsePromotedNotification("pickup","example.app","店铺",2,true,"",
                "{\"pickupCode\":\"A123\",\"shopName\":\"咖啡店\",\"appName\":\"咖啡店\"}","订单更新","查看详情","","","",-1,0,false);
        assertNotNull(pickup); assertEquals("A123",pickup.capsuleContent());
    }
    @Test public void taskMetadataSurvivesTransformationsButPackageChangeResetsIt() {
        var p = row(1,"a","司机已到达");
        assertEquals(p.taskIdentity(), p.withOperation(1).withStableKey("another").withBusinessKind("TAXI").withPickupIdentity("").taskIdentity());
        assertEquals("", p.withPackageName("other.app").taskIdentity());
    }
    @Test public void incompleteSnapshotAndDisconnectDoNotResurrectOldTask() {
        var state = new LiveTaskSources(); var a = row(1,"a","司机已到达");
        state.upsert(a,0); state.disconnected();
        assertTrue(state.reconcile("ums:",Set.of(),false).isEmpty());
        assertEquals(LiveWindowPayload.OP_CLOSE,state.reconcile("ums:",Set.of(),true).get(0).operation());
    }
    @Test public void zeroTypeWidgetAndMissingInstanceCannotBorrowAnotherCard() {
        var p = PantanalFluidParser.parsePushData(0, -1, "widget-a", "taxi", "",
                "{\"serviceId\":91,\"mainContent\":\"司机已到达\"}", PKG, "game-fb:old");
        assertNotNull(p); assertTrue(p.stableKey().startsWith("ums:push:widget:")); assertFalse(p.isGameFlashback());
    }
    @Test public void structuredTravelMovieQueueAndNavigationConfigurationsAreUsed() {
        String[] configs = {
            "{\"flightNo\":\"CA1234\",\"title\":\"正在登机\",\"boardingGate\":\"A12\"}",
            "{\"trainNo\":\"G1234\",\"title\":\"开始检票\",\"ticketGate\":\"B12\"}",
            "{\"movieName\":\"测试电影\",\"title\":\"电影即将开始\"}",
            "{\"queueNo\":\"A12\",\"shopName\":\"测试餐厅\",\"waitTime\":\"5分钟\"}",
            "{\"title\":\"前方150米左转\",\"text\":\"进入测试路\"}"
        };
        String[] kinds = {"FLIGHT", "TRAIN", "MOVIE", "QUEUE", "NAVIGATION"};
        for (int i=0; i<configs.length; i++) {
            var p = PantanalFluidParser.parsePromotedNotification("test", i==4 ? "com.autonavi.minimap" : "example.app",
                    "应用",2,true,"",configs[i],"更新","查看详情","","","",-1,0,false);
            assertNotNull(kinds[i],p); assertEquals(kinds[i],p.businessKind());
        }
    }
    @Test public void pageReconciliationClosesOnlyTheMissingTaskAlias() {
        var tasks = new LiveTaskSources(); var a = row(1,"a","司机已到达"); var b = daemon("b","a","司机已到达");
        tasks.upsert(a,0); tasks.upsert(b,0);
        var replacement = tasks.reconcile("ums:",Set.of(),true);
        assertEquals(1, replacement.size());
        assertNotEquals(LiveWindowPayload.OP_CLOSE, replacement.get(0).operation());
        assertEquals(b.source(), replacement.get(0).source());
        assertEquals(1,tasks.reconcile("daemon:",Set.of(),true).size());
    }
    @Test public void unchangedDecisionTemplateCannotRollBackFresherPush() {
        var state = new UmsSourceState(); var before = row(1,"a","司机距您3分钟");
        state.scan(List.of(before),new HashSet<>(),true,0);
        var newer = row(1,"a","司机已到达");
        assertNotNull(state.push(new UmsSourceState.Selector(1,"taxi"),newer,1));
        assertEquals(newer.title(),state.scan(List.of(before),new HashSet<>(),true,2).payloads().get(0).title());
        var changed = row(1,"a","行程已开始");
        assertEquals(changed.title(),state.scan(List.of(changed),new HashSet<>(),true,3).payloads().get(0).title());
    }
    @Test public void oldPushRemovalCannotCloseReusedDecisionInstance() {
        var state = new UmsSourceState(); var old = row(1,"old","司机已到达");
        state.scan(List.of(old),new HashSet<>(),true,0);
        var selector = new UmsSourceState.Selector(1,"taxi");
        state.push(selector,push(77,"old",""),1);
        var next = row(1,"new","司机距您3分钟");
        assertEquals(List.of(next),state.scan(List.of(next),new HashSet<>(),true,2).payloads());
        assertTrue(state.remove(selector).isEmpty());
    }
}

package io.github.watchlink.live;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Reproductions of the seven follow-up audit failures. */
public class LiveContinuityTest {
    private static final String PKG = "com.sdu.didi.psnger";
    private static LiveWindowPayload p(String key, String title, long observed) {
        return new LiveWindowPayload("UMS", key, PKG, title, "", "", "", "TAXI", -1, 0).withObservation(observed);
    }
    private static LiveWindowPayload row(String order, String status) {
        return PantanalFluidParser.parseDecisionRow(1,"a",PKG,"TRAVEL","taxi",
                "{\"orderId\":\"" + order + "\",\"mainContent\":\"" + status + "\"}","");
    }
    @Test public void delayedThrottleCannotOverwriteAcceptedSnapshot() {
        var sender = new LiveWindowTracker(); var order = new LiveObservationOrder();
        var initial = p("ums:a","司机还有5分钟到达",0);
        var pending = p("ums:a","司机还有4分钟到达",100);
        var snapshot = p("ums:a","司机还有1分钟到达",1000);
        order.accept(sender.onUpsert(initial,0));
        assertNull(sender.onUpsert(pending,100));
        assertTrue(order.accept(snapshot));
        var flushed = sender.drainPending(2500);
        assertEquals(1,flushed.size());
        assertEquals(100,flushed.get(0).observedElapsed());
        assertFalse(order.accept(flushed.get(0)));
    }
    @Test public void newerSnapshotWinsEvenAfterOlderLiveEventDirtiesSession() {
        var session = new LiveRefreshSession("token",0);
        session.changed(p("ums:a","older",100));
        assertTrue(session.mayApply(p("ums:a","newer",200)));
        assertFalse(session.mayApply(p("ums:a","older",50)));
        assertFalse(session.mayApply(p("ums:a","same",100)));
    }
    @Test public void closeRejectsLateOpenAndOtherSourceRemainsIndependent() {
        var order = new LiveObservationOrder();
        assertTrue(order.accept(p("ums:a","",300).withOperation(2)));
        assertFalse(order.accept(p("ums:a","old",299)));
        assertTrue(order.accept(p("ums:b","other",1)));
        assertTrue(order.accept(p("ums:a","new",301)));
    }
    @Test public void transformationsPreserveObservationWithoutChangingFingerprint() {
        var original = p("ums:a","driver",1);
        assertEquals(original.contentFingerprint(),original.withObservation(100).contentFingerprint());
        assertEquals(1,original.withStableKey("ums:b").withOperation(1).withBusinessKind("TAXI")
                .withPickupIdentity("").withDeliveryIdentity("",PKG).withTaskIdentity("").withPackageName(PKG).observedElapsed());
    }
    @Test public void hashedKeysKeepAllNamespacesAndRemainIdempotent() {
        for (String prefix : List.of("ums:","daemon:","clock-timer:","game-fb:ums:","game-fb:daemon:")) {
            String key = LiveWindowPayload.normalizeStableKey(prefix + "x".repeat(200));
            assertTrue(key.startsWith(prefix)); assertTrue(key.length()<=160);
            assertEquals(key,LiveWindowPayload.normalizeStableKey(key));
        }
    }
    @Test public void unknownLongGameRowAndPayloadHaveSameNormalizedIdentity() {
        for (int length : new int[]{154,200}) {
            String base = "ums:" + "x".repeat(length);
            String game = p("game-fb:"+base,"复活",0).stableKey();
            var scan = new UmsDecisionScan(v -> true, game::equals);
            scan.accept(new PantanalFluidParser.Capture(base,null,false));
            assertEquals(Set.of(game),scan.finish(true).retained());
        }
    }
    @Test public void nonDeliveryBusinessDataBeatsOldParamPresentation() {
        var p = PantanalFluidParser.parseDecisionRow(1,"a",PKG,"TRAVEL","taxi",
                "{\"orderId\":\"a\",\"mainContent\":\"司机已到达\"}",
                "{\"fluidTitle\":\"司机距离您5分钟\",\"fluidContent\":\"等待接驾\"}");
        assertEquals("司机已到达",p.title());
        assertFalse(p.toSmartEdgeJson().contains("5分钟"));
    }
    @Test public void latestTaxiNotificationRetainsPlateButDropsOldEta() {
        var p = PantanalFluidParser.parsePromotedNotification("a",PKG,"出行",2,true,"",
                "{\"orderId\":\"a\",\"plateNumber\":\"TEST123\",\"statusText\":\"司机距离您5分钟\"}",
                "司机已到达","请上车","","","",-1,0,false);
        assertNotNull(p); assertTrue(p.toSmartEdgeJson().contains("TEST123"));
        assertFalse(p.toSmartEdgeJson().contains("5分钟"));
        assertTrue(p.toSmartEdgeJson().contains("司机已到达"));
        assertFalse(p.taskIdentity().isEmpty());
    }
    @Test public void removingPresentationOwnerSelectsRemainingSourceWithoutNewUpdate() {
        var tasks = new LiveTaskSources();
        var a = row("order","司机距离您5分钟").withObservation(10);
        var b = row("order","司机已到达").withStableKey("daemon:b").withObservation(20);
        tasks.upsert(a,10); tasks.upsert(b,20);
        var replacement = tasks.remove(b.stableKey()).get(0);
        assertEquals(a.title(),replacement.title());
        assertNotEquals(2,replacement.operation());
        assertEquals(replacement,tasks.upsert(a.withObservation(30),30).get(0));
        assertEquals(2,tasks.remove(a.stableKey()).get(0).operation());
    }
    @Test public void deletedPushCannotBeReopenedByStaleProviderRow() {
        var state = new UmsSourceState(); var card = row("old","司机已到达");
        var selector = new UmsSourceState.Selector(1,"taxi");
        state.scan(List.of(card),Set.of(),true,0); state.push(selector,card,1);
        assertEquals(Set.of(card.stableKey()),state.remove(selector,2));
        assertTrue(state.scan(List.of(card),Set.of(),true,3).payloads().isEmpty());
        assertTrue(state.scan(List.of(),Set.of(card.stableKey()),true,4).retained().isEmpty());
        assertEquals(List.of(card),state.scan(List.of(card),Set.of(),true,30_002).payloads());
    }
    @Test public void newGenerationOrRealPushCanReopenDeletedKey() {
        for (boolean newOrder : new boolean[]{false,true}) {
            var state = new UmsSourceState(); var old = row("old","司机已到达");
            var selector = new UmsSourceState.Selector(1,"taxi");
            state.scan(List.of(old),Set.of(),true,0); state.push(selector,old,1); state.remove(selector,2);
            var next = newOrder ? row("new","司机已到达") : old;
            if (!newOrder) assertNotNull(state.push(selector,next,3));
            assertEquals(List.of(next),state.scan(List.of(next),Set.of(),true,4).payloads());
        }
    }
    @Test public void unknownUnrelatedRowsDoNotConsumeRetentionBudget() {
        var scan = new UmsDecisionScan(v -> true, "ums:known"::equals);
        for (int i=0;i<1000;i++) scan.accept(new PantanalFluidParser.Capture("ums:"+i,null,false));
        scan.accept(new PantanalFluidParser.Capture("ums:known",null,false));
        assertTrue(scan.finish(true).complete()); assertEquals(Set.of("ums:known"),scan.finish(true).retained());
    }
    @Test public void failedHandoffCannotBeRecapturedBySnapshot() {
        var routes = new LiveNotificationRoutes();
        routes.pending("key"); assertEquals(LiveNotificationRoutes.Route.PENDING,routes.route("key"));
        routes.nativeOnly("key"); assertEquals(LiveNotificationRoutes.Route.NATIVE,routes.route("key"));
        routes.cancel("key"); routes.pending("key"); routes.admitted("key");
        assertEquals(LiveNotificationRoutes.Route.LIVE,routes.route("key"));
    }
    @Test public void routeOverflowNeverMakesAnUntrackedFallbackEligible() {
        var routes = new LiveNotificationRoutes();
        for (int i=0;i<513;i++) routes.nativeOnly("key"+i);
        assertFalse(routes.snapshotAllowed());
    }
    @Test public void completedAbsenceSnapshotRejectsQueuedOldOpen() {
        var order = new LiveObservationOrder();
        order.snapshot("UMS",Set.of("ums:present"),100);
        assertFalse(order.accept(p("ums:gone","old",50)));
        assertTrue(order.accept(p("ums:present","still present",50)));
        assertTrue(order.accept(p("ums:gone","new",101)));
    }
    @Test public void disconnectAfterAdmissionRequiresFreshConfirmation() {
        var delivery = new LiveWindowDelivery(); var card = p("ums:a","driver",0);
        delivery.connection(false,0); delivery.offer(card,1); delivery.requireConfirmation(card.stableKey());
        delivery.connection(true,2); assertTrue(delivery.due(2).isEmpty());
        delivery.confirm(card.withObservation(3),3); assertEquals(1,delivery.due(3).size());
    }
    @Test public void admissionReservesDeliveryQueueSpace() {
        var delivery = new LiveWindowDelivery();
        for (int i=0;i<62;i++) assertTrue(delivery.offer(p("ums:"+i,"driver",0),0));
        assertFalse(delivery.canAdmit("ums:new",3,0));
        assertTrue(delivery.canAdmit("ums:0",3,0));
    }

    @Test public void sameDeliveryStageUsesCurrentEtaAndProgress() {
        var current = PantanalFluidParser.parsePromotedNotification("eta", "com.sankuai.meituan", "美团", 2, true, "",
                "{\"mainContent\":\"骑手正在配送\",\"subContent\":\"预计18分钟送达\"}",
                "骑手正在配送", "预计3分钟送达", "", "", "3分钟", 90, 100, false);
        assertNotNull(current);
        assertFalse(current.toSmartEdgeJson().contains("18分钟"));
        assertTrue(current.toSmartEdgeJson().contains("3分钟"));
        assertEquals(90, current.progress());
    }
    @Test public void emptyServiceInstancesUseExplicitOrdersIndependently() {
        var a = PantanalFluidParser.parseDecisionRow(507,"",PKG,"TRAVEL","taxi",
                "{\"orderId\":\"a\",\"mainContent\":\"司机已到达\"}", "");
        var b = PantanalFluidParser.parseDecisionRow(507,"",PKG,"TRAVEL","taxi",
                "{\"orderId\":\"b\",\"mainContent\":\"司机已到达\"}", "");
        assertNotEquals(a.stableKey(), b.stableKey());
        assertEquals(2, new UmsSourceState().scan(List.of(a,b),Set.of(),true,0).payloads().size());
    }
    @Test public void crossSourceDelayedChangeDoesNotReplaceNewerTask() {
        var tasks = new LiveTaskSources();
        var a = row("shared","司机还有5分钟到达").withStableKey("daemon:a").withObservation(100);
        var b = row("shared","司机已到达").withObservation(300);
        tasks.upsert(a,100);
        tasks.upsert(b,300);
        assertEquals(b.title(),tasks.upsert(a.withObservation(200).withOperation(1),400).get(0).title());
        var delayed = new LiveWindowPayload("DAEMON","daemon:a",PKG,"司机还有3分钟到达","","","","TAXI",-1,0)
                .withTaskIdentity(a.taskIdentity()).withObservation(200);
        assertEquals(b.title(),tasks.upsert(delayed,400).get(0).title());
    }
    @Test public void newPushSurvivesProviderLagButEventuallyReconciles() {
        var state = new UmsSourceState();
        var card = row("order","司机已到达");
        var selector = new UmsSourceState.Selector(1,"taxi");
        assertNotNull(state.push(selector,card,100));
        assertEquals(1,state.scan(List.of(),Set.of(),true,380).payloads().size());
        assertTrue(state.scan(List.of(),Set.of(),true,5100).payloads().isEmpty());
        assertFalse(state.known(card.stableKey()));
    }
    @Test public void repeatedUnparseableRowsKeepSnapshotOnlyIdentity() {
        var state = new UmsSourceState();
        var card = row("order","司机已到达");
        state.scan(List.of(card),Set.of(),true,0);
        for (int i=1; i<=3; i++) {
            var scan = new UmsDecisionScan(v -> true,state::known);
            scan.accept(new PantanalFluidParser.Capture(card.stableKey(),null,false));
            var captured = scan.finish(true);
            var result = state.scan(captured.payloads(),captured.retained(),true,i);
            assertTrue(result.retained().contains(card.stableKey()));
            assertTrue(result.payloads().isEmpty());
        }
        state.scan(List.of(),Set.of(),true,4);
        assertFalse(state.known(card.stableKey()));
    }
    @Test public void exhaustedCloseTransfersToJournalAndRetriesWithoutRestart() {
        var delivery = new LiveWindowDelivery();
        var card = row("order","司机已到达");
        String device = "a".repeat(64);
        var journal = new LiveCardJournal(Set.of(), values -> true);
        var identity = LiveCardJournal.Card.of(device,card);
        assertTrue(journal.beforeOpen(identity));
        delivery.offer(card.withOperation(2),0);
        for (long now : new long[]{0,1000,3000,7000}) delivery.complete(delivery.due(now).get(0),false,now);
        var close = delivery.exhaustedClosures().get(0);
        assertTrue(journal.requireClose(identity));
        delivery.complete(close,true,7000);
        assertEquals(0,delivery.size());
        assertFalse(journal.recover(device,7000,c -> false));
        assertEquals(1000,journal.nextDelay(device,7000));
        assertTrue(journal.recover(device,8000,c -> true));
        assertEquals(0,journal.size());
    }

    @Test public void exhaustedCloseSurvivesJournalWriteFailureAndPruning() {
        var delivery = new LiveWindowDelivery();
        var card = row("order","司机已到达");
        delivery.offer(card.withOperation(2),0);
        for (long now : new long[]{0,1000,3000,7000}) delivery.complete(delivery.due(now).get(0),false,now);
        var journal = new LiveCardJournal(Set.of(),values -> false);
        assertFalse(journal.requireClose(LiveCardJournal.Card.of("a".repeat(64),card)));
        delivery.prune(3_600_000);
        assertEquals(1,delivery.exhaustedClosures().size());
        assertEquals(300_000,delivery.nextDelay(3_600_000));
    }
    @Test public void completionAlertIdentityClosesOnDisableAndAfterRestart() {
        String device = "a".repeat(64);
        var done = p("game-fb:ums:fixture:done","复活完成",100);
        var identity = LiveCardJournal.Card.of(device,done);
        var saved = new HashSet<String>();
        var journal = new LiveCardJournal(Set.of(),values -> { saved.clear(); saved.addAll(values); return true; });
        assertTrue(journal.beforeOpen(identity));
        var restarted = new LiveCardJournal(saved,values -> true);
        assertTrue(restarted.blocked(device));
        assertTrue(restarted.recover(device,200,c -> c.id() == done.notificationId()));
        assertTrue(journal.requireClose(identity));
        assertTrue(journal.recover(device,200,c -> c.equals(identity)));
        assertTrue(saved.isEmpty());
    }
}

package io.github.watchlink.live;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class LivePickupSourcesTest {
    private static LiveWindowPayload ums(String key, String shop, String code) {
        return new LiveWindowPayload("UMS", key, "com.tencent.mm", shop, code + " 等待取餐",
                shop, code, "PICK_UP", -1, 0)
                .withPickupIdentity(PickupIdentity.structured("com.tencent.mm", code, shop));
    }
    private static LiveWindowPayload daemon(String key, String shop, String code) {
        return PantanalFluidParser.parsePromotedNotification(key, "com.tencent.mm", "微信", 2, true,
                "", null, shop, "取餐码 " + code + "，请到柜台取餐", "", "", "", -1, 0, false);
    }
    private static class Pipeline {
        final LivePickupSources sources = new LivePickupSources();
        final LiveWindowTracker tracker = new LiveWindowTracker();
        final LiveWindowDelivery delivery = new LiveWindowDelivery();
        final List<LiveWindowPayload> submitted = new ArrayList<>();
        long now;
        void input(LiveWindowPayload p) { apply(sources.upsert(p, ++now)); }
        void remove(String key) { apply(sources.remove(key)); }
        void apply(List<LiveWindowPayload> changes) {
            for (var p : changes) {
                if (p.operation() != LiveWindowPayload.OP_CLOSE) delivery.confirm(p, now);
                var outgoing = tracker.onUpsert(p, now);
                if (outgoing != null) delivery.offer(outgoing, now);
                for (var a : delivery.due(now)) { submitted.add(a.payload()); delivery.complete(a, true, now); }
            }
        }
    }

    @Test public void bothArrivalOrdersProduceOneNativeCardIncludingWechatMiniProgram() {
        var a = ums("ums:268451931:order-1", "库迪咖啡", "A739");
        var b = daemon("notice-1", "库迪咖啡", "A739");
        assertNotEquals(a.notificationId(), b.notificationId()); // two native IDs before correlation
        assertEquals(a.pickupIdentity(), b.pickupIdentity());
        for (boolean umsFirst : new boolean[]{true, false}) {
            var flow = new Pipeline();
            flow.input(umsFirst ? a : b); flow.input(umsFirst ? b : a);
            for (int i = 0; i < 4; i++) { flow.input(a); flow.input(b); }
            assertEquals(1, flow.submitted.size());
            assertEquals(LiveWindowPayload.OP_CREATE, flow.submitted.get(0).operation());
            assertEquals(1, flow.tracker.activeCount());
        }
    }

    @Test public void actualParserShapesForPushAndDecisionShareOneCard() {
        String data = "{\"appName\":\"库迪咖啡\",\"pickupCode\":\"A739\",\"waitTime\":\"约3分钟\",\"launchPackage\":\"com.tencent.mm\"}";
        var push = PantanalFluidParser.parsePushData(41, 82, "pickup", "pickup", "", data, "", "");
        var row = PantanalFluidParser.parseDecisionRow(268451931, "order-1", "com.oplus.exsystemservice", "LIFE", "pickup", data, "");
        assertNotNull(push); assertNotNull(row); assertNotEquals(push.stableKey(), row.stableKey());
        var flow = new Pipeline(); flow.input(push); flow.input(row);
        assertEquals(1, flow.submitted.size());
        flow.remove(push.stableKey());
        assertEquals(1, flow.tracker.activeCount());
        assertEquals(1, flow.submitted.size());
        flow.remove(row.stableKey());
        assertEquals(2, flow.submitted.size()); assertEquals(2, flow.submitted.get(1).operation());
        assertEquals(flow.submitted.get(0).notificationKey(), flow.submitted.get(1).notificationKey());
    }

    @Test public void differentCodesMerchantsAndPackagesAreNotMerged() {
        var s = new LivePickupSources();
        var first = s.upsert(ums("ums:1", "商户甲", "A1"), 0).get(0);
        var code = s.upsert(ums("ums:2", "商户甲", "A2"), 0).get(0);
        var shop = s.upsert(ums("ums:3", "商户乙", "A1"), 0).get(0);
        assertNotEquals(first.notificationId(), code.notificationId());
        assertNotEquals(first.notificationId(), shop.notificationId());
        assertNotEquals(PickupIdentity.structured("example.other", "A1", "商户甲"), first.pickupIdentity());
        assertEquals(3, s.groupCount());
    }

    @Test public void removingOneSourceNeverClosesTheOtherAndLastRemovalClosesOnce() {
        var flow = new Pipeline();
        var a = ums("ums:1", "库迪咖啡", "A739"); var b = daemon("n", "库迪咖啡", "A739");
        flow.input(a); flow.input(b); flow.remove(a.stableKey());
        assertTrue(flow.submitted.stream().noneMatch(p -> p.operation() == 2));
        assertEquals(1, flow.tracker.activeCount());
        flow.remove(b.stableKey()); flow.remove(b.stableKey());
        assertEquals(1, flow.submitted.stream().filter(p -> p.operation() == 0).count());
        assertEquals(1, flow.submitted.stream().filter(p -> p.operation() == 2).count());
        assertEquals(1, flow.submitted.stream().map(LiveWindowPayload::notificationKey).distinct().count());
    }

    @Test public void completeSnapshotOnlyRemovesItsOwnSourceAndIncompleteDoesNotRemove() {
        var s = new LivePickupSources(); var a = ums("ums:1", "库迪咖啡", "A739");
        s.upsert(a, 0); s.upsert(daemon("n", "库迪咖啡", "A739"), 1);
        assertTrue(s.reconcile("ums:", Set.of(), false).isEmpty());
        var change = s.reconcile("ums:", Set.of(), true);
        assertEquals(1, change.size()); assertNotEquals(2, change.get(0).operation());
        assertEquals(2, s.reconcile("daemon:", Set.of(), true).get(0).operation());
    }

    @Test public void snapshotKeyReplacementPreservesNativeIdentity() {
        var s = new LivePickupSources();
        var first = s.upsert(ums("ums:old", "库迪咖啡", "A739"), 0).get(0);
        var replacement = s.upsert(ums("ums:new", "库迪咖啡", "A739"), 1).get(0);
        var after = s.reconcile("ums:", Set.of("ums:new"), true).get(0);
        assertEquals(first.notificationKey(), replacement.notificationKey());
        assertEquals(first.notificationKey(), after.notificationKey()); assertNotEquals(2, after.operation());
    }

    @Test public void expireEachSourceIndependentlyAndPresenceRenewsOnlyItsAlias() {
        var s = new LivePickupSources();
        var p = s.upsert(ums("ums:1", "库迪咖啡", "A739"), 0).get(0);
        s.upsert(daemon("n", "库迪咖啡", "A739"), 1);
        assertEquals(p.stableKey(), s.touch("daemon:n", 900));
        assertNotEquals(2, s.expire(1000, 1000).get(0).operation());
        assertEquals(1, s.groupCount()); assertEquals(2, s.expire(1900, 1000).get(0).operation());
    }

    @Test public void disconnectNeverReplaysCachedOtherSourceUntilFreshInput() {
        var s = new LivePickupSources();
        s.upsert(ums("ums:1", "库迪咖啡", "A739"), 0);
        var b = daemon("n", "库迪咖啡", "A739"); s.upsert(b, 1);
        s.disconnected(); assertTrue(s.remove("ums:1").isEmpty());
        var fresh = s.upsert(b, 10).get(0);
        assertEquals(b.text(), fresh.text()); assertEquals("DAEMON", fresh.source());
    }

    @Test public void formattingAndOperationCopiesPreservePreTruncationEvidence() {
        var a = ums("ums:1", "很长很长的商户名称甲分店", "A739");
        var b = ums("ums:2", "很长很长的商户名称乙分店", "A739");
        assertNotEquals(a.pickupIdentity(), b.pickupIdentity());
        assertEquals(a.pickupIdentity(), a.withOperation(1).withStableKey("copy").pickupIdentity());
        assertFalse(a.toString().contains(a.pickupIdentity()));
        assertFalse(a.toSmartEdgeJson().contains(a.pickupIdentity()));
    }

    @Test public void ambiguousOrGenericPickupEvidenceDoesNotMerge() {
        assertEquals("", PickupIdentity.fromText("com.tencent.mm", "库迪咖啡", "取餐码 A1 取餐码 A2", "", ""));
        assertEquals("", PickupIdentity.fromText("com.tencent.mm", "微信", "取餐码 A1", "微信", ""));
        assertEquals("", PickupIdentity.structured(LiveWindowPayload.DEFAULT_PACKAGE, "A1", "库迪咖啡"));
        assertEquals("", PickupIdentity.structured("com.tencent.mm", "3分钟", "库迪咖啡"));
    }

    @Test public void changedCodeOnReusedSourceKeyDetachesOldTask() {
        var s = new LivePickupSources();
        var old = s.upsert(ums("ums:1", "库迪咖啡", "A1"), 0).get(0);
        var changes = s.upsert(ums("ums:1", "库迪咖啡", "A2"), 1);
        assertEquals(2, changes.size()); assertEquals(2, changes.get(0).operation());
        assertNotEquals(old.notificationId(), changes.get(1).notificationId());
    }

    @Test public void legacyCleanupTargetsOnlyOldIdsAndRetryCannotCloseCanonicalCard() {
        var old = ums("ums:legacy", "库迪咖啡", "A739");
        var canonical = new LivePickupSources().upsert(old, 0).get(0);
        var delivery = new LiveWindowDelivery();
        delivery.offer(old.withOperation(2), 0);
        var close = delivery.due(0).get(0); delivery.complete(close, false, 0);
        delivery.offer(canonical, 1);
        var create = delivery.due(1).get(0); delivery.complete(create, true, 1);
        assertEquals(0, create.payload().operation());
        assertNotEquals(create.payload().notificationKey(), close.payload().notificationKey());
        var retry = delivery.due(1000).get(0);
        assertEquals(close.payload().notificationKey(), retry.payload().notificationKey());
        assertEquals(2, retry.payload().operation());
        assertFalse(delivery.pending(canonical.stableKey()));
    }
}

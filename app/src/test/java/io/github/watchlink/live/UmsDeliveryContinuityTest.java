package io.github.watchlink.live;

import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class UmsDeliveryContinuityTest {
    private static final String SHOP = "com.sankuai.meituan";
    private static final UmsSourceState.Selector WIDGET = new UmsSourceState.Selector(3, "takeout");

    private static LiveWindowPayload push(String instance, String order, long now) {
        String json = """
                {"serviceId":91, "serviceInstanceId":"%s", "launchPackage":"%s",
                 "orderId":"%s", "mainContent":"骑手配送中"}
                """.formatted(instance, SHOP, order);
        return PantanalFluidParser.parsePushData(3, 32, "takeout", "", "", json, "", "")
                .withObservation(now);
    }

    @Test public void serviceAndInstanceDoNotShortenDeliveryLeaseToFiveSeconds() {
        var state = new UmsSourceState();
        var delivery = push("instance", "order", 10);
        assertEquals("ums:91:instance", delivery.stableKey());
        assertEquals(delivery, state.push(WIDGET, delivery, 10));
        long end = 10 + UmsSourceState.ORDER_PUSH_TIMEOUT_MS;
        for (long time : new long[]{290, 5_010, 90_000, end - 1}) {
            assertEquals(List.of(delivery), state.scan(List.of(), Set.of(), true, time).payloads());
            assertEquals(end - time, state.nextOrderExpiryDelay(time));
        }
        assertTrue(state.scan(List.of(), Set.of(), true, end).payloads().isEmpty());
        assertEquals(Set.of(delivery.stableKey()), state.takeRetired());
        assertEquals(-1, state.nextOrderExpiryDelay(end));
    }

    @Test public void incompleteAndUnreadableSnapshotsDoNotRenewPushOrEraseItEarly() {
        var state = new UmsSourceState();
        var delivery = state.push(WIDGET, push("instance", "order", 0), 0);
        assertEquals(List.of(delivery), state.scan(List.of(), Set.of(), false, 10_000).payloads());
        assertEquals(List.of(delivery), state.scan(List.of(), Set.of(delivery.stableKey()), true, 11_000).payloads());
        assertTrue(state.scan(List.of(), Set.of(delivery.stableKey()), true,
                UmsSourceState.ORDER_PUSH_TIMEOUT_MS).retained().isEmpty());
    }

    @Test public void afterFirstRowOrExplicitRemovalProviderAbsenceClosesImmediately() {
        var state = new UmsSourceState();
        var delivery = state.push(WIDGET, push("instance", "order", 0), 0);
        state.scan(List.of(delivery), Set.of(), true, 500);
        assertEquals(-1, state.nextOrderExpiryDelay(501));
        assertTrue(state.scan(List.of(), Set.of(), true, 600).retained().isEmpty());
        state.push(WIDGET, delivery, 700);
        assertEquals(Set.of(delivery.stableKey()), state.remove(WIDGET, 800));
        state.scan(List.of(), Set.of(), true, 900);
        assertTrue(state.scan(List.of(delivery), Set.of(), true, 1000).retained().isEmpty());
        var next = push("instance", "different", 1010);
        assertEquals(List.of(next), state.scan(List.of(next), Set.of(), true, 1010).payloads());
    }

    @Test public void onlyAnotherPushExtendsAnUnobservedDelivery() {
        var state = new UmsSourceState();
        state.push(WIDGET, push("instance", "order", 0), 0);
        var fresh = state.push(WIDGET, push("instance", "order", 60_000), 60_000);
        assertEquals(List.of(fresh), state.scan(List.of(), Set.of(), true, UmsSourceState.ORDER_PUSH_TIMEOUT_MS).payloads());
        assertEquals(60_000, state.nextOrderExpiryDelay(UmsSourceState.ORDER_PUSH_TIMEOUT_MS));
    }

    @Test public void concreteDeliveryInstanceCanSurviveWithoutAnOrderNumber() {
        var state = new UmsSourceState();
        var card = push("instance", "", 100);
        assertTrue(card.deliveryIdentity().isEmpty());
        assertFalse(card.taskIdentity().isEmpty());
        assertEquals(card, state.push(WIDGET, card, 100));
        assertEquals(List.of(card), state.scan(List.of(), Set.of(), true, 15_100).payloads());
        assertEquals(Set.of(card.stableKey()), state.remove(WIDGET, 15_101));
    }

    @Test public void unchangedPreviousOrderCannotUndoFreshPushOnAReusedServiceInstance() {
        var state = new UmsSourceState();
        var old = push("slot", "old", 1);
        state.scan(List.of(old), Set.of(), true, 1);
        var next = state.push(WIDGET, push("slot", "next", 2), 2);
        assertEquals(List.of(next), state.scan(List.of(old.withObservation(3)), Set.of(), true, 3).payloads());
        var third = push("slot", "third", 4);
        assertEquals(List.of(third), state.scan(List.of(third), Set.of(), true, 4).payloads());
        assertTrue(state.remove(WIDGET, 5).isEmpty());
    }

    @Test public void unboundTemplatesCannotStarveFreshIdentifiedOrders() {
        var state = new UmsSourceState();
        for (int id = 1; id <= 128; id++) {
            var weak = PantanalFluidParser.parsePushData(3, id, "takeout", "", "",
                    "{\"mainContent\":\"商家备餐中\"}", SHOP, "");
            assertNull(state.push(WIDGET, weak, id));
        }
        var fresh = push("fresh", "order", 150);
        assertEquals(fresh, state.push(new UmsSourceState.Selector(8, "delivery"), fresh, 150));
        assertEquals(List.of(fresh), state.scan(List.of(), Set.of(), true, 151).payloads());
    }

    @Test public void explicitWithdrawalWinsOverLeaseUnlessThereIsAlsoACurrentRow() {
        for (boolean active : List.of(true, false)) {
            var state = new UmsSourceState();
            var card = state.push(WIDGET, push("instance", "order", 0), 0);
            var scan = new UmsDecisionScan(p -> true, state::known);
            scan.inactive(91, "instance");
            scan.inactive(91, "other");
            assertEquals(Set.of(card.stableKey()), scan.withdrawn());
            if (active) scan.accept(new PantanalFluidParser.Capture(card.stableKey(), card, false));
            var captured = scan.finish(true);
            var result = state.scan(captured.payloads(), captured.retained(), scan.withdrawn(), true, 200);
            assertEquals(active, result.retained().contains(card.stableKey()));
            assertEquals(!active, state.takeRetired().contains(card.stableKey()));
            if (!active) assertTrue(state.scan(List.of(card), Set.of(), true, 600).payloads().isEmpty());
        }
    }

    @Test public void migratedOrderFollowsTheOnlyActualRowAndClosesWithIt() {
        var state = new UmsSourceState();
        var predicted = state.push(WIDGET, push("predicted", "a", 0), 0);
        var actual = push("actual", "a", 500);
        assertEquals(List.of(actual), state.scan(List.of(actual), Set.of(), true, 500).payloads());
        assertEquals(Set.of(predicted.stableKey()), state.takeRetired());
        assertEquals(-1, state.nextOrderExpiryDelay(501));
        assertEquals(actual.stableKey(), state.push(WIDGET, predicted.withObservation(502), 502).stableKey());
        assertTrue(state.scan(List.of(), Set.of(), true, 600).retained().isEmpty());
    }

    @Test public void delayedRowCannotReopenWithdrawnNewOrderUnderAnotherInstance() {
        var state = new UmsSourceState();
        state.scan(List.of(push("shared", "old", 0)), Set.of(), true, 0);
        var next = state.push(WIDGET, push("shared", "new", 100), 100);
        assertEquals(Set.of(next.stableKey()), state.remove(WIDGET, 110));
        assertTrue(state.scan(List.of(push("actual", "new", 140)), Set.of(), true, 140).payloads().isEmpty());
        assertNotNull(state.push(WIDGET, push("actual", "new", 160), 160));
    }

    @Test public void oneRemovalRetiresBothAliasesOfTheSameConfirmedTask() {
        var state = new UmsSourceState();
        state.push(WIDGET, push("", "a", 0), 0);
        var actual = push("confirmed", "a", 100);
        state.scan(List.of(actual), Set.of(), true, 100);
        state.push(WIDGET, actual, 110);
        assertEquals(Set.of(actual.stableKey()), state.remove(WIDGET, actual.stableKey(), 120));
        assertTrue(state.scan(List.of(actual), Set.of(), true, 130).retained().isEmpty());
    }

    @Test public void delayedSenderRetirementNeverClosesNewOrderOnSameKey() {
        var state = new UmsSourceState();
        var original = state.push(WIDGET, push("slot", "a", 0), 0);
        state.scan(List.of(), Set.of(), Set.of(original.stableKey()), true, 500);
        var next = push("slot", "b", 600);
        assertEquals(List.of(next), state.scan(List.of(next), Set.of(), true, 600).payloads());
        assertTrue(state.takeRetired().isEmpty());
    }

    @Test public void fullTrackerRequestsOneFreshReadWhenOldAliasesLeave() {
        var tracker = new LiveWindowTracker();
        for (int i = 0; i < LiveWindowTracker.MAX_ACTIVE; i++)
            assertNotNull(tracker.onUpsert(push("old" + i, "id" + i, 0), 0));
        var incoming = push("new", "current", 1000);
        assertNull(tracker.onUpsert(incoming, 1000));
        assertFalse(tracker.takeRefreshWhenAvailable());
        tracker.reconcilePrefix("ums:", Set.of(incoming.stableKey()), false);
        assertFalse(tracker.takeRefreshWhenAvailable());
        tracker.reconcilePrefix("ums:", Set.of(incoming.stableKey()), true);
        assertTrue(tracker.takeRefreshWhenAvailable());
        assertFalse(tracker.takeRefreshWhenAvailable());
        assertNotNull(tracker.onUpsert(incoming.withObservation(1200), 1200));
    }
}

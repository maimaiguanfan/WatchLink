package io.github.watchlink.notify;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

public class NotificationHandoffTest {
    private NotificationHandoff<String> ready() {
        var handoff = new NotificationHandoff<String>(2, 3_000, 10_000);
        handoff.updatePeer("phone1", true, 1_000);
        return handoff;
    }

    @Test public void deadPeerTimesOutAndCannotAcceptAfterNativeRecovery() {
        var h = ready();
        long token = h.offer("notification", "native", 1_000);
        assertNull(h.claim(token, "phone1", 4_000));
        assertEquals("native", h.release(token));
        assertNull(h.claim(token, "phone1", 4_001));
        assertNull(h.release(token));
        assertFalse(h.isReady(11_000));
        long next = h.offer("next", "native2", 11_000);
        assertNull(h.session(next));
        assertEquals("native2", h.claim(next, "phone2", 11_001));
    }

    @Test public void successfulAcceptanceCancelsTimeoutFallback() {
        var h = ready();
        long token = h.offer("notification", "native", 1_000);
        assertEquals("native", h.claim(token, "phone1", 1_100));
        assertNull(h.release(token));
        assertTrue(h.close().isEmpty());
    }

    @Test public void firstQuietMessageWaitsForLivePeerWithoutDependingOnCachedReady() {
        var h = new NotificationHandoff<String>(2, 3_000, 10_000);
        long token = h.offer("key", "first", 1_000);
        assertTrue(token > 0);
        assertTrue(h.updatePeer("phone1", true, 1_100).isEmpty());
        assertEquals("first", h.claim(token, "phone1", 1_101));
        assertNull(h.release(token));
    }

    @Test public void disableAndPeerRestartReturnPendingNotificationsExactlyOnce() {
        var h = ready();
        long old = h.offer("notification", "first", 1_000);
        assertEquals(List.of("first"), h.updatePeer(null, false, 1_100));
        h.updatePeer("phone2", true, 1_200);
        assertNull(h.claim(old, "phone1", 1_300));
        long next = h.offer("notification", "second", 1_300);
        assertEquals(List.of("second"), h.updatePeer("phone3", true, 1_400));
        assertNull(h.claim(next, "phone2", 1_500));
        assertTrue(h.updatePeer("phone3", true, 1_600).isEmpty());
    }

    @Test public void removalAndNewUpdatesCancelPendingNativeRecovery() {
        var h = ready();
        long first = h.offer("key", "old", 1_000);
        long newer = h.offer("key", "new", 1_010);
        assertNull(h.release(first));
        h.remove("key");
        assertNull(h.claim(newer, "phone1", 1_020));
        assertNull(h.release(newer));
    }

    @Test public void capacityAndTeardownNeverLeaveAnUnownedNotification() {
        var h = ready();
        h.offer("a", "a", 1_000);
        h.offer("b", "b", 1_000);
        assertEquals(0, h.offer("c", "c", 1_000)); // caller proceeds natively
        assertEquals(List.of("a", "b"), h.close());
        h.updatePeer("phone2", true, 1_100);
        assertEquals(0, h.offer("c", "c", 1_200));
        assertTrue(h.close().isEmpty());
    }

    @Test public void simultaneousAcceptanceAndTimeoutHaveOnlyOneOwner() throws Exception {
        var h = ready();
        long token = h.offer("key", "message", 1_000);
        var start = new CountDownLatch(1);
        var claimed = new AtomicReference<String>();
        var returned = new AtomicReference<String>();
        Thread peer = new Thread(() -> { await(start); claimed.set(h.claim(token, "phone1", 1_001)); });
        Thread timeout = new Thread(() -> { await(start); returned.set(h.release(token)); });
        peer.start(); timeout.start(); start.countDown();
        peer.join(5_000); timeout.join(5_000);
        assertFalse(peer.isAlive()); assertFalse(timeout.isAlive());
        assertTrue((claimed.get() == null) != (returned.get() == null));
    }

    private static void await(CountDownLatch latch) {
        try { latch.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
    }
}

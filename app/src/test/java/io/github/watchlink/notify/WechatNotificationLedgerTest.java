package io.github.watchlink.notify;

import org.junit.Test;
import static org.junit.Assert.*;

public class WechatNotificationLedgerTest {
    @Test public void disablingInvalidatesStagedMessagesEvenAfterReenablingWithSameContent() {
        var ledger = new WechatNotificationLedger();
        var old = ledger.offer("key", "sender", "message", 10);
        assertEquals(java.util.List.of(old), ledger.drain());
        var next = ledger.offer("key", "sender", "message", 10);
        assertNull(ledger.current(old.proxyKey(), old.fingerprint()));
        assertNotNull(ledger.current(next.proxyKey(), next.fingerprint()));
        assertNotEquals(old.notificationId(127), next.notificationId(127));
    }

    @Test public void routeChangesUseSeparateWatchIdentitiesAndRememberPreviousDelivery() {
        var ledger = new WechatNotificationLedger();
        var first = ledger.offer("key", "sender", "message", 10);
        assertNotEquals(first.notificationId(3), first.notificationId(127));
        assertNotEquals(first.notificationKey(3), first.notificationKey(127));
        assertEquals(0, ledger.delivered(first.proxyKey(), first.fingerprint(), 3).deliveredType());
        var next = ledger.offer("key", "sender", "next", 11);
        assertEquals(3, ledger.delivered(next.proxyKey(), next.fingerprint(), 127).deliveredType());
        assertEquals(127, ledger.remove("key").deliveredType());
    }
    @Test public void staleReplayAndRemovedMessageCannotChangeCurrentRoute() {
        var ledger = new WechatNotificationLedger();
        var old = ledger.offer("key", "sender", "old", 10);
        var next = ledger.offer("key", "sender", "new", 11);
        assertNull(ledger.current(old.proxyKey(), old.fingerprint()));
        assertNull(ledger.delivered(old.proxyKey(), old.fingerprint(), 3));
        assertNotNull(ledger.delivered(next.proxyKey(), next.fingerprint(), 127));
        ledger.remove("key");
        assertNull(ledger.delivered(next.proxyKey(), next.fingerprint(), 3));
    }
    @Test public void repeatedCallbackDoesNotRepeatButNewMessageDoes() {
        WechatNotificationLedger ledger = new WechatNotificationLedger();
        var first = ledger.offer("key", "sender", "message", 10);
        assertNull(ledger.offer("key", "sender", "message", 10));
        var next = ledger.offer("key", "sender", "message", 11);
        assertNotNull(next);
        assertEquals(first.id(), next.id());
        assertEquals(first.proxyKey(), next.proxyKey());
        assertFalse(next.fingerprint().contains("message"));
    }
    @Test public void removalAndClearInvalidateStagedProxyIdentity() {
        WechatNotificationLedger ledger = new WechatNotificationLedger();
        var first = ledger.offer("key", "sender", "message", 10);
        assertTrue(ledger.containsProxy(first.proxyKey()));
        assertEquals(first, ledger.remove("key"));
        assertFalse(ledger.containsProxy(first.proxyKey()));
        var reused = ledger.offer("key", "sender", "message", 10);
        assertNotEquals(first.proxyKey(), reused.proxyKey());
        ledger.clear();
        assertFalse(ledger.containsProxy(reused.proxyKey()));
    }
    @Test public void distinctSourceKeysDoNotCollideAndStorageIsBounded() {
        WechatNotificationLedger ledger = new WechatNotificationLedger();
        var first = ledger.offer("key0", "sender", "message", 10);
        var second = ledger.offer("key1", "sender", "message", 10);
        assertNotEquals(first.id(), second.id());
        for (int i = 2; i < 129; i++) ledger.offer("key" + i, "sender", "message", i);
        assertFalse(ledger.containsProxy(first.proxyKey()));
        assertTrue(ledger.containsProxy(second.proxyKey()));
    }
}

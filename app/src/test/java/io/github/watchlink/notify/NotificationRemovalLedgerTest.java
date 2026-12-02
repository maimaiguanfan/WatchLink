package io.github.watchlink.notify;

import org.junit.Test;
import static org.junit.Assert.*;
import io.github.watchlink.notify.NotificationRemovalLedger.Identity;

public class NotificationRemovalLedgerTest {
    private Identity id(String key, long post, int type) {
        return new Identity(key, "app", 1, post, type, "channel", "msg");
    }
    private NotificationRemovalLedger connected() {
        NotificationRemovalLedger ledger = new NotificationRemovalLedger();
        ledger.target("watch:1");
        return ledger;
    }
    @Test public void onlySubmittedAndActuallyRemovedNotificationsAreCandidates() {
        var ledger = connected(); var a = id("A", 100, 3); var b = id("B", 100, 3);
        ledger.submitted(a, "watch:1", 1);
        ledger.source("B", 1, 100, true, 2);
        assertTrue(ledger.pending("A", 100, "watch:1", 2).isEmpty());
        assertFalse(ledger.canDelete(b, "watch:1", 2));
        ledger.source("A", 1, 100, true, 3);
        assertEquals(java.util.List.of(a), ledger.pending("A", 100, "watch:1", 3));
    }
    @Test public void removalDuringNativeSendStillMakesLateSubmissionDeletable() {
        var ledger = connected(); var a = id("A", 100, 3);
        ledger.source("A", 1, 100, false, 1);
        // Native send started before removal, but returns only after the first cleanup attempt.
        ledger.source("A", 1, 100, true, 2);
        assertTrue(ledger.pending("A", 100, "watch:1", 3).isEmpty());
        ledger.submitted(a, "watch:1", 4);
        assertTrue(ledger.removed("A", 100));
        assertTrue(ledger.canDelete(a, "watch:1", 4));
    }

    @Test public void sourceEventMayArriveBeforeOrAfterNativeSubmission() {
        var ledger = connected(); var a = id("A", 100, 3);
        ledger.source("A", 1, 100, false, 1);
        ledger.submitted(a, "watch:1", 2);
        ledger.source("A", 1, 100, true, 3);
        assertTrue(ledger.canDelete(a, "watch:1", 3));
        var other = connected(); other.submitted(a, "watch:1", 1);
        other.source("A", 1, 100, false, 2); other.source("A", 1, 100, true, 3);
        assertTrue(other.canDelete(a, "watch:1", 3));
    }
    @Test public void boundedFallbackKeepsOtherKeysIndependent() {
        var ledger = connected(); var a = id("A", 100, 3); var b = id("B", 100, 3);
        ledger.submitted(a, "watch:1", 1); ledger.submitted(b, "watch:1", 1);
        ledger.source("A", 1, 100, true, 2); ledger.source("B", 1, 100, true, 2);
        assertTrue(ledger.beginAttempt(a, 100, "watch:1", 3));
        assertTrue(ledger.beginAttempt(a, 100, "watch:1", 4));
        assertFalse(ledger.beginAttempt(a, 100, "watch:1", 5));
        assertTrue(ledger.beginAttempt(b, 100, "watch:1", 5));
    }
    @Test public void filteredPhoneUpdatePreservesEarlierWatchDelivery() {
        var ledger = connected(); var sent = id("A", 100, 3);
        ledger.submitted(sent, "watch:1", 1);
        ledger.source("A", 1, 101, false, 2); // metadata/summary update filtered by native forwarding
        assertFalse(ledger.canDelete(sent, 100, "watch:1", 3));
        assertTrue(ledger.pending("A", 101, "watch:1", 3).isEmpty());
        ledger.source("A", 1, 101, true, 4);
        assertEquals(java.util.List.of(sent), ledger.pending("A", 101, "watch:1", 4));
        assertTrue(ledger.canDelete(sent, 101, "watch:1", 4));
        assertFalse(ledger.canDelete(sent, 100, "watch:1", 4));
    }
    @Test public void removedSnapshotCanBeNewerThanLastPostedCallback() {
        var ledger = connected(); var sent = id("A", 100, 3);
        ledger.submitted(sent, "watch:1", 1);
        ledger.source("A", 1, 102, true, 2);
        assertTrue(ledger.canDelete(sent, 102, "watch:1", 2));
    }
    @Test public void olderInFlightDeliveryAfterFilteredUpdateIsRetained() {
        var ledger = connected(); var old = id("A", 100, 3);
        ledger.source("A", 1, 101, false, 1);
        ledger.source("A", 1, 101, true, 2);
        ledger.submitted(old, "watch:1", 3);
        assertTrue(ledger.canDelete(old, 101, "watch:1", 3));
    }
    @Test public void updateDuringRetryCancelsOldRequestAndNewRemovalGetsOwnBudget() {
        var ledger = connected(); var old = id("A", 100, 3);
        ledger.submitted(old, "watch:1", 1); ledger.source("A", 1, 100, true, 2);
        assertTrue(ledger.beginAttempt(old, 100, "watch:1", 2));
        ledger.source("A", 1, 101, false, 3);
        assertFalse(ledger.beginAttempt(old, 100, "watch:1", 4));
        assertFalse(ledger.canDelete(old, 100, "watch:1", 4));
        ledger.source("A", 1, 101, true, 5);
        assertTrue(ledger.beginAttempt(old, 101, "watch:1", 5));
        assertTrue(ledger.beginAttempt(old, 101, "watch:1", 6));
        assertFalse(ledger.beginAttempt(old, 101, "watch:1", 7));
    }
    @Test public void delegatedPushUsesCapturedWirePackageAndOpaqueAndroidKey() {
        var ledger = connected();
        // A proxy's package need not equal the application shown on the phone; never infer one from the other.
        var sent = new Identity("0|push.proxy|1|opaque|42", "com.alibaba.android.rimet", 1, 100, 127, "vendor", "msg");
        ledger.submitted(sent, "watch:1", 1);
        ledger.source(sent.key(), 1, 101, true, 2);
        assertTrue(ledger.canDelete(sent, 101, "watch:1", 2));
        assertNull(ledger.nativeIdentity(sent.key(), "push.proxy", 1, 127, "watch:1"));
        assertEquals(sent, ledger.nativeIdentity(sent.key(), sent.pkg(), 1, 127, "watch:1"));
    }
    @Test public void sameKeyUpdateInvalidatesOldDeleteAndOldSubmission() {
        var ledger = connected(); var old = id("A", 100, 3); var next = id("A", 101, 3);
        ledger.submitted(old, "watch:1", 1); ledger.source("A", 1, 100, true, 2);
        ledger.source("A", 1, 101, false, 3);
        ledger.submitted(next, "watch:1", 4); ledger.submitted(old, "watch:1", 5);
        assertFalse(ledger.source("A", 1, 100, true, 6));
        assertFalse(ledger.canDelete(old, "watch:1", 6));
        assertFalse(ledger.removed("A", 101));
        assertTrue(ledger.removed("A", 100));
        ledger.source("A", 1, 101, true, 7);
        assertTrue(ledger.canDelete(next, "watch:1", 7));
    }
    @Test public void delayedPostedEventDoesNotResurrectRemoval() {
        var ledger = connected(); ledger.source("A", 1, 100, true, 1);
        ledger.source("A", 1, 100, false, 2);
        assertTrue(ledger.removed("A", 100));
    }
    @Test public void reconnectDoesNotReplayDeletionsButKeepsStagingTombstone() {
        var ledger = connected(); var a = id("A", 100, 3);
        ledger.submitted(a, "watch:1", 1); ledger.source("A", 1, 100, true, 2);
        ledger.target(null); ledger.target("watch:2");
        assertTrue(ledger.pending("A", 100, "watch:2", 3).isEmpty());
        assertTrue(ledger.removed("A", 100));
        ledger.submitted(a, "watch:1", 4);
        assertTrue(ledger.pending("A", 100, "watch:2", 4).isEmpty());
    }
    @Test public void mismatchedIdentityOrTargetCannotDelete() {
        var ledger = connected(); var a = id("A", 100, 3);
        ledger.submitted(a, "watch:1", 1); ledger.source("A", 1, 100, true, 2);
        assertNull(ledger.nativeIdentity("A", "other", 1, 3, "watch:1"));
        assertNull(ledger.nativeIdentity("A", "app", 2, 3, "watch:1"));
        assertNull(ledger.nativeIdentity("A", "app", 1, 127, "watch:1"));
        assertFalse(ledger.canDelete(a, "other:1", 2));
        assertFalse(ledger.beginAttempt(a, 100, "other:1", 2));
        assertTrue(ledger.canDelete(a, "watch:1", 2));
    }
    @Test public void retryBudgetIsPerRoute() {
        var ledger = connected(); var a = id("A", 100, 3); var b = id("A", 100, 127);
        ledger.submitted(a, "watch:1", 1); ledger.submitted(b, "watch:1", 1);
        ledger.source("A", 1, 100, true, 2);
        assertTrue(ledger.beginAttempt(a, 100, "watch:1", 2));
        assertTrue(ledger.beginAttempt(a, 100, "watch:1", 3));
        assertFalse(ledger.beginAttempt(a, 100, "watch:1", 4));
        assertTrue(ledger.beginAttempt(b, 100, "watch:1", 4));
    }
    @Test public void disabledOrHotReloadedStateCannotBeReused() {
        var ledger = connected(); var a = id("A", 100, 3);
        ledger.submitted(a, "watch:1", 1); ledger.source("A", 1, 100, true, 2);
        ledger.clear(); ledger.target("watch:1");
        assertFalse(ledger.canDelete(a, "watch:1", 3)); assertEquals(0, ledger.size());
    }
    @Test public void boundedAndExpiredIdentitiesFailClosed() {
        var ledger = connected();
        for (int i = 0; i <= NotificationRemovalLedger.LIMIT; i++) ledger.submitted(id("A" + i, 100, 3), "watch:1", 1);
        assertEquals(NotificationRemovalLedger.LIMIT, ledger.size());
        assertNull(ledger.nativeIdentity("A0", "app", 1, 3, "watch:1"));
        ledger.source("A1", 1, 100, true, 2);
        assertTrue(ledger.pending("A1", 100, "watch:1", 86_400_002).isEmpty());
        assertFalse(ledger.source("", 1, 100, true, 2));
        assertFalse(ledger.source("A", 1, 0, true, 2));
    }
    @Test public void stageCancellationPreservesNewerGeneration() {
        var queue = new DisconnectNotificationQueue<Long>();
        queue.stage("A", 101L, 1, false);
        assertFalse(queue.removeMatching("A", post -> post == 100));
        assertEquals(1, queue.size(2));
        assertTrue(queue.removeMatching("A", post -> post == 101));
        assertEquals(0, queue.size(2));
    }
}

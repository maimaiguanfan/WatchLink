package io.github.watchlink.live;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class LiveCardJournalTest {
    private static final String A = "a".repeat(64), B = "b".repeat(64);
    private static LiveWindowPayload payload(String key) {
        return new LiveWindowPayload("UMS",key,"example.app","private-title","private-text","private-cap","", "TAXI",-1,0);
    }
    private static final class Disk implements LiveCardJournal.Store {
        Set<String> saved = Set.of(); boolean fail;
        @Override public boolean write(Set<String> values) { if (fail) return false; saved = Set.copyOf(values); return true; }
        LiveCardJournal restart() { return new LiveCardJournal(saved,this); }
    }
    @Test public void writeAheadSurvivesCrashAndClosesBeforeFreshCard() {
        var disk = new Disk(); var journal = disk.restart(); var card = LiveCardJournal.Card.of(A,payload("order-secret"));
        assertTrue(journal.beforeOpen(card)); // Process dies here or just after native submission.
        var restarted = disk.restart(); assertTrue(restarted.blocked(A));
        assertFalse(restarted.beforeOpen(card));
        List<String> sent = new ArrayList<>();
        assertTrue(restarted.recover(A,0,c -> { sent.add(c.closeJson()); return true; }));
        assertEquals(1,sent.size()); assertTrue(sent.get(0).contains("\"notificationId\":" + card.id()));
        assertTrue(sent.get(0).contains("\"notification.live.operation\":2"));
        assertTrue(sent.get(0).contains("0|example.app|" + card.id() + "|watchlink-live|0"));
        assertFalse(sent.get(0).contains("private"));
        assertTrue(restarted.beforeOpen(card));
    }
    @Test public void journalContainsOnlyDeviceAndNativeCloseIdentity() {
        var disk = new Disk(); var journal = disk.restart();
        assertTrue(journal.beforeOpen(LiveCardJournal.Card.of(A,payload("order-secret"))));
        String saved = disk.saved.toString();
        assertFalse(saved.contains("order-secret")); assertFalse(saved.contains("private"));
        assertTrue(saved.contains("example.app")); assertTrue(saved.contains(A));
    }
    @Test public void wrongWatchAndAmbiguousRoutingNeverReceiveRecoveryClose() {
        var disk = new Disk(); var card = LiveCardJournal.Card.of(A,payload("order"));
        disk.restart().beforeOpen(card); var journal = disk.restart();
        List<String> sent = new ArrayList<>();
        assertFalse(journal.recover(null,0,c -> { sent.add(c.device()); return true; }));
        assertTrue(journal.recover(B,0,c -> { sent.add(c.device()); return true; }));
        assertTrue(sent.isEmpty()); assertTrue(journal.blocked(A));
        assertTrue(journal.recover(A,0,c -> { sent.add(c.device()); return true; }));
        assertEquals(List.of(A),sent);
    }
    @Test public void closeFailureBacksOffAndBlocksFreshOpen() {
        var disk = new Disk(); var card = LiveCardJournal.Card.of(A,payload("order"));
        disk.restart().beforeOpen(card); var journal = disk.restart();
        assertFalse(journal.recover(A,0,c -> false)); assertEquals(1000,journal.nextDelay(A,0));
        assertFalse(journal.beforeOpen(card));
        assertFalse(journal.recover(A,999,c -> { fail("too early"); return true; }));
        assertTrue(journal.recover(A,1000,c -> true));
        assertTrue(journal.beforeOpen(card));
    }
    @Test public void repeatedFailuresUseBoundedBackoffAndReconnectRearms() {
        var disk = new Disk(); disk.restart().beforeOpen(LiveCardJournal.Card.of(A,payload("order")));
        var journal = disk.restart();
        for (long now : new long[]{0,1000,3000,7000}) assertFalse(journal.recover(A,now,c -> false));
        assertEquals(300_000,journal.nextDelay(A,7000));
        journal.reconnect(); assertEquals(0,journal.nextDelay(A,8000));
        assertTrue(journal.recover(A,8000,c -> true));
    }
    @Test public void openWriteFailureNeverAuthorizesNativeSubmission() {
        var disk = new Disk(); disk.fail = true; var journal = disk.restart();
        assertFalse(journal.beforeOpen(LiveCardJournal.Card.of(A,payload("order"))));
        assertEquals(0,journal.size()); assertTrue(disk.saved.isEmpty());
    }
    @Test public void failedClosePersistenceKeepsIdentityAndBlocksReopenUntilRetried() {
        var disk = new Disk(); var journal = disk.restart(); var card = LiveCardJournal.Card.of(A,payload("order"));
        assertTrue(journal.beforeOpen(card)); disk.fail=true;
        assertFalse(journal.closed(card)); assertTrue(journal.blocked(A));
        assertFalse(journal.beforeOpen(card)); disk.fail=false;
        assertTrue(journal.recover(A,0,c -> true)); assertTrue(disk.saved.isEmpty());
        assertTrue(journal.beforeOpen(card));
    }
    @Test public void successfulCloseRemovesRestartWork() {
        var disk = new Disk(); var journal = disk.restart(); var card = LiveCardJournal.Card.of(A,payload("order"));
        journal.beforeOpen(card); assertTrue(journal.closed(card));
        assertEquals(0,disk.restart().size());
    }
    @Test public void capacityNeverEvictsAnUnclosedIdentity() {
        var disk = new Disk(); var journal = disk.restart();
        for (int i=0;i<LiveCardJournal.CAPACITY;i++) assertTrue(journal.beforeOpen(LiveCardJournal.Card.of(A,payload("order"+i))));
        assertFalse(journal.beforeOpen(LiveCardJournal.Card.of(A,payload("extra"))));
        assertEquals(LiveCardJournal.CAPACITY,disk.restart().size());
    }
    @Test public void watchHandoverRetainsOldWatchCloseUntilItReturns() {
        var disk = new Disk(); var journal = disk.restart(); var a = LiveCardJournal.Card.of(A,payload("order"));
        journal.beforeOpen(a); journal.requireRecovery(A);
        assertTrue(journal.beforeOpen(LiveCardJournal.Card.of(B,payload("order"))));
        assertTrue(journal.blocked(A)); assertFalse(journal.blocked(B));
        assertTrue(journal.recover(A,0,c -> c.device().equals(A))); assertEquals(1,journal.size());
    }
    @Test public void invalidPersistedRecordsDoNotGenerateCommands() {
        var journal = new LiveCardJournal(Set.of("garbage", "raw-mac|example.app|123|TAXI", A+"|example.app|1073741824|INVALID"), values -> true);
        assertEquals(0,journal.size());
    }
}

package io.github.watchlink.xposed;

import org.junit.Test;
import static org.junit.Assert.*;

public class HealthWorkOperationQueueTest {
    @Test public void repeatedConfigIsCoalescedAndConfirmedWorkIsSkipped() {
        var q = new HealthWorkOperationQueue();
        q.want("cloud", "6", ""); q.want("cloud", "6", "");
        var batch = q.take();
        assertEquals(1, batch.size());
        q.want("cloud", "6", "");
        assertTrue(q.take().isEmpty());
        assertTrue(q.finish(batch.get("cloud"), true));
        q.want("cloud", "6", "6");
        assertFalse(q.pending());
    }
    @Test public void failureAndCancellationKeepRetryPending() {
        var q = new HealthWorkOperationQueue();
        q.want("cancel", "yes", "");
        var op = q.take().get("cancel");
        assertFalse(q.finish(op, false));
        assertEquals(op, q.take().get("cancel"));
    }
    @Test public void staleSuccessCannotConfirmNewConfiguration() {
        var q = new HealthWorkOperationQueue();
        q.want("cloud", "6", "");
        var old = q.take().get("cloud");
        q.want("cloud", "12", "");
        assertTrue(q.take().isEmpty());
        assertFalse(q.finish(old, true));
        assertEquals("12", q.take().get("cloud").value());
    }
    @Test public void revertMustRunEvenIfPriorValueWasConfirmedBeforeInflightChange() {
        var q = new HealthWorkOperationQueue();
        q.want("cloud", "12", "6");
        var old = q.take().get("cloud");
        q.want("cloud", "6", "6");
        assertFalse(q.finish(old, true));
        assertEquals("6", q.take().get("cloud").value());
    }
    @Test public void disableInvalidatesOldAckAndDoesNotRetryObsoleteFailures() {
        var q = new HealthWorkOperationQueue();
        q.want("cancel", "yes", "");
        var old = q.take().get("cancel");
        q.forget("cancel");
        assertFalse(q.finish(old, false));
        assertFalse(q.pending());
        q.want("cancel", "yes", "");
        assertNotEquals(old, q.take().get("cancel"));
    }
}

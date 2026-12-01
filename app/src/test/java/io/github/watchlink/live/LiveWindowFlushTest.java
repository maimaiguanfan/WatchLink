package io.github.watchlink.live;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class LiveWindowFlushTest {
    private static LiveWindowPayload card(String key, String text) {
        return new LiveWindowPayload("UMS", key, "example.app", "配送", text, "配送", text, "DELIVERY", -1, 0);
    }

    /** Controlled serial worker: exercise real scheduling/cancellation without sleeping. */
    private static class Worker extends ScheduledThreadPoolExecutor {
        long now;
        final List<Task> tasks = new ArrayList<>();
        Worker() { super(1); }
        private class Task extends FutureTask<Void> implements ScheduledFuture<Void> {
            final long at;
            Task(Runnable run, long at) { super(run, null); this.at = at; }
            @Override public long getDelay(TimeUnit unit) { return unit.convert(at - now, TimeUnit.MILLISECONDS); }
            @Override public int compareTo(Delayed other) { return Long.compare(getDelay(TimeUnit.MILLISECONDS), other.getDelay(TimeUnit.MILLISECONDS)); }
        }
        @Override public ScheduledFuture<?> schedule(Runnable run, long delay, TimeUnit unit) {
            Task task = new Task(run, now + unit.toMillis(delay)); tasks.add(task); return task;
        }
        void advance(long time) {
            now = time;
            for (;;) {
                Task next = tasks.stream().filter(t -> !t.isDone() && t.at <= now).findFirst().orElse(null);
                if (next == null) break;
                next.run();
                try { next.get(); } catch (Exception e) { throw new AssertionError(e); }
            }
        }
    }

    @Test public void sendsLatestAtDeadlineWithoutAnotherIncomingEvent() {
        Worker worker = new Worker();
        LiveWindowTracker tracker = new LiveWindowTracker();
        List<LiveWindowPayload> sent = new ArrayList<>();
        try (LiveWindowFlush flush = new LiveWindowFlush(tracker, worker, () -> worker.now, sent::add)) {
            tracker.onUpsert(card("ums:1", "10分钟"), 0);
            worker.advance(1000);
            assertNull(tracker.onUpsert(card("ums:1", "9分钟"), worker.now)); flush.schedule();
            worker.advance(2000);
            assertNull(tracker.onUpsert(card("ums:1", "8分钟"), worker.now)); flush.schedule();
            worker.advance(2499); assertTrue(sent.isEmpty());
            worker.advance(2500);
            assertEquals(1, sent.size()); assertEquals("8分钟", sent.get(0).text());
            assertEquals(LiveWindowPayload.OP_UPDATE, sent.get(0).operation());
            worker.advance(10000); assertEquals(1, sent.size());
        } finally { worker.shutdownNow(); }
    }

    @Test public void duplicatesRefreshLivenessWithoutPostponingTransmission() {
        LiveWindowTracker tracker = new LiveWindowTracker();
        var base = card("ums:1", "10分钟");
        tracker.onUpsert(base, 0);
        tracker.onUpsert(base, 2400);
        assertNotNull(tracker.onUpsert(card("ums:1", "9分钟"), 2500));
        tracker.onUpsert(card("ums:1", "9分钟"), 10000);
        assertTrue(tracker.expireStale(11000, 5000).isEmpty());
        assertEquals(1, tracker.expireStale(15000, 5000).size());
    }

    @Test public void revertingToDisplayedContentCancelsPendingChange() {
        LiveWindowTracker tracker = new LiveWindowTracker();
        tracker.onUpsert(card("ums:1", "10分钟"), 0);
        tracker.onUpsert(card("ums:1", "9分钟"), 1000);
        tracker.onUpsert(card("ums:1", "10分钟"), 2000);
        assertEquals(-1, tracker.nextPendingDelay(2000));
        assertTrue(tracker.drainPending(3000).isEmpty());
    }

    @Test public void closeDisableAndTeardownCannotResurrectPendingCards() {
        for (int mode = 0; mode < 3; mode++) {
            Worker worker = new Worker();
            LiveWindowTracker tracker = new LiveWindowTracker();
            List<LiveWindowPayload> sent = new ArrayList<>();
            LiveWindowFlush flush = new LiveWindowFlush(tracker, worker, () -> worker.now, sent::add);
            try {
                tracker.onUpsert(card("ums:1", "10分钟"), 0);
                tracker.onUpsert(card("ums:1", "9分钟"), 1000); flush.schedule();
                if (mode == 0) assertEquals(2, tracker.onUpsert(card("ums:1", "").withOperation(2), 1100).operation());
                else if (mode == 1) tracker.closeSourceGroup(false);
                else flush.close();
                worker.advance(5000); assertTrue(sent.isEmpty());
            } finally { flush.close(); worker.shutdownNow(); }
        }
    }

    @Test public void incompleteSnapshotPreservesUnseenCardsAndCompleteSnapshotClosesThem() {
        LiveWindowTracker tracker = new LiveWindowTracker();
        tracker.onUpsert(card("ums:first", "10分钟"), 0);
        tracker.onUpsert(card("ums:after-limit", "10分钟"), 0);
        tracker.onUpsert(card("ums:after-limit", "9分钟"), 1000);
        assertTrue(tracker.reconcilePrefix("ums:", Set.of("ums:first"), false).isEmpty());
        assertEquals(2, tracker.activeCount());
        var removed = tracker.reconcilePrefix("ums:", Set.of("ums:first"), true);
        assertEquals(1, removed.size()); assertEquals("ums:after-limit", removed.get(0).stableKey());
        assertTrue(tracker.drainPending(5000).isEmpty());
    }
}

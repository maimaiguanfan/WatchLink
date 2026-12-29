package io.github.watchlink.validation;

import static org.junit.Assert.*;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class PendingBroadcastsTest {
    @Test public void closeFinishesQueuedWorkBeforeTheHostDiscardsItsQueue() throws Exception {
        for (var worker : List.of(new ScheduledThreadPoolExecutor(1), Executors.newSingleThreadExecutor(),
                new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16)))) {
            var queue = new PendingBroadcasts();
            var started = new CountDownLatch(1);
            var block = new CountDownLatch(1);
            var actions = new AtomicInteger();
            var finished = new AtomicInteger();
            try {
                worker.execute(() -> {
                    started.countDown();
                    try { block.await(); }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                });
                assertTrue(started.await(3, TimeUnit.SECONDS));
                queue.execute(worker, finished::incrementAndGet, actions::incrementAndGet);
                queue.close();
                assertEquals(1, finished.get());
                var discarded = worker.shutdownNow();
                assertEquals(1, discarded.size());
                discarded.get(0).run(); // A concurrent dequeue must still skip stale work.
                assertEquals(0, actions.get());
                assertEquals(1, finished.get());
            } finally {
                block.countDown();
                worker.shutdownNow();
            }
        }
    }

    @Test public void runningHandlerOwnsItsResultUntilItReturns() throws Exception {
        var queue = new PendingBroadcasts();
        var worker = Executors.newSingleThreadExecutor();
        var started = new CountDownLatch(1);
        var block = new CountDownLatch(1);
        var finished = new AtomicInteger();
        try {
            queue.execute(worker, finished::incrementAndGet, () -> {
                started.countDown();
                try { block.await(); }
                catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
            });
            assertTrue(started.await(3, TimeUnit.SECONDS));
            queue.close();
            assertEquals(0, finished.get());
            block.countDown();
            worker.shutdown();
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS));
            assertEquals(1, finished.get());
        } finally {
            block.countDown();
            worker.shutdownNow();
        }
    }

    @Test public void rejectionBeforeOrDuringCloseAndLateDeliveryFinishExactlyOnce() {
        var queue = new PendingBroadcasts();
        var finished = new AtomicInteger();
        Runnable stale = () -> fail("Rejected task ran");
        queue.execute(job -> { throw new RejectedExecutionException(); }, finished::incrementAndGet, stale);
        assertEquals(1, finished.get());
        queue.execute(job -> {
            queue.close();
            throw new RejectedExecutionException();
        }, finished::incrementAndGet, stale);
        assertEquals(2, finished.get());
        queue.execute(job -> fail("Submitted after close"), finished::incrementAndGet, stale);
        queue.close();
        assertEquals(3, finished.get());
    }

    @Test public void failedHandlerStillFinishesAndDoesNotConsumeOtherResults() {
        var queue = new PendingBroadcasts();
        var jobs = new ArrayDeque<Runnable>();
        var finished = new AtomicInteger();
        Runnable finish = finished::incrementAndGet;
        queue.execute(jobs::add, finish, () -> { throw new IllegalStateException(); });
        queue.execute(jobs::add, finish, () -> fail("Closed task ran"));
        assertThrows(IllegalStateException.class, jobs.remove()::run);
        assertEquals(1, finished.get());
        queue.close();
        jobs.remove().run();
        assertEquals(2, finished.get());
    }

    @Test public void closingBetweenHandoffsCancelsOnlyTheDelayedResult() {
        for (boolean closeBeforeSchedule : new boolean[]{false, true}) {
            var queue = new PendingBroadcasts();
            var delayed = new ArrayDeque<Runnable>();
            var finished = new AtomicInteger();
            Runnable finish = finished::incrementAndGet;
            queue.handoff(Runnable::run, finish, () -> {
                if (closeBeforeSchedule) queue.close();
                queue.handoff(delayed::add, finish, () -> fail("Stale response executed"));
            });
            assertEquals(closeBeforeSchedule ? 1 : 0, finished.get());
            queue.close();
            delayed.forEach(Runnable::run);
            assertEquals(1, finished.get());
        }
    }
}

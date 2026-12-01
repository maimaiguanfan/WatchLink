package io.github.watchlink.live;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** One-shot trailing flush on the host's serial worker; never captures a stale payload in a timer. */
public final class LiveWindowFlush implements AutoCloseable {
    private final LiveWindowTracker tracker;
    private final ScheduledExecutorService worker;
    private final LongSupplier clock;
    private final Consumer<LiveWindowPayload> send;
    private ScheduledFuture<?> future;
    private boolean closed;

    public LiveWindowFlush(LiveWindowTracker tracker, ScheduledExecutorService worker,
            LongSupplier clock, Consumer<LiveWindowPayload> send) {
        this.tracker = tracker;
        this.worker = worker;
        this.clock = clock;
        this.send = send;
    }

    public synchronized void schedule() {
        if (future != null) { future.cancel(false); future = null; }
        if (closed) return;
        long delay = tracker.nextPendingDelay(clock.getAsLong());
        if (delay >= 0) future = worker.schedule(this::flush, delay, TimeUnit.MILLISECONDS);
    }

    private synchronized void flush() {
        if (closed) return;
        future = null;
        try {
            for (LiveWindowPayload payload : tracker.drainPending(clock.getAsLong())) send.accept(payload);
        } finally {
            schedule();
        }
    }

    @Override public synchronized void close() {
        closed = true;
        if (future != null) { future.cancel(false); future = null; }
    }
}

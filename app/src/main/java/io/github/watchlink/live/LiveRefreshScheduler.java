package io.github.watchlink.live;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Coalesces source invalidations without moving an already scheduled read into the future. */
public final class LiveRefreshScheduler implements AutoCloseable {
    private final ScheduledExecutorService worker;
    private final Runnable refresh;
    private ScheduledFuture<?> future;
    private boolean closed;

    public LiveRefreshScheduler(ScheduledExecutorService worker, Runnable refresh) {
        this.worker = worker;
        this.refresh = refresh;
    }

    public synchronized void request(long delayMs) {
        if (closed) return;
        long delay = Math.max(0, delayMs);
        if (future != null && !future.isDone()) {
            if (future.getDelay(TimeUnit.MILLISECONDS) <= delay) return;
            future.cancel(false);
        }
        future = worker.schedule(this::run, delay, TimeUnit.MILLISECONDS);
    }

    private void run() {
        synchronized (this) {
            if (closed) return;
            future = null;
        }
        refresh.run();
    }

    public synchronized void cancel() {
        if (future != null) future.cancel(false);
        future = null;
    }

    @Override public synchronized void close() {
        closed = true;
        cancel();
    }
}

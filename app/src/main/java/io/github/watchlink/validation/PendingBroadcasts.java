package io.github.watchlink.validation;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;

/** Tracks goAsync() work until it starts. Close before the host worker's shutdownNow(). */
public final class PendingBroadcasts implements AutoCloseable {
    private final Map<Object, Runnable> waiting = new HashMap<>();
    private boolean closed;

    public void execute(Executor worker, Runnable finish, Runnable action) {
        handoff(worker, finish, () -> {
            try { action.run(); }
            finally { finish.run(); }
        });
    }

    /** The started action owns completion, including any delayed response it schedules. */
    public void handoff(Executor worker, Runnable onDiscard, Runnable action) {
        Object ticket = new Object();
        if (!add(ticket, onDiscard)) {
            onDiscard.run();
            return;
        }
        try {
            worker.execute(() -> {
                if (claim(ticket)) action.run();
            });
        } catch (RuntimeException rejected) {
            // The worker may reject after close has already finished this broadcast.
            if (claim(ticket)) onDiscard.run();
        }
    }

    private synchronized boolean add(Object ticket, Runnable onDiscard) {
        if (closed) return false;
        waiting.put(ticket, onDiscard);
        return true;
    }

    private synchronized boolean claim(Object ticket) {
        return waiting.remove(ticket) != null;
    }

    @Override public void close() {
        Runnable[] discarded;
        synchronized (this) {
            closed = true;
            discarded = waiting.values().toArray(new Runnable[0]);
            waiting.clear();
        }
        // Binder calls must not hold the queue lock or prevent other receivers from finishing.
        for (Runnable finish : discarded) {
            try { finish.run(); } catch (RuntimeException ignored) {}
        }
    }
}

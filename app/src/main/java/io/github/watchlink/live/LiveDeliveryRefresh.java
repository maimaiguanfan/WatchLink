package io.github.watchlink.live;

import java.util.concurrent.ScheduledExecutorService;
import java.util.function.BooleanSupplier;

/** Source verification only while a delivery is active; unchanged snapshots never force a send. */
public final class LiveDeliveryRefresh implements AutoCloseable {
    public static final long INTERVAL_MS = 15_000L;
    private final BooleanSupplier needed;
    private final LiveRefreshScheduler scheduler;

    public LiveDeliveryRefresh(ScheduledExecutorService worker, BooleanSupplier needed, Runnable refresh) {
        this.needed = needed;
        scheduler = new LiveRefreshScheduler(worker, () -> {
            try {
                if (needed.getAsBoolean()) refresh.run();
            } finally {
                update();
            }
        });
    }

    public void update() {
        if (needed.getAsBoolean()) scheduler.request(INTERVAL_MS);
        else scheduler.cancel();
    }

    @Override public void close() { scheduler.close(); }
}

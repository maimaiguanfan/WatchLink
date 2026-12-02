package io.github.watchlink.xposed;

import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.os.SystemClock;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Aggressive background mode only. Health 17.0.10.330 classes32.dex, defining host loader.
 * Cancels the started-service record before killing its process; no component disable or polling.
 * Ordinary idle/plan-transfer behavior remains in HealthPlanIdleRelease.
 */
final class HealthPlanPauseBridge implements AutoCloseable {
    private final HealthPurificationBridge host;
    private final AtomicBoolean queued = new AtomicBoolean();
    private volatile boolean ready;
    private volatile boolean closed;
    private volatile Service service;

    HealthPlanPauseBridge(HealthPurificationBridge host) { this.host = host; }

    void install() {
        // This is the exact native startService caller, not a global Context startService hook.
        host.attempt("PLAN_START_GATE", () -> host.intercept("htt", "o", void.class,
                "plan.pause.source", chain -> {
                    if (!paused()) return chain.proceed();
                    host.hit("plan_start_paused");
                    return null;
                }));
        if (!host.isMain) return;
        ready = host.attempt("PLAN_PAUSE_SERVICE", () -> {
            // Resolve the whole lifecycle contract before installing any service gates.
            String name = HealthPlanIdleRelease.SERVICE;
            var create = host.method(name, "onCreate", void.class);
            var start = host.method(name, "onStartCommand", int.class, Intent.class, int.class, int.class);
            var destroy = host.method(name, "onDestroy", void.class);
            var queue = host.method(name, "f", void.class);
            var work = host.method(name, "e", void.class);
            host.add(create, "plan.pause.create", chain -> {
                service = (Service) chain.getThisObject();
                try { return chain.proceed(); }
                finally { stateChanged(); }
            }, true);
            host.add(start, "plan.pause.start", chain -> {
                service = (Service) chain.getThisObject();
                if (!ready || !paused()) return chain.proceed();
                stateChanged();
                return Service.START_NOT_STICKY;
            }, true);
            for (var method : new java.lang.reflect.Method[]{queue, work}) {
                host.add(method, "plan.pause." + method.getName(), chain -> {
                    if (!ready || !paused()) return chain.proceed();
                    service = (Service) chain.getThisObject();
                    stateChanged();
                    return null;
                }, true);
            }
            host.add(destroy, "plan.pause.destroy", chain -> {
                try { return chain.proceed(); }
                finally {
                    if (service == chain.getThisObject()) service = null;
                    host.backgroundWorkFinished();
                }
            }, true);
        });
    }

    private boolean paused() {
        // An unread journal is not evidence of a swipe. Never kill a normal cold UI launch
        // merely because the WorkManager startup gate is temporarily closed.
        return !closed && host.active(() -> host.confirmedWorkPause());
    }

    /** Called after journal load/change too, covering services created before the worker read it. */
    void stateChanged() {
        if (!ready || !host.isMain || service == null || !paused() || !queued.compareAndSet(false, true)) return;
        host.main.postAtTime(() -> {
            queued.set(false);
            if (!paused()) return;
            // Suppressed work must also release its started-service record. Otherwise a cold
            // process with unknown startup metadata can never become idle/cached for cleanup.
            host.execute(() -> {
                if (!paused()) return;
                if (host.attempt("PLAN_PAUSED_STOP", () -> stopService(host))) host.backgroundWorkFinished();
            });
        }, this, SystemClock.uptimeMillis());
    }

    /** Every cleanup coordinator stops the native started-service record before process release. */
    static void stopBeforeTaskRelease(HealthPurificationBridge host) {
        if (!host.active(() -> host.config.releaseOnTaskRemoved()) || host.context == null) return;
        // Let the coordinator abort on a Binder/security failure, rather than entering a
        // kill/restart loop while Android still holds a started-service request.
        stopService(host);
    }

    private static void stopService(HealthPurificationBridge host) {
        boolean found = host.context.stopService(new Intent().setComponent(new ComponentName(
                HealthPurificationPolicy.PACKAGE, HealthPlanIdleRelease.SERVICE)));
        // false means no matching started service; it is not an error or evidence of process exit.
        host.event("PLAN_STOP_REQUESTED found=" + found);
    }

    static void stopThenRelease(BooleanSupplier enabled, Runnable stop, Runnable release) {
        if (!enabled.getAsBoolean()) return;
        stop.run();
        // A user reopen/toggle change while the stop Binder call was in progress revokes release.
        if (enabled.getAsBoolean()) release.run();
    }

    @Override public void close() {
        closed = true;
        ready = false;
        service = null;
        host.main.removeCallbacksAndMessages(this);
    }
}

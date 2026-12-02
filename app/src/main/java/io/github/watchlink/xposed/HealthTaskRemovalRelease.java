package io.github.watchlink.xposed;

import android.app.ActivityManager;
import android.content.Intent;
import android.os.Process;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Explicit aggressive opt-in. PhoneService owns the trigger and survives each cleanup.
 * Health 17.0.10.330 classes2.dex: PhoneService.onTaskRemoved(Intent):void, defining host loader.
 * No activity, service, widget, recording, transfer or idle-time conditions are consulted.
 */
final class HealthTaskRemovalRelease implements AutoCloseable {
    static final String PHONE_PROCESS = HealthPurificationPolicy.PACKAGE + ":PhoneService";
    static final String DAEMON_PROCESS = HealthPurificationPolicy.PACKAGE + ":DaemonService";
    private final HealthPurificationBridge host;
    private final AtomicInteger pending = new AtomicInteger();
    // Independent of cloud/account work: a swipe never waits behind purification scheduling.
    // No thread is created until a swipe; its idle worker expires after five seconds.
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(0, 1, 5, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), task -> {
                Thread thread = new Thread(task, "WatchLink-task-removal");
                thread.setDaemon(true);
                return thread;
            });

    HealthTaskRemovalRelease(HealthPurificationBridge host) { this.host = host; }

    void install() {
        if (!PHONE_PROCESS.equals(host.process)) return;
        host.attempt("TASK_REMOVAL", () -> host.intercept("com.huawei.hwservicesmgr.PhoneService",
                "onTaskRemoved", void.class, "task_removed", chain -> {
                    try { return chain.proceed(); }
                    finally { request(); }
                }, Intent.class));
    }

    private void request() {
        if (!host.active(() -> host.config.releaseOnTaskRemoved())) return;
        long event = android.os.SystemClock.elapsedRealtimeNanos();
        pending.incrementAndGet();
        try {
            executor.execute(() -> {
                try {
                    host.pauseWorkAfterTaskRemoval(event);
                    // Cancel AMS's started/restarting record before SIGKILL. Pausing WorkManager
                    // alone cannot prevent a taskRemoved StartItem from restarting this service.
                    HealthPlanPauseBridge.stopBeforeTaskRelease(host);
                    release();
                }
                finally { pending.decrementAndGet(); }
            });
        } catch (RuntimeException error) {
            pending.decrementAndGet();
            if (!host.closed) host.failure("TASK_REMOVAL_QUEUE", error);
        }
    }

    private void release() {
        if (!host.active(() -> host.config.releaseOnTaskRemoved()) || host.context == null) return;
        try {
            ActivityManager manager = host.context.getSystemService(ActivityManager.class);
            var running = manager == null ? null : manager.getRunningAppProcesses();
            if (running == null) { host.event("TASK_REMOVAL_PROCESS_LIST_UNAVAILABLE"); return; }
            var snapshot = new ArrayList<>(running);
            // Release the main process first, dropping its WebView isolated-service bindings.
            snapshot.sort(Comparator.comparing(info -> !HealthPurificationPolicy.PACKAGE.equals(info.processName)));
            int requested = 0;
            for (var process : snapshot) {
                if (!host.active(() -> host.config.releaseOnTaskRemoved())) return;
                if (!isTarget(process.processName, process.uid, process.pid, Process.myUid(), Process.myPid())) continue;
                try {
                    Process.killProcess(process.pid);
                    requested++;
                } catch (RuntimeException error) { host.failure("TASK_REMOVAL_SIGNAL", error); }
            }
            // A signal request is not proof of exit. WorkManager bindings/jobs are paused separately.
            host.event("TASK_REMOVAL_RELEASE_REQUESTED count=" + requested);
        } catch (RuntimeException error) { host.failure("TASK_REMOVAL_RELEASE", error); }
    }

    /** Identity boundary only: never use package-wide force-stop or include isolated/shared WebView UIDs. */
    static boolean isTarget(String name, int uid, int pid, int hostUid, int hostPid) {
        return hostUid > 0 && uid == hostUid && pid > 0 && pid != hostPid && name != null
                && (HealthPurificationPolicy.PACKAGE.equals(name)
                    || name.startsWith(HealthPurificationPolicy.PACKAGE + ":"))
                && !PHONE_PROCESS.equals(name) && !DAEMON_PROCESS.equals(name);
    }

    boolean busy() { return pending.get() > 0; }

    @Override public void close() { executor.shutdownNow(); }
}

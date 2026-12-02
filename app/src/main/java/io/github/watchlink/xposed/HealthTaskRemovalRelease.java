package io.github.watchlink.xposed;

import android.app.ActivityManager;
import android.content.Intent;
import java.util.function.BooleanSupplier;
import android.os.Process;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Aggressive background cleanup. Every Health process can coordinate; core processes survive.
 * Health 17.0.10.330 classes2.dex: PhoneService.onTaskRemoved(Intent):void, defining host loader.
 * UI launch/return transitions revoke cleanup; recording, transfer and idle-time gates do not.
 */
final class HealthTaskRemovalRelease implements AutoCloseable {
    static final String PHONE_PROCESS = HealthPurificationPolicy.PACKAGE + ":PhoneService";
    static final String DAEMON_PROCESS = HealthPurificationPolicy.PACKAGE + ":DaemonService";
    private final HealthPurificationBridge host;
    private final AtomicInteger pending = new AtomicInteger();
    private long lastBackgroundToken = -1;
    // Independent of cloud/account work: a swipe never waits behind purification scheduling.
    // No thread is created until cleanup is requested; its idle worker expires after five seconds.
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
                    finally { request(() -> true, "task_removed"); }
                }, Intent.class));
    }

    synchronized void background(long token) {
        if (token < 0 || token == lastBackgroundToken) return;
        lastBackgroundToken = token;
        request(() -> host.backgroundAccepts(token), "background", () -> {
            synchronized (this) { if (lastBackgroundToken == token) lastBackgroundToken = -1; }
        });
    }

    private void request(BooleanSupplier current, String reason) {
        request(current, reason, () -> {});
    }

    private void request(BooleanSupplier current, String reason, Runnable finished) {
        if (!host.active(() -> host.config.releaseOnTaskRemoved())) { finished.run(); return; }
        long event = android.os.SystemClock.elapsedRealtimeNanos();
        pending.incrementAndGet();
        try {
            executor.execute(() -> {
                try {
                    if (!current.getAsBoolean() || host.foregroundActive() || host.hasOtherForegroundOwner()) return;
                    HealthWorkPauseState token = host.pauseWorkAfterTaskRemoval(event);
                    BooleanSupplier allowed = () -> current.getAsBoolean() && host.releaseAllowed(token)
                            && !host.hasOtherForegroundOwner();
                    HealthPlanPauseBridge.stopThenRelease(allowed,
                            () -> HealthPlanPauseBridge.stopBeforeTaskRelease(host), () -> release(allowed, reason));
                } catch (RuntimeException error) {
                    host.failure("BACKGROUND_RELEASE_PREPARE", error);
                } finally { pending.decrementAndGet(); finished.run(); }
            });
        } catch (RuntimeException error) {
            pending.decrementAndGet();
            finished.run();
            if (!host.closed) host.failure("BACKGROUND_RELEASE_QUEUE", error);
        }
    }

    private void release(BooleanSupplier allowed, String reason) {
        if (!allowed.getAsBoolean() || host.context == null) return;
        try {
            ActivityManager manager = host.context.getSystemService(ActivityManager.class);
            // Remove started-service restart demand before killing any target process. Bound
            // WorkManager sessions were detached by the pause transition; never stop core services.
            var services = manager == null ? null : manager.getRunningServices(Integer.MAX_VALUE);
            if (services != null) for (var service : services) {
                if (!allowed.getAsBoolean()) return;
                if (service.uid != Process.myUid() || !isHealthProcess(service.process) || isCore(service.process)
                        || service.service == null || !HealthPurificationPolicy.PACKAGE.equals(service.service.getPackageName())) continue;
                if (!host.attempt("BACKGROUND_SERVICE_STOP",
                        () -> host.context.stopService(new Intent().setComponent(service.service)))) return;
            }
            var running = manager == null ? null : manager.getRunningAppProcesses();
            int requested = 0;
            if (running != null) {
                var snapshot = new ArrayList<>(running);
                snapshot.sort(Comparator.comparing(info -> !HealthPurificationPolicy.PACKAGE.equals(info.processName)));
                for (var process : snapshot) {
                    if (!allowed.getAsBoolean()) return;
                    if (!isTarget(process.processName, process.uid, process.pid, Process.myUid(), Process.myPid())) continue;
                    // Do not kill a newly opening UI whose local lifecycle write is still queued.
                    // A closing UI is cleaned by its own coordinator after onStop.
                    if (hasUiImportance(process.importance, process.importanceReasonCode)) continue;
                    try { Process.killProcess(process.pid); requested++; }
                    catch (RuntimeException error) { host.failure("BACKGROUND_RELEASE_SIGNAL", error); }
                }
            } else host.event("BACKGROUND_PROCESS_LIST_UNAVAILABLE");
            host.event("BACKGROUND_RELEASE_REQUESTED reason=" + reason + " count=" + requested);
            // Main/auxiliary coordinators exit LAST, after stopping services and cleaning peers.
            // PhoneService need not exist, and no idle/recording/transfer timer is consulted.
            if (!isCore(host.process) && allowed.getAsBoolean()) {
                host.event("BACKGROUND_SELF_EXIT_REQUESTED");
                Process.killProcess(Process.myPid());
            }
        } catch (RuntimeException error) { host.failure("BACKGROUND_RELEASE", error); }
    }

    static boolean isCore(String name) { return PHONE_PROCESS.equals(name) || DAEMON_PROCESS.equals(name); }
    static boolean hasUiImportance(int importance, int reason) {
        // Foreground services (125) sort ahead of visible UI (200); a <= comparison would
        // incorrectly exempt them. Bound services/providers can also inherit their client's rank.
        return reason == ActivityManager.RunningAppProcessInfo.REASON_UNKNOWN
                && (importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                    || importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE);
    }
    static boolean isHealthProcess(String name) {
        return name != null && (HealthPurificationPolicy.PACKAGE.equals(name)
                || name.startsWith(HealthPurificationPolicy.PACKAGE + ":"));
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

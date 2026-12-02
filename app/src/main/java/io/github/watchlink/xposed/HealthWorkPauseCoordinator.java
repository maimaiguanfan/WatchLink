package io.github.watchlink.xposed;

import android.app.Activity;
import android.app.Application;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.AtomicFile;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;

/** Health-UID private state + NOT_EXPORTED invalidation broadcasts. No WatchLink process or root.
 * Disk/JobScheduler/database operations run exclusively on workers. We cancel only SystemJobService
 * jobs, retain WorkManager's database, and reset its scheduled state on reopening. Components are
 * never disabled, so uninstalling the module cannot leave a disabled Android component behind.
 */
@android.annotation.TargetApi(34)
final class HealthWorkPauseCoordinator implements AutoCloseable, Application.ActivityLifecycleCallbacks {
    static final String JOB_SERVICE = "androidx.work.impl.background.systemjob.SystemJobService";
    private static final String ACTION = "com.huawei.health.watchlink.WORK_PAUSE_CHANGED";
    private final HealthPurificationBridge host;
    private volatile boolean loaded;
    private volatile boolean paused;
    private volatile boolean opened;
    private volatile boolean stopped;
    private boolean registered;
    private final Object journalLock = new Object();
    private volatile boolean deferredJobs;
    private volatile HealthWorkPauseState observed = HealthWorkPauseState.initial();
    private File directory;
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!ACTION.equals(intent.getAction())) return;
            // Same-UID NOT_EXPORTED broadcast: close the fast binding gate on receipt, before
            // queuing filesystem reads. The persisted revision remains the authority.
            int boot = intent.getIntExtra("boot", -1);
            long event = intent.getLongExtra("event", -1);
            synchronized (receiver) {
                HealthWorkPauseState next = observed.change(boot, event, intent.getBooleanExtra("paused", false));
                if (next != observed) {
                    observed = next;
                    paused = next.paused();
                    loaded = true;
                }
            }
            if (host.isDaemon) host.requestNotificationRecovery();
            host.planPauseChanged();
            host.execute(HealthWorkPauseCoordinator.this::refresh);
        }
    };

    HealthWorkPauseCoordinator(HealthPurificationBridge host) { this.host = host; }
    boolean paused() { return host.config.releaseOnTaskRemoved() && (!loaded || paused) && !opened; }
    boolean confirmedPaused() { return loaded && paused(); }

    void install() {
        host.attempt("WORK_JOB_GATE", () -> {
            Class<?> specs = java.lang.reflect.Array.newInstance(host.type("androidx.work.impl.model.WorkSpec"), 0).getClass();
            host.intercept("androidx.work.impl.background.systemjob.SystemJobScheduler", "schedule", void.class,
                    "work.jobs.schedule", chain -> {
                        if (!paused()) return chain.proceed();
                        deferredJobs = true;
                        host.execute(() -> { if (!paused()) refresh(); });
                        return null;
                    }, specs);
            host.intercept(JOB_SERVICE, "onStartJob", boolean.class, "work.jobs.start", chain -> {
                if (!paused()) return chain.proceed();
                // Covers a job already dispatched before cancellation reached JobScheduler.
                deferredJobs = true;
                host.execute(() -> { if (paused()) cancelJobs(); else refresh(); });
                return false;
            }, JobParameters.class);
        });
    }

    void attachActivities() {
        if (host.isMain) host.application.registerActivityLifecycleCallbacks(this);
    }

    void start() {
        if (registered || host.context == null) return;
        directory = host.context.getNoBackupFilesDir();
        host.context.registerReceiver(receiver, new IntentFilter(ACTION), Context.RECEIVER_NOT_EXPORTED);
        registered = true;
        refresh();
    }

    void configure() {
        if (!host.config.releaseOnTaskRemoved() && paused) change(false, SystemClock.elapsedRealtimeNanos());
    }

    /** Called on the task-removal executor, before the one-pass process release. */
    void taskRemoved(long event) {
        opened = false;
        paused = true;
        // start() may still be queued behind startup tasks. Only public worker-side state is needed.
        if (directory == null && host.context != null) directory = host.context.getNoBackupFilesDir();
        change(true, event);
    }

    private void refresh() {
        synchronized (journalLock) { refreshLocked(); }
    }

    private void refreshLocked() {
        if (stopped || directory == null) return;
        try (RandomAccessFile file = new RandomAccessFile(new File(directory, "watchlink-work-pause.lock"), "rw");
             FileLock ignored = file.getChannel().lock()) {
            HealthWorkPauseState state = read();
            observe(state);
            if (paused && !host.config.releaseOnTaskRemoved()) {
                state = state.change(boot(), SystemClock.elapsedRealtimeNanos(), false);
                write(state);
                observe(state);
                broadcast(state);
            }
            if (paused()) {
                host.pauseWorkBindings();
                cancelJobs();
            } else if (!state.paused() && (state.restore() || deferredJobs) && host.isMain) {
                // Activity callbacks open the in-memory gate before their journal write. Do not
                // clear durable recovery intent until that open transition is actually persisted.
                // APK rescheduleEligibleWork cancels only SystemJobService jobs, resets WorkSpec
                // schedule_requested_at and schedules unfinished records; it does not delete tasks.
                boolean success = host.attempt("WORK_JOBS_RESTORE", () -> {
                    Class<?> impl = host.type("androidx.work.impl.WorkManagerImpl");
                    Object manager = impl.getMethod("getInstance", Context.class).invoke(null, host.context);
                    host.method("androidx.work.impl.WorkManagerImpl", "rescheduleEligibleWork", void.class).invoke(manager);
                });
                if (success) { deferredJobs = false; write(state.restored()); host.event("WORK_JOBS_RESTORED"); }
            }
        } catch (Exception error) {
            // Fail open if the journal cannot be read; do not permanently break normal WorkManager.
            loaded = true;
            host.failure("WORK_PAUSE_STATE", error);
        }
        if (!paused()) host.resumePurificationWork();
        host.planPauseChanged();
    }

    private void change(boolean close, long event) {
        synchronized (journalLock) { changeLocked(close, event); }
    }

    private void changeLocked(boolean close, long event) {
        if (stopped || directory == null) return;
        HealthWorkPauseState changed = null;
        try (RandomAccessFile file = new RandomAccessFile(new File(directory, "watchlink-work-pause.lock"), "rw");
             FileLock ignored = file.getChannel().lock()) {
            HealthWorkPauseState previous = read();
            HealthWorkPauseState next = previous.change(boot(), event, close);
            write(next);
            observe(next);
            changed = next;
            if (close && next.paused()) {
                host.pauseWorkBindings();
                cancelJobs();
            }
        } catch (Exception error) { host.failure("WORK_PAUSE_WRITE", error); }
        if (changed != null) broadcast(changed);
        host.planPauseChanged();
        host.execute(this::refresh);
        host.event(close ? "WORK_PAUSE_REQUESTED" : "WORK_RESUME_REQUESTED");
    }

    private int boot() { return Settings.Global.getInt(host.context.getContentResolver(), Settings.Global.BOOT_COUNT, 0); }
    private AtomicFile journal() { return new AtomicFile(new File(directory, "watchlink-work-pause-v1")); }
    private HealthWorkPauseState read() throws java.io.IOException {
        try (DataInputStream input = new DataInputStream(journal().openRead())) {
            if (input.readInt() != 1) throw new java.io.IOException("Unknown journal version");
            return new HealthWorkPauseState(input.readInt(), input.readLong(), input.readBoolean(), input.readBoolean());
        } catch (FileNotFoundException ignored) { return HealthWorkPauseState.initial(); }
    }
    private void write(HealthWorkPauseState state) throws java.io.IOException {
        AtomicFile file = journal();
        java.io.FileOutputStream stream = file.startWrite();
        try {
            DataOutputStream output = new DataOutputStream(stream);
            output.writeInt(1); output.writeInt(state.boot()); output.writeLong(state.event());
            output.writeBoolean(state.paused()); output.writeBoolean(state.restore()); output.flush();
            file.finishWrite(stream);
        } catch (java.io.IOException error) { file.failWrite(stream); throw error; }
    }
    private void observe(HealthWorkPauseState state) {
        synchronized (receiver) {
            observed = state;
            paused = state.paused();
            loaded = true;
        }
    }
    private void broadcast(HealthWorkPauseState state) {
        host.context.sendBroadcast(new Intent(ACTION).setPackage(HealthPurificationPolicy.PACKAGE)
                .putExtra("boot", state.boot()).putExtra("event", state.event()).putExtra("paused", state.paused()));
    }
    private void cancelJobs() {
        try {
            JobScheduler scheduler = host.context.getSystemService(JobScheduler.class);
            if (scheduler == null) return;
            ComponentName service = new ComponentName(HealthPurificationPolicy.PACKAGE, JOB_SERVICE);
            for (var job : scheduler.getAllPendingJobs()) if (service.equals(job.getService())) scheduler.cancel(job.getId());
        } catch (RuntimeException error) { host.failure("WORK_JOBS_CANCEL", error); }
    }

    @Override public void onActivityPreCreated(Activity activity, Bundle state) { open(); }
    @Override public void onActivityResumed(Activity activity) {
        host.requestNotificationRecovery();
        open();
    }
    private void open() {
        if (stopped || opened || !host.config.releaseOnTaskRemoved() && !paused) return;
        opened = true;
        long event = SystemClock.elapsedRealtimeNanos();
        host.execute(() -> change(false, event));
    }
    @Override public void onActivityCreated(Activity activity, Bundle state) {}
    @Override public void onActivityStarted(Activity activity) {}
    @Override public void onActivityPaused(Activity activity) {}
    @Override public void onActivityStopped(Activity activity) { opened = false; }
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    @Override public void onActivityDestroyed(Activity activity) {}
    @Override public void close() {
        stopped = true;
        if (registered) try { host.context.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
        if (host.isMain && host.application != null) host.application.unregisterActivityLifecycleCallbacks(this);
    }
}

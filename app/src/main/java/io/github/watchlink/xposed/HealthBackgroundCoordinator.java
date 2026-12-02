package io.github.watchlink.xposed;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.app.ApplicationStartInfo;
import android.app.Service;
import android.content.Intent;
import android.content.IntentSender;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledFuture;

/** Public Android lifecycle/startup evidence; never infers background from an empty activity list.
 * Runs inside Health only. Cached-process fallback does not require OEM startup-history support.
 */
final class HealthBackgroundCoordinator implements AutoCloseable, Application.ActivityLifecycleCallbacks {
    private final HealthPurificationBridge host;
    private final HealthBackgroundState state = new HealthBackgroundState();
    private volatile boolean closed;
    private boolean attached;
    private int startupAttempts;
    private int handoffAttempts;
    private boolean startupRetryPending;
    private boolean handoffPending;
    private volatile boolean backgroundStart;
    private boolean previouslyEnabled;
    private boolean classifyInitialLaunch = true;
    private ScheduledFuture<?> idleCheck;
    private volatile String drainStatus;

    HealthBackgroundCoordinator(HealthPurificationBridge host) { this.host = host; }
    boolean foreground() { return state.foreground(); }
    // Called on cleanup workers: recheck cold-start work immediately before destructive actions.
    boolean accepts(long token) {
        return !closed && state.accepts(token) && (!host.isMain || !state.coldSession() || coldWorkFinished());
    }
    void existingProcess() { classifyInitialLaunch = false; }

    void install() {
        if (host.isMain) installServiceCompletion();
        // Android Activity, boot defining loader, public overloads; no OEM signature assumptions.
        host.attempt("BACKGROUND_EXTERNAL_ACTIVITY", () -> {
            Method method = Activity.class.getDeclaredMethod("startActivityForResult", Intent.class, int.class, Bundle.class);
            host.add(method, "background.external_activity", chain -> {
                Activity activity = (Activity) chain.getThisObject();
                Intent intent = (Intent) chain.getArg(0);
                boolean internal = intent != null && (HealthPurificationPolicy.PACKAGE.equals(intent.getPackage())
                        || intent.getComponent() != null && HealthPurificationPolicy.PACKAGE.equals(intent.getComponent().getPackageName()));
                boolean tracked = !internal && enabled() && state.external(activity);
                try { return chain.proceed(); }
                catch (Throwable error) { if (tracked) state.cancelExternal(activity); throw error; }
            }, true);
        });
        host.attempt("BACKGROUND_EXTERNAL_SENDER", () -> {
            Method method = Activity.class.getDeclaredMethod("startIntentSenderForResult", IntentSender.class,
                    int.class, Intent.class, int.class, int.class, int.class, Bundle.class);
            host.add(method, "background.external_sender", chain -> {
                Activity activity = (Activity) chain.getThisObject();
                boolean tracked = enabled() && state.external(activity);
                try { return chain.proceed(); }
                catch (Throwable error) { if (tracked) state.cancelExternal(activity); throw error; }
            }, true);
        });
    }

    private void installServiceCompletion() {
        // Public final Service methods, boot defining loader; covers native stopSelf call sites
        // without guessing or hooking every Health service implementation.
        for (String name : new String[]{"stopSelf", "stopSelfResult"}) {
            for (Method method : Service.class.getDeclaredMethods()) {
                if (!method.getName().equals(name) || !java.lang.reflect.Modifier.isPublic(method.getModifiers())) continue;
                host.attempt("BACKGROUND_SERVICE_COMPLETION", () -> host.add(method,
                        "background." + name + "." + method.getParameterCount(), chain -> {
                            Object result = chain.proceed();
                            if (enabled() && ((Service) chain.getThisObject()).getApplication() == host.application
                                    && !Boolean.FALSE.equals(result)) workFinished();
                            return result;
                        }, true));
            }
        }
    }

    void workFinished() {
        // Leave stopSelf/onDestroy's stack before observing AMS; a short periodic recheck covers
        // the asynchronous service teardown and also broadcasts/providers with no stop callback.
        host.main.postAtTime(() -> host.execute(this::checkIdle), this, SystemClock.uptimeMillis());
    }

    private boolean coldWorkFinished() {
        try {
            ActivityManager.RunningAppProcessInfo own = new ActivityManager.RunningAppProcessInfo();
            ActivityManager.getMyMemoryState(own);
            if (own.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED) {
                reportDrain("importance_" + own.importance);
                return false;
            }
            ActivityManager manager = host.context.getSystemService(ActivityManager.class);
            var services = manager == null ? null : manager.getRunningServices(128);
            if (services == null || services.size() >= 128) { reportDrain("services_unknown"); return false; }
            for (var service : services) if (service.pid == Process.myPid()
                    && (service.started || service.foreground || service.clientCount > 0)) {
                reportDrain("active_service");
                return false;
            }
            reportDrain("idle");
            return true;
        } catch (RuntimeException error) {
            reportDrain("query_failed"); host.failure("BACKGROUND_IDLE_QUERY", error); return false;
        }
    }

    private void reportDrain(String status) {
        if (status.equals(drainStatus)) return;
        drainStatus = status;
        host.event("BACKGROUND_DRAIN state=" + status);
    }

    private void checkIdle() {
        if (!enabled() || !host.isMain || !state.canConfirmCached()) return;
        // Hot reload may have missed an external authorization launch; require a fresh lifecycle
        // event in that case. A genuinely new process has complete observation from Application.
        if (!classifyInitialLaunch && state.coldSession()) return;
        long revision = state.revision();
        if (!coldWorkFinished()) { host.hit("background_wait_native_work"); return; }
        long sampled = SystemClock.uptimeMillis();
        host.main.postAtTime(() -> {
            if (!enabled() || SystemClock.uptimeMillis() - sampled > 2_000L || !state.confirmCached(revision)) return;
            host.foregroundLeft(); // Clear an old metadata-only foreground lease, too.
            if (state.coldSession()) backgroundStart = true;
            host.hit("background_idle_confirmed");
            host.execute(this::evaluate);
        }, this, SystemClock.uptimeMillis());
    }

    void attach() {
        if (attached || host.application == null) return;
        attached = true;
        host.application.registerActivityLifecycleCallbacks(this);
    }

    /** Worker, before loading an old paused journal can act on a new foreground launch. */
    void classifyStartup() {
        if (closed || !classifyInitialLaunch || startupRetryPending || !enabled()
                || state.backgroundToken() >= 0 || foreground()) return;
        if (Build.VERSION.SDK_INT >= 36) {
            try {
                ActivityManager manager = host.context.getSystemService(ActivityManager.class);
                for (ApplicationStartInfo info : manager.getHistoricalProcessStartReasons(32)) {
                    if (info.getPid() != Process.myPid() || !host.process.equals(info.getProcessName())) continue;
                    Long fork = info.getStartupTimestamps().get(ApplicationStartInfo.START_TIMESTAMP_FORK);
                    // PID/name alone can match a recycled PID from an older launch.
                    if (fork == null || Math.abs(fork / 1_000_000L - Process.getStartUptimeMillis()) > 10_000L) continue;
                    int component = info.getStartComponent();
                    if (component == ApplicationStartInfo.START_COMPONENT_ACTIVITY) {
                        synchronized (state) {
                            if (state.classify(true)) {
                                host.foregroundOpened();
                                host.event("BACKGROUND_START_CLASSIFIED activity=true");
                            }
                        }
                        return;
                    }
                    if (component == ApplicationStartInfo.START_COMPONENT_SERVICE
                            || component == ApplicationStartInfo.START_COMPONENT_BROADCAST
                            || component == ApplicationStartInfo.START_COMPONENT_CONTENT_PROVIDER) {
                        synchronized (state) {
                            if (state.classify(false)) {
                                backgroundStart = true;
                                host.event("BACKGROUND_START_CLASSIFIED activity=false");
                            }
                        }
                        return;
                    }
                }
            } catch (RuntimeException error) { host.failure("BACKGROUND_START_QUERY", error); }
        }
        // Retry only unavailable startup metadata; no timeout ever turns UNKNOWN into BACKGROUND.
        if (++startupAttempts <= 3 && Build.VERSION.SDK_INT >= 36) {
            startupRetryPending = true;
            host.worker.schedule(() -> { startupRetryPending = false; classifyStartup(); evaluate(); },
                    startupAttempts * 250L, TimeUnit.MILLISECONDS);
        } else host.hit("background_start_unknown");
    }

    void configure() {
        boolean on = enabled();
        if (on && host.isMain && idleCheck == null) {
            idleCheck = host.worker.scheduleWithFixedDelay(this::checkIdle, 0, 5_000L, TimeUnit.MILLISECONDS);
        } else if (!on && idleCheck != null) { idleCheck.cancel(false); idleCheck = null; }
        if (on != previouslyEnabled) state.settingsChanged();
        if (on && !previouslyEnabled) {
            classifyStartup();
            synchronized (state) { if (foreground()) host.foregroundOpened(); }
            evaluate();
        }
        previouslyEnabled = on;
    }

    private boolean enabled() { return !closed && host.active(() -> host.config.releaseOnTaskRemoved()); }

    /** Worker. Runs after native Application.onCreate, and after the lifecycle stack has returned. */
    void evaluate() {
        long token = state.backgroundToken();
        if (!enabled() || token < 0 || host.hasOtherForegroundOwner()) return;
        if (host.isMain && state.coldSession() && !coldWorkFinished()) {
            host.hit("background_wait_native_work");
            return;
        }
        // The main process owns its native cold-start handoff. Auxiliary/core processes must
        // not race it and kill it while it is still bringing up the two communication processes.
        if (backgroundStart && !host.isMain && mainProcessPresent()) return;
        if (backgroundStart && host.isMain && !coreProcessesPresent()) {
            // Only a cold BACKGROUND launch gets bounded native initialization handoff retries.
            // A real user exit or swipe does not wait for PhoneService to exist.
            if (handoffPending) return;
            if (handoffAttempts < 4) {
                handoffPending = true;
                host.worker.schedule(() -> { handoffPending = false; evaluate(); },
                        250L << handoffAttempts++, TimeUnit.MILLISECONDS);
                return;
            }
            host.hit("background_core_handoff_incomplete");
        }
        if (accepts(token)) host.releaseBackground(token);
    }

    private boolean coreProcessesPresent() {
        try {
            var manager = host.context.getSystemService(ActivityManager.class);
            var processes = manager == null ? null : manager.getRunningAppProcesses();
            boolean phone = false, daemon = false;
            if (processes != null) for (var process : processes) {
                if (process.uid != Process.myUid()) continue;
                phone |= HealthTaskRemovalRelease.PHONE_PROCESS.equals(process.processName);
                daemon |= HealthTaskRemovalRelease.DAEMON_PROCESS.equals(process.processName);
            }
            return phone && daemon;
        } catch (RuntimeException error) { return false; }
    }

    private boolean mainProcessPresent() {
        try {
            var manager = host.context.getSystemService(ActivityManager.class);
            var processes = manager == null ? null : manager.getRunningAppProcesses();
            if (processes == null) return true;
            for (var process : processes) if (process.uid == Process.myUid()
                    && HealthPurificationPolicy.PACKAGE.equals(process.processName)) return true;
            return false;
        } catch (RuntimeException error) { return true; }
    }

    private void later() {
        host.main.postAtTime(() -> host.execute(this::evaluate), this, SystemClock.uptimeMillis());
    }
    @Override public void onActivityPreCreated(Activity activity, Bundle saved) {
        state.created(activity);
        host.foregroundOpened();
    }
    @Override public void onActivityStarted(Activity activity) {
        state.started(activity);
        host.foregroundOpened();
    }
    @Override public void onActivityResumed(Activity activity) {
        state.resumed(activity);
        host.foregroundOpened();
        host.requestNotificationRecovery();
    }
    @Override public void onActivityStopped(Activity activity) {
        state.stopped(activity, activity.isChangingConfigurations());
        backgroundStart = false;
        if (!foreground()) host.foregroundLeft();
        later();
    }
    @Override public void onActivityDestroyed(Activity activity) {
        state.destroyed(activity);
        if (!foreground()) host.foregroundLeft();
        later();
    }
    @Override public void onActivityCreated(Activity activity, Bundle saved) { }
    @Override public void onActivityPaused(Activity activity) { }
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle out) { }
    @Override public void close() {
        closed = true;
        if (idleCheck != null) idleCheck.cancel(false);
        host.main.removeCallbacksAndMessages(this);
        if (attached && host.application != null) host.application.unregisterActivityLifecycleCallbacks(this);
    }
}

package io.github.watchlink.xposed;

import android.app.NotificationManager;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Health 17.0.10.330 classes.dex, defining host loader, :DaemonService only.
 * Replace the missing recovery opportunity while aggressive mode pauses WorkManager. Never enqueue
 * work, start a service, toggle a component, change notification access or pretend a request succeeded.
 * Public platform queries and rebind calls run on the existing worker, outside hook callbacks.
 */
@androidx.annotation.RequiresApi(34)
final class HealthNotificationRecovery implements AutoCloseable {
    static final String LISTENER = "com.huawei.bone.ui.setting.NotificationPushListener";
    static final String ACTION = "com.huawei.health.watchlink.CHECK_NOTIFICATION_LISTENER";
    private final HealthPurificationBridge host;
    private final HealthNotificationRecoveryState state = new HealthNotificationRecoveryState();
    private final ComponentName component = new ComponentName(HealthPurificationPolicy.PACKAGE, LISTENER);
    private volatile boolean closed;
    private volatile ScheduledFuture<?> pending;
    private boolean receiverRegistered;
    private boolean observerRegistered;
    private boolean started;
    private boolean previouslyAbsent;
    private final java.util.concurrent.atomic.AtomicLong lifecycle = new java.util.concurrent.atomic.AtomicLong();
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (ACTION.equals(intent.getAction())) request();
        }
    };
    private final ContentObserver accessObserver;

    HealthNotificationRecovery(HealthPurificationBridge host) {
        this.host = host;
        accessObserver = new ContentObserver(host.main) {
            @Override public void onChange(boolean selfChange) { request(); }
        };
    }
    private boolean enabled() {
        return !closed && host.active(() -> host.config.releaseMain() || host.config.releaseOnTaskRemoved());
    }

    void install() {
        if (!host.isDaemon) return;
        host.attempt("NOTIFICATION_RECOVERY_HOOKS", () -> {
            // Resolve every declaration before installing any hook. No OEM-name fallback.
            var create = host.method(LISTENER, "onCreate", void.class);
            var connect = host.method(LISTENER, "onListenerConnected", void.class);
            var disconnect = host.method(LISTENER, "onListenerDisconnected", void.class);
            var destroy = host.method(LISTENER, "onDestroy", void.class);
            host.add(create, "notification.recovery.create", chain -> {
                Object result = chain.proceed();
                Object instance = chain.getThisObject();
                lifecycle.incrementAndGet();
                host.execute(() -> { state.created(instance); check(); });
                return result;
            }, true);
            host.add(connect, "notification.recovery.connected", chain -> {
                Object result = chain.proceed();
                Object instance = chain.getThisObject();
                lifecycle.incrementAndGet();
                host.execute(() -> {
                    if (!closed && state.connected(instance)) {
                        cancelPending();
                        if (enabled()) host.event("NOTIFICATION_LISTENER_CONNECTED");
                    }
                });
                return result;
            }, true);
            host.add(disconnect, "notification.recovery.disconnected", chain -> {
                Object instance = chain.getThisObject();
                lifecycle.incrementAndGet();
                host.execute(() -> { if (state.disconnected(instance, false)) check(); });
                return chain.proceed();
            }, true);
            host.add(destroy, "notification.recovery.destroy", chain -> {
                try { return chain.proceed(); }
                finally {
                    Object instance = chain.getThisObject();
                    lifecycle.incrementAndGet();
                    host.execute(() -> { if (state.disconnected(instance, true)) check(); });
                }
            }, true);
        });
    }

    /** Worker-side registration; retries still work while HealthWorkPauseCoordinator is paused. */
    synchronized void start() {
        if (closed || started || !host.isDaemon || !host.compatible) return;
        started = true;
        configure();
    }

    synchronized void configure() {
        if (closed || !started) return;
        if (!enabled()) {
            state.stop();
            cancelPending();
            unregister();
            return;
        }
        if (receiverRegistered && observerRegistered) return;
        register();
        check();
    }

    private void register() {
        if (!receiverRegistered) host.attempt("NOTIFICATION_RECOVERY_RECEIVER", () -> {
            host.context.registerReceiver(receiver, new IntentFilter(ACTION), Context.RECEIVER_NOT_EXPORTED);
            receiverRegistered = true;
        });
        if (!observerRegistered) host.attempt("NOTIFICATION_RECOVERY_OBSERVER", () -> {
            // Observe invalidation only. Never read or log the list of other authorized apps.
            host.context.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor("enabled_notification_listeners"), false, accessObserver);
            observerRegistered = true;
        });
    }

    void request() { if (enabled()) host.execute(this::check); }

    private void check() {
        if (!started || !enabled()) return;
        if (!authorized()) { state.unauthorized(); cancelPending(); return; }
        long token = state.begin(SystemClock.elapsedRealtime());
        if (token < 0) return; // Coalesce events; they cannot reset or extend an active budget.
        cancelPending();
        previouslyAbsent = false;
        // Brief grace for normal startup binding, separate from the immediate swipe-away cleanup.
        schedule(token, 1_000);
    }
    private boolean authorized() {
        try {
            NotificationManager manager = host.context.getSystemService(NotificationManager.class);
            if (manager == null || !manager.isNotificationListenerAccessGranted(component)) return false;
            PackageManager packages = host.context.getPackageManager();
            int setting = packages.getComponentEnabledSetting(component);
            return setting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    || setting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                    && packages.getServiceInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS).enabled;
        } catch (RuntimeException | PackageManager.NameNotFoundException error) {
            host.failure("NOTIFICATION_RECOVERY_ACCESS", error);
            return false;
        }
    }
    private void schedule(long token, long delay) {
        if (!enabled() || !state.current(token)) return;
        pending = host.worker.schedule(() -> attempt(token), delay, TimeUnit.MILLISECONDS);
    }
    private void attempt(long token) {
        if (!enabled() || !state.current(token)) return;
        pending = null;
        // Recheck both permission and component state before every attempt, including after revocation.
        if (!authorized()) { state.unauthorized(); return; }
        if (!state.claim(token)) {
            if (state.exhausted(token, SystemClock.elapsedRealtime()))
                host.event("NOTIFICATION_RECOVERY_UNCONFIRMED attempts=" + state.attempts());
            return;
        }
        long observedLifecycle = lifecycle.get();
        boolean absent = serviceAbsent();
        try {
            boolean reset = lifecycle.get() == observedLifecycle && state.claimReset(token, absent && previouslyAbsent);
            if (reset) {
                // AOSP ignores a rebind if its internal enabled state is unchanged. Only reset an
                // absent listener, once, after two failed attempts; never disable the PM component.
                // Pair in finally so an exception cannot leave a deliberate unbind unrepaired.
                try { NotificationListenerService.requestUnbind(component); }
                finally { NotificationListenerService.requestRebind(component); }
                host.event("NOTIFICATION_BINDING_RESET_REQUESTED");
            } else {
                NotificationListenerService.requestRebind(component);
            }
            host.event("NOTIFICATION_REBIND_REQUESTED attempt=" + state.attempts());
        } catch (RuntimeException error) { host.failure("NOTIFICATION_REBIND", error); }
        previouslyAbsent = absent;
        // Request acceptance isn't proof of connection. A real onListenerConnected cancels this.
        schedule(token, state.nextDelay());
    }
    @SuppressWarnings("deprecation") // Android still exposes the caller's own services.
    private boolean serviceAbsent() {
        try {
            ActivityManager manager = host.context.getSystemService(ActivityManager.class);
            var services = manager == null ? null : manager.getRunningServices(Integer.MAX_VALUE);
            if (services == null || services.isEmpty()) return false; // Unknown is not absence.
            for (var service : services) if (component.equals(service.service)) return false;
            // Health itself treats a 30-entry snapshot as potentially truncated. Retain that
            // conservative boundary even though we requested all of this UID's services.
            return services.size() < 30;
        } catch (RuntimeException error) {
            host.failure("NOTIFICATION_RECOVERY_SERVICE_QUERY", error);
            return false;
        }
    }
    private void cancelPending() {
        ScheduledFuture<?> task = pending;
        pending = null;
        if (task != null) task.cancel(false);
    }
    private void unregister() {
        if (receiverRegistered) try { host.context.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
        receiverRegistered = false;
        if (observerRegistered) try { host.context.getContentResolver().unregisterContentObserver(accessObserver); }
        catch (RuntimeException ignored) {}
        observerRegistered = false;
    }
    @Override public synchronized void close() {
        closed = true;
        cancelPending();
        unregister();
    }
}

package io.github.watchlink.xposed;

import android.app.Notification;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import androidx.annotation.RequiresApi;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.notify.NotificationRemovalLedger;
import io.github.watchlink.notify.NotificationDeleteFrame;
import io.github.watchlink.notify.NotificationRemovalLedger.Identity;
import io.github.watchlink.validation.DailyAlarmWire;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Native 2/6 deletion fallback, entirely inside Health's retained PhoneService/DaemonService. */
@RequiresApi(34)
final class HealthNotificationRemovalBridge implements AutoCloseable {
    private static final String HEALTH = "com.huawei.health";
    private static final String EVENT = BuildConfig.APPLICATION_ID + ".NOTIFICATION_REMOVAL_EVENT";
    private static final long FRESH_MS = 15_000;
    private final Context app;
    private final HostSettings settings;
    private final ScheduledExecutorService worker;
    private final HealthCooperativeReadiness readiness;
    private final HealthDisconnectNotificationBridge transport;
    private final NotificationRemovalLedger ledger = new NotificationRemovalLedger();
    private record Command(Identity identity, String target, boolean delete, int type, long sourceGeneration) {
        Command(Identity identity, String target, boolean delete, int type) { this(identity, target, delete, type, 0); }
    }
    private final Map<Object, Command> commands = new IdentityHashMap<>();
    private final ThreadLocal<Command> fallback = new ThreadLocal<>();
    private BroadcastReceiver receiver;
    private ScheduledFuture<?> poll;
    private Method factory, deleteCommand, deleteIdentity, send, dataContent;
    private volatile boolean installed;
    private volatile String device, target;
    private volatile long refreshed;
    private long epoch, sourceSession;
    private volatile long acceptEventsAfter;

    HealthNotificationRemovalBridge(Context app, HostSettings settings, ScheduledExecutorService worker,
                                    HealthCooperativeReadiness readiness, HealthDisconnectNotificationBridge transport) {
        this.app = app; this.settings = settings; this.worker = worker;
        this.readiness = readiness; this.transport = transport;
    }

    void install(AlarmObserverInstaller installer, HealthSymbolResolver.Symbols symbols) {
        // Evidence: Health 17.0.10.330 (1700010330), APK fingerprint in local RE notes.
        // Do not reuse these obfuscated signatures on unverified host versions.
        if (!HealthWechatTakeover.supported(app) || symbols == null || readiness == null
                || !"ocp".equals(symbols.notifySendDataClass())) {
            ProbeLog.info("HEALTH_NOTIFY_REMOVAL_UNAVAILABLE source=PHONE reason=HOST_VERSION");
            return;
        }
        try {
            Class<?> owner = installer.target(symbols.notifySendDataClass());
            Class<?> command = installer.target("com.huawei.datatype.DeviceCommand");
            factory = installer.staticMethod(owner, "b", owner, Context.class);
            dataContent = installer.method(command, "getDataContent", byte[].class, false);
            deleteCommand = installer.method(owner, "e", command, false, int.class);
            deleteIdentity = installer.method(owner, "b", command, false, Bundle.class, command);
            send = installer.method(owner, "b", boolean.class, false, command, int.class);
            Method post = installer.method(owner, "c", command, false, Bundle.class, int.class, command);
            installer.intercept("health.notify.removal.post", post, chain -> {
                Object result = chain.proceed();
                String current = freshTarget();
                if (current != null && chain.getArg(0) instanceof Bundle bundle) {
                    Identity identity = identity(bundle, (Integer) chain.getArg(1));
                    if (identity != null) {
                        // Phone's native encoder can beat the Daemon broadcast. Invalidate old deletion
                        // leases before the new command is sent, while retaining the last real delivery.
                        ledger.source(identity.key(), identity.id(), identity.postTime(), false, now());
                        remember(result, new Command(identity, current, false, identity.type()));
                    }
                }
                return result;
            });
            installer.intercept("health.notify.removal.delete_type", deleteCommand, chain -> {
                Object result = chain.proceed();
                String current = freshTarget();
                if (current != null) remember(result, new Command(null, current, true, (Integer) chain.getArg(0)));
                return result;
            });
            installer.intercept("health.notify.removal.delete_identity", deleteIdentity, chain -> {
                Command old = take(chain.getArg(1));
                Object result = chain.proceed();
                if (old != null && chain.getArg(0) instanceof Bundle b) {
                    Identity identity = ledger.nativeIdentity(b.getString("data_extra_noty_key"),
                            b.getString("packagename", ""), b.getInt("data_noty_id"), old.type(), old.target());
                    if (identity != null) remember(result, new Command(identity, old.target(), true, old.type()));
                }
                return result;
            });
            installer.intercept("health.notify.removal.send", send, chain -> {
                Command tracked = take(chain.getArg(0));
                Command requested = fallback.get();
                if (requested != null && (!Objects.equals(requested.target(), freshTarget())
                        || !ledger.canDelete(requested.identity(), requested.sourceGeneration(), requested.target(), now()))) return false;
                if (tracked != null && !tracked.delete() && enabled()
                        && ledger.removed(tracked.identity().key(), tracked.identity().postTime())) return false;
                Object result = chain.proceed();
                if (Boolean.TRUE.equals(result) && tracked != null && tracked.identity() != null
                        && Objects.equals(tracked.target(), freshTarget())) {
                    if (tracked.delete()) {
                        // ocp returns true immediately after void sendDeviceData; this is not an ACK.
                        if (requested == null) execute(() -> ProbeLog.info("HEALTH_NOTIFY_REMOVAL_NATIVE_SUBMITTED source=PHONE"));
                    } else {
                        ledger.submitted(tracked.identity(), tracked.target(), now());
                        long removedGeneration = ledger.removedGeneration(tracked.identity().key());
                        if (removedGeneration > 0) {
                            // The source may be updated/removed while the original native send is in progress.
                            execute(() -> remove(tracked.identity().key(), removedGeneration, tracked.target()));
                        }
                    }
                }
                return result;
            });
            // Prevent inlining from bypassing the encoder/send observation on warmed host code.
            installer.deoptimize(post);
            installer.deoptimize(deleteIdentity);
            Class<?> integrated = installer.target("com.huawei.hwdevice.phoneprocess.receiver.IntegratedServicesReceiver");
            installer.deoptimize(installer.method(integrated, "a", void.class, true, Bundle.class, boolean.class, boolean.class));
            installer.deoptimize(installer.method(integrated, "c", void.class, true, java.util.List.class, Intent.class));
            receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (!enabled() || intent == null || !EVENT.equals(intent.getAction())
                            || getSentFromUid() != Process.myUid() || !HEALTH.equals(getSentFromPackage())) return;
                    long elapsed = intent.getLongExtra("elapsed", -1);
                    if (elapsed < 0 || now() < elapsed || now() - elapsed >= FRESH_MS) return;
                    Intent copy = new Intent(intent);
                    execute(() -> source(copy));
                }
            };
            app.registerReceiver(receiver, new IntentFilter(EVENT), Context.RECEIVER_NOT_EXPORTED);
            transport.setRemovalGuard(this::allowBundle);
            transport.setRemovalConnectionObserver(this::onConnectionChanged);
            installed = true;
            settings.onNotifyRemovalSyncChanged(value -> {
                // Invalidate synchronously; queued callbacks must not survive a disable/re-enable.
                invalidate();
                execute(this::configure);
            });
            execute(this::configure);
            ProbeLog.info("HEALTH_NOTIFY_REMOVAL_READY source=PHONE");
        } catch (ReflectiveOperationException | RuntimeException err) {
            close();
            ProbeLog.failure("HEALTH_NOTIFY_REMOVAL_UNAVAILABLE", err);
        }
    }

    private boolean enabled() { return installed && settings.isNotifyRemovalSyncEnabled(); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private String freshTarget() {
        return enabled() && now() - refreshed < FRESH_MS && transport.isWatchConnected() ? target : null;
    }
    private synchronized void remember(Object key, Command value) {
        if (key == null) return;
        if (commands.size() >= 128) commands.clear();
        commands.put(key, value);
    }
    private synchronized Command take(Object key) { return commands.remove(key); }
    private synchronized void invalidate() {
        target = null; device = null; refreshed = 0;
        ledger.clear(); commands.clear(); epoch++; acceptEventsAfter = now();
    }
    private synchronized void disconnect() {
        target = null; device = null; refreshed = 0;
        ledger.target(null); commands.clear(); epoch++;
    }
    void onConnectionChanged(boolean connected) {
        if (!connected) disconnect();
        else execute(this::refresh);
    }
    private void configure() {
        synchronized (this) {
            if (poll != null) { poll.cancel(false); poll = null; }
        }
        if (!enabled()) return;
        refresh();
        synchronized (this) {
            if (enabled()) poll = worker.scheduleWithFixedDelay(this::refresh, 5, 5, TimeUnit.SECONDS);
        }
    }
    private void refresh() {
        long before;
        synchronized (this) { before = epoch; }
        if (!enabled() || !transport.isWatchConnected()) { disconnect(); return; }
        // Do not hold the hook-side command-map lock while consulting the native catalog.
        String next = readiness.notificationRemovalTarget();
        synchronized (this) {
            if (before != epoch || !enabled()) return;
            if (next == null || !transport.isWatchConnected()) { disconnect(); return; }
            if (!next.equals(device)) {
                device = next;
                target = next + ':' + (++epoch);
                ledger.target(target);
            }
            refreshed = now();
        }
    }
    private boolean allowBundle(Bundle bundle) {
        return !enabled() || !ledger.removed(bundle.getString("data_extra_noty_key"),
                bundle.getLong("data_extra_noty_posttime", 0));
    }
    private void source(Intent intent) {
        if (!enabled() || intent.getLongExtra("elapsed", 0) < acceptEventsAfter
                || now() - intent.getLongExtra("elapsed", 0) >= FRESH_MS) return;
        long session = intent.getLongExtra("session", 0);
        if (session <= 0 || session < sourceSession) return;
        if (sourceSession != 0 && session != sourceSession) { invalidate(); refresh(); }
        sourceSession = session;
        String key = intent.getStringExtra("key");
        long postTime = intent.getLongExtra("post", 0);
        boolean removed = intent.getBooleanExtra("removed", false);
        if (!ledger.source(key, intent.getIntExtra("id", 0), postTime, removed, now()) || !removed) return;
        transport.cancelStaged(key, postTime);
        String current = freshTarget();
        if (current == null) {
            ProbeLog.info("HEALTH_NOTIFY_REMOVAL_SKIPPED source=PHONE reason=NO_FRESH_TARGET");
            return; // Never queue remote deletion across reconnects.
        }
        if (ledger.pending(key, postTime, current, now()).isEmpty()) {
            ProbeLog.info("HEALTH_NOTIFY_REMOVAL_SKIPPED source=PHONE reason=NO_DELIVERY_RECORD");
        }
        // Native submission alone does not confirm deletion; perform a precise bounded fallback.
        worker.schedule(() -> remove(key, postTime, current), 200, TimeUnit.MILLISECONDS);
    }
    private void remove(String key, long postTime, String expectedTarget) {
        if (!enabled()) return;
        refresh(); // Native catalog query stays on the worker, never in a hook callback.
        if (!expectedTarget.equals(freshTarget())) return;
        boolean attempted = false;
        for (Identity identity : ledger.pending(key, postTime, expectedTarget, now())) {
            if (!ledger.beginAttempt(identity, postTime, expectedTarget, now())) continue;
            attempted = true;
            try {
                Object sender = factory.invoke(null, app);
                Bundle bundle = new Bundle();
                bundle.putString("packagename", identity.pkg());
                bundle.putString("data_extra_noty_key", identity.key());
                bundle.putInt("data_noty_id", identity.id());
                bundle.putString("data_channel_id", identity.channel());
                bundle.putString("data_category", identity.category());
                fallback.set(new Command(identity, expectedTarget, true, identity.type(), postTime));
                Object command = deleteCommand.invoke(sender, identity.type());
                command = deleteIdentity.invoke(sender, bundle, command);
                if (!ledger.canDelete(identity, postTime, expectedTarget, now())) continue;
                if (command == null || !NotificationDeleteFrame.hasIdentity(
                        (byte[]) dataContent.invoke(command), identity.type())) {
                    ProbeLog.info("HEALTH_NOTIFY_REMOVAL_UNAVAILABLE source=PHONE reason=MISSING_ID");
                    continue;
                }
                if (Boolean.TRUE.equals(send.invoke(sender, command, 2))) {
                    ProbeLog.info("HEALTH_NOTIFY_REMOVAL_SUBMITTED source=PHONE");
                } else ProbeLog.info("HEALTH_NOTIFY_REMOVAL_FAILED source=PHONE");
            } catch (ReflectiveOperationException | RuntimeException err) {
                ProbeLog.failure("HEALTH_NOTIFY_REMOVAL_FAILED", err);
            } finally { fallback.remove(); }
        }
        if (attempted && enabled()) {
            // Idempotent key/ID deletion, revalidated against the latest source generation and connection.
            worker.schedule(() -> remove(key, postTime, expectedTarget), 1_000, TimeUnit.MILLISECONDS);
        }
    }
    private static Identity identity(Bundle b, int type) {
        String key = b.getString("data_extra_noty_key", "");
        String pkg = b.getString("packagename", "");
        String category = b.getString("data_category", "");
        long post = b.getLong("data_extra_noty_posttime", 0);
        if (key.isEmpty() || key.length() > 1024 || key.startsWith("watchlink:") || pkg.isEmpty()
                || post <= 0 || !b.containsKey("data_noty_id") || type <= 0 || type >= 128
                || b.getBoolean(HealthWechatTakeover.PROXY, false)
                || "call".equals(category) || "imcall".equals(category) || "alarm".equals(category)
                || b.getBoolean("data_extra_send_call_wechat", false)
                || b.getBoolean("data_extra_send_call_no_wechat", false)) return null;
        return new Identity(key, pkg, b.getInt("data_noty_id"), post, type,
                b.getString("data_channel_id", ""), category);
    }
    private void execute(Runnable runnable) {
        try { worker.execute(runnable); } catch (RuntimeException ignored) {}
    }
    @Override public synchronized void close() {
        installed = false;
        settings.onNotifyRemovalSyncChanged(null);
        if (poll != null) { poll.cancel(false); poll = null; }
        if (receiver != null) {
            try { app.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
            receiver = null;
        }
        transport.setRemovalGuard(null);
        transport.setRemovalConnectionObserver(null);
        invalidate();
    }

    /** Daemon-side capture: metadata only, registered receivers only, no component/process startup. */
    static final class Capture {
        private final Context app;
        private final HostSettings settings;
        private final ScheduledExecutorService worker;
        private final long session = now();
        private volatile boolean closed;
        private final boolean supported;
        Capture(Context app, HostSettings settings, ScheduledExecutorService worker) {
            this.app = app; this.settings = settings; this.worker = worker;
            supported = HealthWechatTakeover.supported(app);
        }
        void accept(StatusBarNotification sbn, boolean removed) {
            if (closed || !supported || !settings.isNotifyRemovalSyncEnabled() || sbn == null
                    || !Process.myUserHandle().equals(sbn.getUser())) return;
            Notification n = sbn.getNotification();
            if (n == null || "call".equals(n.category) || "imcall".equals(n.category)
                    || "alarm".equals(n.category)) return;
            Intent intent = DailyAlarmWire.route(EVENT, HEALTH)
                    .putExtra("session", session).putExtra("elapsed", now())
                    .putExtra("key", sbn.getKey()).putExtra("id", sbn.getId())
                    .putExtra("post", sbn.getPostTime()).putExtra("removed", removed);
            try { worker.execute(() -> {
                if (!closed && settings.isNotifyRemovalSyncEnabled()) {
                    try { DailyAlarmWire.send(app, intent); }
                    catch (RuntimeException err) { ProbeLog.failure("HEALTH_NOTIFY_REMOVAL_FAILED", err); }
                }
            }); } catch (RuntimeException ignored) {}
        }
        void close() { closed = true; }
    }
}

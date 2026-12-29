package io.github.watchlink.xposed;

import android.app.Notification;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import androidx.annotation.RequiresApi;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.notify.DisconnectNotificationQueue.Submission;
import io.github.watchlink.notify.WechatNotificationLedger;
import io.github.watchlink.notify.WechatTakeoverPolicy;
import io.github.watchlink.notify.NotificationHandoff;
import io.github.watchlink.validation.DailyAlarmWire;
import io.github.watchlink.validation.PendingBroadcasts;
import java.lang.reflect.Method;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Health 17.0.10.330 and 17.0.11.300, host defining loader only.
 * DaemonService captures Android notifications; PhoneService owns policy and native transport.
 * NotificationContentProviderUtil supplies the unmodified master/app permission reads.
 * Only silent ordinary messages are replaced. Non-silent messages execute Health's original
 * receiver method with its original Bundle/flags; the daemon lets them through unchanged.
 * Native switch sync only restores device switches left closed by older versions.
 */
@RequiresApi(34)
final class HealthWechatTakeover {
    private final PendingBroadcasts broadcasts = new PendingBroadcasts();
    static final String WECHAT = "com.tencent.mm";
    // Health 17.0.10.330 classes24.dex crm.e(String,String,String,boolean), 0x1a3036:
    // ordinary com.tencent.mm -> type 3. Quiet messages must use generic type 127:
    // the user verified that type 3 bypasses effective watch-side silence.
    private static final int MSG_TYPE_WECHAT = 3;
    private static final int MSG_TYPE_OTHER = 127;
    static final String PROXY = "watchlink_wechat_proxy";
    static final String SOURCE_KEY = "watchlink_wechat_source_key";
    static final String QUIET = "watchlink_wechat_quiet";
    private static final String BASE_KEY = "watchlink_wechat_base_key";
    private static final String FINGERPRINT = "watchlink_wechat_fingerprint";
    private static final String NATIVE_LINK = "watchlink_wechat_native_link";
    private static final String HEALTH = "com.huawei.health";
    private static final String EVENT = BuildConfig.APPLICATION_ID + ".wechat.EVENT_V2";
    private static final String STATE = BuildConfig.APPLICATION_ID + ".wechat.STATE_V2";
    private static final String HANDOFF = BuildConfig.APPLICATION_ID + ".wechat.HANDOFF_V2";
    private static final int CLAIM = IBinder.FIRST_CALL_TRANSACTION;
    private static final int RELEASE = CLAIM + 1;
    private static final int COMMIT = CLAIM + 2;
    private static final int REFUSED = CLAIM + 3;
    private static final String PUSH = "com.huawei.bone.ACTION_NOTIFICATION_PUSH";
    private static final String DELETE = "com.huawei.bone.ACTION_NOTIFICATION_DELETE";
    static final String PROVIDER = "com.huawei.hwdevice.outofprocess.util.NotificationContentProviderUtil";
    private final Context app;
    private final HostSettings settings;
    private final ScheduledExecutorService worker;
    private final HealthDisconnectNotificationBridge transport;
    private final HealthSleepDndBridge quietPolicy;
    private final HealthWechatPresentation presentation;
    private final WechatNotificationLedger ledger = new WechatNotificationLedger();
    private final String captureSession = java.util.UUID.randomUUID().toString();
    private Method master, appEnabled, managerInstance, syncSwitches, supportsSwitches;
    private Method collaborateInstance, shouldRemind;
    private BroadcastReceiver receiver;
    private volatile boolean installed;
    private long lastSync;
    private boolean connected;
    private final ThreadLocal<Boolean> resumingNative = new ThreadLocal<>();

    HealthWechatTakeover(Context app, HostSettings settings, ScheduledExecutorService worker,
                         HealthDisconnectNotificationBridge transport, HealthSleepDndBridge quietPolicy) {
        this.app = app;
        this.settings = settings;
        this.worker = worker;
        this.transport = transport;
        this.quietPolicy = quietPolicy;
        this.presentation = new HealthWechatPresentation(app, settings);
    }

    void install(AlarmObserverInstaller installer, HealthSymbolResolver.Symbols sdk) {
        // The owning installer verifies the host signer. Resolve this feature's own
        // exact method contracts below instead of rejecting a different version number.
        HealthWechatSymbols names = HealthWechatSymbols.resolve(sdk);
        String unavailable = !transport.isSyntheticReady() ? "TRANSPORT"
                : !quietPolicy.isSilentPushReady() ? "SILENT_HOOK" : names == null ? "CONTRACT" : null;
        if (unavailable != null) {
            ProbeLog.info("WECHAT_TAKEOVER_UNSUPPORTED source=HEALTH reason=" + unavailable);
            return;
        }
        try {
            Class<?> provider = installer.target(PROVIDER);
            master = installer.staticMethod(provider, names.master(), boolean.class);
            appEnabled = installer.staticMethod(provider, names.appEnabled(), boolean.class, String.class);
            Class<?> collaborate = installer.target(names.collaborate());
            collaborateInstance = installer.staticMethod(collaborate, names.collaborateGetter(), collaborate);
            shouldRemind = installer.method(collaborate, names.shouldRemind(), boolean.class, false);
            // The actual ordinary-message branch, before any DeviceCommand is built.
            Class<?> receiverClass = installer.target(
                    "com.huawei.hwdevice.phoneprocess.receiver.IntegratedServicesReceiver");
            Method nativeMessage = installer.method(receiverClass, "a", void.class, true,
                    Bundle.class, boolean.class, boolean.class);
            nativeMessage.setAccessible(true);
            Method nativePush = installer.method(receiverClass, names.nativePush(), void.class, true, Intent.class);
            installer.intercept("health.wechat.native.message", nativeMessage, chain -> {
                if (Boolean.TRUE.equals(resumingNative.get())) return chain.proceed();
                if (installed && chain.getArg(0) instanceof Bundle proxy && proxy.getBoolean(PROXY, false)) {
                    if (!settings.isWechatSilentTakeoverEnabled()) return null;
                    // Every proxy already owns a silent message; never promote it to type 3.
                    WechatNotificationLedger.Entry entry = ledger.current(
                            proxy.getString(BASE_KEY), proxy.getString(FINGERPRINT));
                    if (entry == null) return null;
                    selectRoute(proxy, entry);
                    Object result = chain.proceed();
                    int type = proxy.getInt("type");
                    ledger.delivered(entry.proxyKey(), entry.fingerprint(), type);
                    ProbeLog.info("WECHAT_PROXY_ENCODED type=" + type + " silent=" + proxy.getBoolean(QUIET)
                            + " link=" + proxy.containsKey("pingList"));
                    return result;
                }
                // Replays have already been classified on the PhoneService worker. Keep the
                // original receiver and send in one call for the disconnect submission guard.
                if (transport.isReplaying()) return chain.proceed();
                if (installed && settings.isWechatSilentTakeoverEnabled()
                        && chain.getArg(0) instanceof Bundle original
                        && isNativeMessage(original, Boolean.TRUE.equals(chain.getArg(1)),
                                Boolean.TRUE.equals(chain.getArg(2)))) {
                    Object receiverObject = chain.getThisObject();
                    Bundle copy = new Bundle(original);
                    boolean wechatCall = Boolean.TRUE.equals(chain.getArg(1));
                    boolean otherCall = Boolean.TRUE.equals(chain.getArg(2));
                    try {
                        worker.execute(() -> decideNative(nativeMessage, receiverObject, copy, wechatCall, otherCall));
                    } catch (RuntimeException err) {
                        ProbeLog.failure("WECHAT_TAKEOVER_EVENT_FAILED", err);
                        return chain.proceed();
                    }
                    return null;
                }
                return chain.proceed();
            });
            installer.deoptimize(nativePush);
            receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (!installed || intent == null || getSentFromUid() != Process.myUid()
                            || !HEALTH.equals(getSentFromPackage())) return;
                    Intent copy = new Intent(intent);
                    PendingResult pending = goAsync();
                    broadcasts.execute(worker, pending::finish, () -> {
                        try {
                            if ("post".equals(copy.getStringExtra("op"))) receiveCapture(copy);
                            else receive(copy);
                        }
                        catch (Exception err) { ProbeLog.failure("WECHAT_TAKEOVER_EVENT_FAILED", err); }
                    });
                }
            };
            app.registerReceiver(receiver, new IntentFilter(EVENT), Context.RECEIVER_NOT_EXPORTED);
            installed = true;
            settings.onWechatSilentTakeoverChanged(enabled -> {
                try {
                    worker.execute(() -> {
                        if (!installed) return;
                        if (!Boolean.TRUE.equals(enabled)) {
                            for (WechatNotificationLedger.Entry entry : ledger.drain()) {
                                deleteRoute(entry, MSG_TYPE_OTHER);
                            }
                        }
                        presentation.reconnect();
                        sendState(true, false);
                    });
                } catch (RuntimeException err) { ProbeLog.failure("WECHAT_TAKEOVER_EVENT_FAILED", err); }
            });
            presentation.install(installer, names, sdk);
            transport.setWechatNativeInterceptor(this::interceptNative);
            transport.setWechatReplayGuard(this::prepareReplay);
            resolveNativeSwitchRestore(installer, names.switches());
            worker.schedule(this::requestNativeSwitchSync, 1, TimeUnit.SECONDS);
            // The other process can start before or after this one; both initiate the handshake.
            sendState(false, true);
            ProbeLog.info("WECHAT_TAKEOVER_READY source=PHONE");
        } catch (Throwable err) {
            ProbeLog.failure("WECHAT_TAKEOVER_UNAVAILABLE", err);
            close();
        }
    }

    /** Preflight the available content before reserving the callback. Unknown sends are never retried. */
    private void receiveCapture(Intent event) throws Exception {
        String expectedPeer = event.getStringExtra("session");
        if (!installed || !settings.isWechatSilentTakeoverEnabled()
                || (expectedPeer != null && !captureSession.equals(expectedPeer))
                || !DailyAlarmWire.inWindow(event.getLongExtra("at", 0),
                        event.getLongExtra("elapsed", -1), Capture.HANDOFF_TIMEOUT_MS)
                || event.getStringExtra("quietReason") == null
                || !WechatTakeoverPolicy.canProxy(event.getStringExtra("key"),
                        event.getStringExtra("title"), event.getStringExtra("text"))) {
            transfer(event, RELEASE);
            return;
        }
        if (!transfer(event, CLAIM)) return;
        boolean owned = false;
        try {
            owned = proxyPost(event, null);
        } finally {
            transfer(event, owned ? COMMIT : REFUSED);
        }
    }

    private boolean transfer(Intent event, int operation) {
        Bundle extras = event.getExtras();
        IBinder gate = extras == null ? null : extras.getBinder("handoff");
        if (gate == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(HANDOFF);
            data.writeLong(event.getLongExtra("token", 0));
            data.writeString(captureSession);
            if (!gate.transact(operation, data, reply, 0)) return false;
            reply.readException();
            return reply.readInt() == 1;
        } catch (RemoteException | RuntimeException err) {
            ProbeLog.failure("WECHAT_CAPTURE_HANDOFF_FAILED", err);
            return false;
        } finally { data.recycle(); reply.recycle(); }
    }

    private void receive(Intent event) throws Exception {
        if (!installed) return;
        String op = event.getStringExtra("op");
        if ("hello".equals(op)) {
            // Restore the real user switches, including a closed projection from an older module.
            requestNativeSwitchSync();
            sendState(true, false);
            return;
        }
        if ("bye".equals(op)) {
            // PhoneService can still replace silent native messages while the daemon reloads.
            ProbeLog.info("WECHAT_CAPTURE_PEER_STOPPED source=PHONE");
            return;
        }
        if (!DailyAlarmWire.inWindow(event.getLongExtra("at", 0),
                event.getLongExtra("elapsed", -1), 15_000)) return;
        String key = event.getStringExtra("key");
        if (key == null || key.isEmpty() || key.length() > 2048) return;
        if ("remove".equals(op)) {
            long postTime = event.getLongExtra("postTime", 0);
            transport.cancelStaged(key, postTime);
            WechatNotificationLedger.Entry old = ledger.remove(key, postTime);
            if (old != null) {
                // Both types may have a staged or previously delivered copy.
                deleteRoute(old, MSG_TYPE_WECHAT);
                deleteRoute(old, MSG_TYPE_OTHER);
            }
            return;
        }
    }

    /** False means a definite refusal with no submission. Restore the original host callback. */
    private boolean proxyPost(Intent event, Bundle replay) throws Exception {
        String key = event.getStringExtra("key");
        String title = bounded(event.getStringExtra("title"), 256);
        String text = bounded(event.getStringExtra("text"), 2048);
        if (!WechatTakeoverPolicy.canProxy(key, title, text)) return false;
        if (!installed || !settings.isWechatSilentTakeoverEnabled()) return false;
        if (!allowed()) {
            ledger.clear();
            ProbeLog.info("WECHAT_PROXY_SKIPPED reason=HEALTH_SWITCH_OFF");
            return true;
        }
        long postTime = event.getLongExtra("postTime", 0);
        long when = event.getLongExtra("when", 0);
        presentation.prepare();
        String link = presentation.sourceWatchLink(event.getStringExtra("pingList"));
        if (!allowed()) return true;
        WechatNotificationLedger.Entry entry = ledger.offer(key, title, text, when, postTime, replay != null);
        if (entry == null) return true; // Duplicate or superseded.
        Bundle bundle = identity(entry, MSG_TYPE_OTHER);
        bundle.putString(SOURCE_KEY, key);
        if (link != null) bundle.putString(NATIVE_LINK, link);
        bundle.putInt("title_type", 3);
        bundle.putString("title", title.isEmpty() ? "微信" : title);
        bundle.putInt("text_type", 1);
        bundle.putString("text", text);
        bundle.putString("data_channel_id", "watchlink_wechat_proxy");
        bundle.putLong("data_extra_noty_when", when);
        bundle.putLong("data_extra_noty_posttime", postTime);
        bundle.putInt("data_extra_reminder_status", 0);
        bundle.putBoolean(QUIET, true);
        String reason = event.getStringExtra("quietReason");
        if (reason != null) {
            bundle.putBoolean(HealthSleepDndBridge.EXTRA_WATCHLINK_SILENT_PUSH, true);
            bundle.putString(HealthSleepDndBridge.EXTRA_WATCHLINK_SILENT_REASON, reason);
        }
        selectRoute(bundle, entry);
        if (replay != null) {
            replay.clear();
            replay.putAll(bundle);
            return true;
        }
        Submission result = transport.dispatchWechat(new Intent(PUSH).putExtras(bundle));
        if (result == Submission.FAILED) ledger.remove(key, postTime);
        ProbeLog.info("WECHAT_PROXY_DISPATCH source=PHONE result=" + result + " silent=true");
        return result != Submission.FAILED;
    }

    private boolean allowed() throws Exception {
        return installed && settings.isWechatSilentTakeoverEnabled() && Boolean.TRUE.equals(master.invoke(null))
                && Boolean.TRUE.equals(appEnabled.invoke(null, WECHAT));
    }

    private void applyQuiet(Bundle bundle) throws Exception {
        // Health's real collaboration setting + current lock/screen state; never force the setting.
        boolean nativeQuiet = Boolean.FALSE.equals(shouldRemind.invoke(collaborateInstance.invoke(null)));
        boolean silent = nativeQuiet || quietPolicy.wouldBeSilentByMode(bundle)
                || bundle.getBoolean(QUIET, false);
        bundle.putBoolean(QUIET, silent);
        bundle.putInt("data_extra_reminder_status", silent ? 0 : 15);
    }

    private boolean prepareReplay(Bundle bundle) {
        boolean proxy = bundle.getBoolean(PROXY, false);
        try {
            if (!proxy) {
                if (!installed || !settings.isWechatSilentTakeoverEnabled()
                        || !isNativeMessage(bundle, false, false)) return true;
                String key = sourceKey(bundle);
                long postTime = HealthDisconnectNotificationBridge.postTime(bundle);
                if (key != null && ledger.newerThan(key, postTime)) return false;
                if (!allowed()) return false;
                if (shouldReplace(bundle)) {
                    Intent event = nativeEvent(bundle, false);
                    if (event == null || !WechatTakeoverPolicy.canProxy(key, event.getStringExtra("title"),
                            event.getStringExtra("text"))) return true;
                    return proxyPost(event, bundle) && bundle.getBoolean(PROXY, false);
                }
                retireProxy(key, postTime);
                return true;
            }
            WechatNotificationLedger.Entry entry = ledger.current(bundle.getString(BASE_KEY), bundle.getString(FINGERPRINT));
            if (!allowed() || entry == null) return false;
            applyQuiet(bundle);
            presentation.prepare();
            selectRoute(bundle, entry);
            return true;
        } catch (Exception err) {
            ProbeLog.failure("WECHAT_PROXY_REPLAY_SKIPPED", err);
            return false;
        }
    }

    void onConnectionChanged(boolean connected) {
        boolean changed = this.connected != connected;
        this.connected = connected;
        if (!installed || !connected || !changed) return;
        presentation.reconnect();
        // Called on the existing Health worker; renegotiate capability after reconnect.
        sendState(false, true);
    }

    /** Restore the user's real native switch projection; never force WeChat closed. */
    private void resolveNativeSwitchRestore(AlarmObserverInstaller installer, HealthWechatSymbols.Switches names) {
        try {
            Class<?> manager = installer.target(names.owner());
            managerInstance = installer.staticMethod(manager, names.getter(), manager);
            syncSwitches = installer.method(manager, names.sync(), void.class, false, int.class);
            supportsSwitches = installer.method(manager, names.supported(), boolean.class, true);
            supportsSwitches.setAccessible(true);
        } catch (Throwable err) {
            syncSwitches = null;
            ProbeLog.failure("WECHAT_NATIVE_SWITCH_UNAVAILABLE", err);
        }
    }

    private void requestNativeSwitchSync() {
        if (!installed) return;
        try { syncNativeSwitches(); }
        catch (Exception err) { ProbeLog.failure("WECHAT_NATIVE_SWITCH_UNAVAILABLE", err); }
    }

    private void syncNativeSwitches() throws Exception {
        if (syncSwitches == null) return;
        long now = SystemClock.elapsedRealtime();
        if (installed && now - lastSync < 1_000) return;
        lastSync = now;
        Object manager = managerInstance.invoke(null);
        if (!Boolean.TRUE.equals(supportsSwitches.invoke(manager))) {
            ProbeLog.info("WECHAT_NATIVE_SWITCH_UNSUPPORTED source=PHONE");
            return;
        }
        syncSwitches.invoke(manager, 1);
        ProbeLog.info("WECHAT_NATIVE_SWITCH_RESTORE_REQUESTED source=PHONE");
    }

    /** Called before the disconnect queue, including replay; no provider/transport work on the hook thread. */
    private boolean interceptNative(Intent intent) {
        if (!installed || intent == null) return false;
        boolean removal = DELETE.equals(intent.getAction());
        if (!removal && !PUSH.equals(intent.getAction())) return false;
        Bundle original = intent.getExtras();
        if (original == null || !isNativeMessage(original, false, false)) return false;
        if (removal) enqueueNative(original, true);
        // Keep native staging, throttling and removal. The final message boundary decides ownership.
        return false;
    }

    private void decideNative(Method method, Object receiverObject, Bundle original,
                              boolean wechatCall, boolean otherCall) {
        if (installed && settings.isWechatSilentTakeoverEnabled()) {
            try {
                String key = sourceKey(original);
                long postTime = HealthDisconnectNotificationBridge.postTime(original);
                if (key != null && ledger.newerThan(key, postTime)) return;
                if (shouldReplace(original) && processNative(original, false)) {
                    ProbeLog.info("WECHAT_NATIVE_BLOCKED source=PHONE route=MESSAGE");
                    return;
                }
                retireProxy(key, postTime);
            } catch (Exception err) {
                ProbeLog.failure("WECHAT_TAKEOVER_EVENT_FAILED", err);
            }
        }
        // Preserve all native fields, notification handles and actions. Do not reconstruct a
        // type-3 proxy and do not run the receiver's staging/burst logic a second time.
        transport.resumeNativeNotification(original, () -> {
            try {
                resumingNative.set(true);
                method.invoke(receiverObject, original, wechatCall, otherCall);
                ProbeLog.info("WECHAT_NATIVE_PASSTHROUGH source=PHONE");
            } catch (Exception err) {
                ProbeLog.failure("WECHAT_NATIVE_RESUME_FAILED", err);
            } finally { resumingNative.remove(); }
        });
    }

    private boolean shouldReplace(Bundle original) throws Exception {
        if (WechatTakeoverPolicy.shouldReplace(false, quietPolicy.wouldBeSilentByMode(original),
                original.getInt("data_extra_reminder_status", 15),
                original.getBoolean(HealthSleepDndBridge.EXTRA_WATCHLINK_FORCE_SILENT_STAGED, false),
                original.getBoolean(HealthSleepDndBridge.EXTRA_WATCHLINK_FORCE_SILENT_BURST, false))) return true;
        Bundle decision = new Bundle(original);
        applyQuiet(decision);
        return decision.getBoolean(QUIET, false);
    }

    private void retireProxy(String key, long postTime) {
        WechatNotificationLedger.Entry old = key == null ? null : ledger.remove(key, postTime);
        if (old != null) deleteRoute(old, MSG_TYPE_OTHER);
    }

    private static String sourceKey(Bundle bundle) {
        String key = bundle.getString("data_extra_noty_key");
        if (key != null && !key.isEmpty()) return key;
        return bundle.containsKey("data_noty_id") ? "native-wechat:" + bundle.getInt("data_noty_id") : null;
    }

    private static boolean isNativeMessage(Bundle bundle, boolean wechatCall, boolean otherCall) {
        String pkg = bundle.getString("packagename");
        if (pkg == null || pkg.isEmpty()) pkg = bundle.getString("data_package_name");
        return WechatTakeoverPolicy.isOrdinaryNativeMessage(pkg, bundle.getString("data_category"),
                wechatCall || bundle.getBoolean("data_extra_send_call_wechat", false),
                otherCall || bundle.getBoolean("data_extra_send_call_no_wechat", false)
                        || bundle.getBoolean("data_extra_remove_call", false),
                bundle.getString("notificationSwitchChangeType"),
                bundle.getString("LIVE_NOTIFICATION_PUSH_TYPE"));
    }

    private void enqueueNative(Bundle original, boolean removal) {
        Bundle copy = new Bundle(original);
        try {
            worker.execute(() -> processNative(copy, removal));
        } catch (RuntimeException err) {
            ProbeLog.failure("WECHAT_TAKEOVER_EVENT_FAILED", err);
        }
    }

    /** Already on the worker: keep delivery ordered ahead of a later removal event. */
    private boolean processNative(Bundle copy, boolean removal) {
        if (!installed) return false;
        try {
            Intent event = nativeEvent(copy, removal);
            if (event == null) return false;
            if (!removal) return proxyPost(event, null);
            receive(event);
            return true;
        } catch (Exception err) {
            ProbeLog.failure("WECHAT_TAKEOVER_EVENT_FAILED", err);
            return false;
        }
    }

    private static Intent nativeEvent(Bundle copy, boolean removal) {
        String key = sourceKey(copy);
        if (key == null) return null;
        return new Intent(EVENT).putExtra("op", removal ? "remove" : "post")
                .putExtra("key", key).putExtra("at", System.currentTimeMillis())
                .putExtra("elapsed", SystemClock.elapsedRealtime())
                .putExtra("title", copy.getString("title"))
                .putExtra("text", copy.getString("text"))
                .putExtra("pingList", copy.getString("pingList"))
                .putExtra("when", copy.getLong("data_extra_noty_when", 0))
                .putExtra("postTime", HealthDisconnectNotificationBridge.postTime(copy))
                .putExtra("quietReason", copy.getString(HealthSleepDndBridge.EXTRA_WATCHLINK_SILENT_REASON));
    }

    private void sendState(boolean ready, boolean request) {
        DailyAlarmWire.send(app, DailyAlarmWire.route(STATE, HEALTH)
                .putExtra("ready", ready && settings.isWechatSilentTakeoverEnabled()).putExtra("request", request)
                .putExtra("session", captureSession).putExtra("at", System.currentTimeMillis())
                .putExtra("elapsed", SystemClock.elapsedRealtime()));
    }

    void close() {
        broadcasts.close();
        boolean restore = installed;
        installed = false;
        settings.onWechatSilentTakeoverChanged(null);
        presentation.close();
        transport.setWechatNativeInterceptor(null);
        transport.setWechatReplayGuard(null);
        if (receiver != null) {
            try { app.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
            receiver = null;
        }
        try { sendState(false, false); } catch (RuntimeException ignored) {}
        if (restore) {
            // No persisted state was modified. Restore the native device projection on teardown.
            try { syncNativeSwitches(); }
            catch (Exception err) { ProbeLog.failure("WECHAT_NATIVE_SWITCH_RESTORE_FAILED", err); }
        }
        ledger.clear();
    }

    private static Bundle identity(WechatNotificationLedger.Entry entry, int type) {
        Bundle b = new Bundle();
        b.putInt("type", type);
        b.putString("packagename", HealthWechatPresentation.PACKAGE);
        b.putString("data_package_name", HealthWechatPresentation.PACKAGE);
        b.putString("data_category", "msg");
        b.putInt("data_noty_id", entry.notificationId(type));
        b.putString("data_extra_noty_key", entry.notificationKey(type));
        b.putString(BASE_KEY, entry.proxyKey());
        b.putString(FINGERPRINT, entry.fingerprint());
        b.putBoolean(PROXY, true);
        // No notification_key: it is a native quick-reply handle, not a notification ID.
        return b;
    }

    private void selectRoute(Bundle bundle, WechatNotificationLedger.Entry entry) {
        int type = MSG_TYPE_OTHER;
        bundle.putBoolean(QUIET, true);
        bundle.putInt("data_extra_reminder_status", 0);
        bundle.putInt("type", type);
        bundle.putInt("data_noty_id", entry.notificationId(type));
        bundle.putString("data_extra_noty_key", entry.notificationKey(type));
        bundle.remove("pingList");
        if (bundle.getString(NATIVE_LINK) != null) bundle.putString("pingList", bundle.getString(NATIVE_LINK));
    }

    private void deleteRoute(WechatNotificationLedger.Entry entry, int type) {
        transport.dispatchSyntheticWatchNotification(new Intent(DELETE).putExtras(identity(entry, type)));
    }

    private static String bounded(CharSequence value, int max) {
        if (value == null) return "";
        return value.subSequence(0, Math.min(value.length(), max)).toString();
    }

    /** Uses Health's existing Android notification listener; no new Android service or app process. */
    static final class Capture {
        static final long HANDOFF_TIMEOUT_MS = 3_000;
        private final Context app;
        private final HostSettings settings;
        private final ScheduledExecutorService worker;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final NotificationHandoff<Runnable> handoffs = new NotificationHandoff<>(32, HANDOFF_TIMEOUT_MS, 10_000);
        private BroadcastReceiver receiver;
        private volatile boolean closed;
        private long lastHello;
        private final Binder gate = new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code != CLAIM && code != RELEASE && code != COMMIT && code != REFUSED)
                    return super.onTransact(code, data, reply, flags);
                data.enforceInterface(HANDOFF);
                if (Binder.getCallingUid() != Process.myUid()) throw new SecurityException("Handoff UID");
                long token = data.readLong();
                String peer = data.readString();
                boolean accepted = false;
                if (code == COMMIT) handoffs.finish(token, false);
                else if (code == REFUSED) {
                    main.post(() -> {
                        Runnable resume = handoffs.finish(token, true);
                        if (resume != null) resume.run();
                    });
                } else {
                    accepted = code == CLAIM && !closed && settings.isWechatSilentTakeoverEnabled()
                            && handoffs.reserve(token, peer, SystemClock.elapsedRealtime());
                    // Lost final replies are ambiguous. Release memory without a second alert.
                    if (accepted) main.postDelayed(() -> handoffs.finish(token, false), 10_000);
                    else fallback(token);
                }
                reply.writeNoException();
                reply.writeInt(accepted ? 1 : 0);
                return true;
            }
        };
        Capture(Context app, HostSettings settings, ScheduledExecutorService worker) {
            this.app = app; this.settings = settings; this.worker = worker;
        }
        void install() {
            // Capture uses Android APIs; native takeover is negotiated with the
            // PhoneService peer only after its transport and method checks succeed.
            receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (closed || intent == null || getSentFromUid() != Process.myUid()
                            || !HEALTH.equals(getSentFromPackage())) return;
                    if (!DailyAlarmWire.inWindow(intent.getLongExtra("at", 0),
                            intent.getLongExtra("elapsed", -1), 10_000)) return;
                    for (Runnable resume : handoffs.updatePeer(intent.getStringExtra("session"),
                            intent.getBooleanExtra("ready", false), SystemClock.elapsedRealtime())) main.post(resume);
                    if (intent.getBooleanExtra("request", false)) hello();
                }
            };
            app.registerReceiver(receiver, new IntentFilter(STATE), Context.RECEIVER_NOT_EXPORTED);
            settings.onWechatSilentTakeoverChanged(enabled -> {
                if (Boolean.TRUE.equals(enabled)) main.post(this::hello);
                else {
                    for (Runnable resume : handoffs.updatePeer(null, false, SystemClock.elapsedRealtime())) main.post(resume);
                }
            });
            hello();
        }
        synchronized void hello() {
            if (closed || receiver == null) return;
            long now = SystemClock.elapsedRealtime();
            if (lastHello != 0 && now - lastHello < 500) return;
            lastHello = now;
            DailyAlarmWire.send(app, DailyAlarmWire.route(EVENT, HEALTH).putExtra("op", "hello"));
        }
        boolean post(StatusBarNotification sbn, String quietReason, Runnable resumeNative) {
            // Every update, including a new non-silent one, supersedes a pending older version.
            if (sbn != null) handoffs.remove(sbn.getKey(), sbn.getPostTime());
            if (closed || !settings.isWechatSilentTakeoverEnabled()
                    || quietReason == null || !ordinary(sbn)) return false;
            if (!handoffs.isReady(SystemClock.elapsedRealtime())) {
                main.post(this::hello);
                // Probe the live receiver with a single-use claim. Lease expiry alone must not
                // send the first quiet message back through Health's upstream DND filter.
            }
            Notification n = sbn.getNotification();
            // Group summaries duplicate child notifications. Ongoing/call notifications retain native routing.
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return false;
            long token = handoffs.offer(sbn.getKey(), resumeNative, SystemClock.elapsedRealtime(), sbn.getPostTime());
            if (token == 0) return false;
            String peer = handoffs.session(token);
            // Main-loop deadline also works when the daemon worker is blocked or shutting down.
            main.postDelayed(() -> {
                if (handoffs.contains(token)) {
                    for (Runnable resume : handoffs.updatePeer(null, false, SystemClock.elapsedRealtime())) main.post(resume);
                }
            }, HANDOFF_TIMEOUT_MS);
            try {
                worker.execute(() -> {
                    if (!handoffs.contains(token)) return;
                    if (closed || !settings.isWechatSilentTakeoverEnabled()) { fallback(token); return; }
                    try {
                        Bundle extras = n.extras;
                        String title = bounded(extras.getCharSequence(Notification.EXTRA_TITLE), 256);
                        CharSequence body = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
                        if (body == null || body.length() == 0) body = extras.getCharSequence(Notification.EXTRA_TEXT);
                        if (body == null || body.length() == 0) {
                            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
                            if (lines != null && lines.length > 0) body = lines[lines.length - 1];
                        }
                        String text = bounded(body, 2048);
                        if (!WechatTakeoverPolicy.canProxy(sbn.getKey(), title, text)) {
                            fallback(token);
                            return;
                        }
                        Intent event = event("post", sbn).putExtra("title", title)
                                .putExtra("text", text).putExtra("when", n.when)
                                .putExtra("quietReason", quietReason)
                                .putExtra("session", peer).putExtra("token", token);
                        Bundle ownership = new Bundle();
                        ownership.putBinder("handoff", gate);
                        event.putExtras(ownership);
                        // Forward only real source metadata. Presentation validates the watch target.
                        String ping = extras.getString("pingList");
                        if (ping == null) ping = extras.getString("ping_list");
                        if (ping != null && ping.length() <= 4096) event.putExtra("pingList", ping);
                        DailyAlarmWire.send(app, event);
                    } catch (RuntimeException err) {
                        ProbeLog.failure("WECHAT_PROXY_CAPTURE_FAILED", err);
                        fallback(token);
                    }
                });
                return true;
            } catch (RuntimeException err) {
                handoffs.release(token); // The hook still owns the original callback and proceeds below.
                ProbeLog.failure("WECHAT_PROXY_CAPTURE_FAILED", err);
                return false;
            }
        }
        private void fallback(long token) {
            main.post(() -> {
                Runnable resume = handoffs.release(token);
                if (resume != null) resume.run();
            });
        }
        void remove(StatusBarNotification sbn) {
            if (sbn == null || !WECHAT.equals(sbn.getPackageName())) return;
            handoffs.remove(sbn.getKey(), sbn.getPostTime());
            if (closed) return;
            try { worker.execute(() -> { if (!closed) DailyAlarmWire.send(app, event("remove", sbn)); }); }
            catch (RuntimeException ignored) {}
        }
        private static boolean ordinary(StatusBarNotification sbn) {
            if (sbn == null || !WECHAT.equals(sbn.getPackageName())
                    || !Process.myUserHandle().equals(sbn.getUser())) return false;
            Notification n = sbn.getNotification();
            return n != null && n.extras != null && !Notification.CATEGORY_CALL.equals(n.category)
                    && !Notification.CATEGORY_ALARM.equals(n.category) && n.fullScreenIntent == null
                    && (n.flags & (Notification.FLAG_ONGOING_EVENT | Notification.FLAG_FOREGROUND_SERVICE)) == 0;
        }
        private Intent event(String op, StatusBarNotification sbn) {
            return DailyAlarmWire.route(EVENT, HEALTH).putExtra("op", op).putExtra("key", sbn.getKey())
                    .putExtra("postTime", sbn.getPostTime())
                    .putExtra("at", System.currentTimeMillis()).putExtra("elapsed", SystemClock.elapsedRealtime());
        }
        void close() {
            closed = true;
            settings.onWechatSilentTakeoverChanged(null);
            for (Runnable resume : handoffs.close()) main.post(resume);
            if (receiver != null) {
                try { DailyAlarmWire.send(app, DailyAlarmWire.route(EVENT, HEALTH).putExtra("op", "bye")); }
                catch (RuntimeException ignored) {}
                try { app.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
                receiver = null;
            }
        }
    }
}

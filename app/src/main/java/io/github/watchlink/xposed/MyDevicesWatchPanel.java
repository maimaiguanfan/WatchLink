package io.github.watchlink.xposed;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.content.Intent;
import android.content.IntentSender;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.RequiresApi;
import io.github.libxposed.api.XposedInterface;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.compat.HostContract;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.alarm.probe.SenderVerifier;
import io.github.watchlink.alarm.probe.TargetProfile;
import io.github.watchlink.mydevices.MyDevicesCardCodec;
import io.github.watchlink.mydevices.MyDevicesPanelIdentity;
import io.github.watchlink.mydevices.MyDevicesWire;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

/**
 * Native MyDevices 17.25.15 template adapter, :cards / PackageReady classloader.
 * d0():aa.eE supplies PluginBaseFragment to the ORIGINAL S/e0 host flow. The host
 * creates its own COUIBottomSheetDialogFragment, toolbar, blur and lifecycle.
 * The body is the SAME fragment_bluetooth_device_detail_page XML used by the
 * speaker, including BlueToothCardView. Links use the native BtDetailPageFragment
 * and COUIJumpPreference/XML, with only data/actions adapted for our instances.
 */
@RequiresApi(34)
final class MyDevicesWatchPanel implements AutoCloseable {
    private static final String HOST = "com.oplus.mydevices.bluetooth.PluginPanelHostActivity";
    private static final String BASE = "com.heytap.mydevices.sdk.panel.host.ui.PluginBaseFragment";
    private static final String LINKS = "com.heytap.mydevices.plugin.bluetooth.fragment.BtDetailPageFragment";
    private static final String TICKET = BuildConfig.APPLICATION_ID + ".panel_ticket";
    private record Request(String deviceId, long created) {}
    private final Context app;
    private final XposedInterface module;
    private final ClassLoader loader;
    private final BooleanSupplier enabled;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Request> requests = new ConcurrentHashMap<>();
    // Native fragment/activity callbacks and all session state run on the main thread.
    private final Map<Activity, Session> sessions = new HashMap<>();
    private final Map<Object, Session> panels = new IdentityHashMap<>();
    private final Map<Object, Session> links = new IdentityHashMap<>();
    private final List<XposedInterface.HookHandle> hooks = new ArrayList<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Class<?> baseClass, linksClass, preferenceClass, groupClass, clickClass, jumpClass;
    private Object connected, disconnected;
    private volatile boolean ready, closed;
    private volatile MyDevicesCardCodec.CardSnapshot knownWatch;
    private BroadcastReceiver identityReceiver;

    private final class Session {
        final Activity activity;
        final String ticket, deviceId;
        View body, card;
        ImageView image;
        Object panel, bluetoothPreference;
        BluetoothDevice device;
        boolean bluetoothReady;
        MyDevicesPanelData data;
        MyDevicesPanelBattery battery;
        MyDevicesPanelData.State state;
        Session(Activity activity, String ticket, String deviceId) {
            this.activity = activity;
            this.ticket = ticket;
            this.deviceId = deviceId;
        }
        void stopData() { if (data != null) data.close(); data = null; }
        void stopBattery() { if (battery != null) battery.close(); battery = null; }
        boolean valid() { return !closed && enabled.getAsBoolean() && sessions.get(activity) == this && !activity.isFinishing(); }
    }

    MyDevicesWatchPanel(XposedInterface module, ClassLoader loader, Context app, BooleanSupplier enabled) {
        this.module = module;
        this.loader = loader;
        this.app = app;
        this.enabled = enabled;
        try {
            Class<?> host = load(HOST);
            baseClass = load(BASE);
            linksClass = load(LINKS);
            preferenceClass = load("androidx.preference.Preference");
            groupClass = load("androidx.preference.PreferenceGroup");
            clickClass = load("androidx.preference.Preference$d");
            jumpClass = load("com.coui.appcompat.preference.COUIJumpPreference");
            Class<?> state = load("com.oplus.mydevices.domain.entities.device.ConnectState");
            connected = state.getField("CONNECTED").get(null);
            disconnected = state.getField("DISCONNECTED").get(null);
            // Derive the obfuscated provider interface from the native getter instead
            // of requiring its old class name. Check the complete panel ABI first.
            Method providerGetter = host.getDeclaredMethod("d0");
            Class<?> provider = providerGetter.getReturnType();
            if (!provider.isInterface() || provider.getClassLoader() != loader) {
                throw new NoSuchMethodException("Native panel provider contract changed");
            }
            HostContract.instance(provider, "createFragment", baseClass);
            verifyPanelContract(host, provider, state);
            hooks.add(hook(providerGetter).intercept(chain -> {
                Activity activity = (Activity) chain.getThisObject();
                Session session = sessionFor(activity);
                if (session == null) return chain.proceed();
                return Proxy.newProxyInstance(loader, new Class<?>[]{provider}, (proxy, method, args) -> {
                    if (method.getName().equals("createFragment")) {
                        Object fragment = baseClass.getConstructor().newInstance();
                        panels.put(fragment, session);
                        session.panel = fragment;
                        return fragment;
                    }
                    return proxyObject(proxy, method, args);
                });
            }));
            // Actual 17.25.15 callers of d0(). Native WATCH/plugin and accessibility
            // routes can reach this activity without any of our touch/widget hooks.
            module.deoptimize(host.getDeclaredMethod("S"));
            module.deoptimize(host.getDeclaredMethod("e0", boolean.class));
            hooks.add(hook(baseClass.getDeclaredMethod("panelLayoutRes")).intercept(chain ->
                    panels.containsKey(chain.getThisObject()) ? resource("layout", "fragment_bluetooth_device_detail_page") : chain.proceed()));
            hooks.add(hook(baseClass.getDeclaredMethod("shouldShowRemoveMenuItem")).intercept(chain ->
                    panels.containsKey(chain.getThisObject()) ? false : chain.proceed()));
            // BlueToothCardView owns its own header and status views. Do not let the generic
            // plugin header binder overwrite them or remove the native battery/hint children.
            for (String name : new String[]{"bindDeviceHeader", "bindDeviceStateContainer"}) {
                hooks.add(hook(baseClass.getDeclaredMethod(name)).intercept(chain ->
                        panels.containsKey(chain.getThisObject()) ? null : chain.proceed()));
            }
            hooks.add(hook(baseClass.getDeclaredMethod("createLinksPreferenceFragment")).intercept(chain -> {
                Session session = panels.get(chain.getThisObject());
                if (session == null) return chain.proceed();
                Object fragment = linksClass.getConstructor().newInstance();
                links.put(fragment, session);
                return fragment;
            }));
            hooks.add(hook(baseClass.getDeclaredMethod("bindPanelBodyViews", View.class)).intercept(chain -> {
                Session session = panels.get(chain.getThisObject());
                View body = (View) chain.getArg(0);
                if (session != null) {
                    // The Bluetooth XML contains BtConnectLoadingButton; the generic plugin
                    // binder expects PluginConnectLoadingButton. This watch panel has no native
                    // connect action, so remove that unused strip before the binder casts it.
                    View strip = body.findViewById(resource("id", "fl_connect_layout"));
                    if (strip != null && strip.getParent() instanceof ViewGroup parent) parent.removeView(strip);
                }
                Object result = chain.proceed();
                if (session != null) bindBody(session, body);
                return result;
            }));
            for (Method method : new Method[]{baseClass.getDeclaredMethod("initView", View.class),
                    baseClass.getDeclaredMethod("onPanelContentReloaded")}) {
                hooks.add(hook(method).intercept(chain -> {
                    Object result = chain.proceed();
                    Session session = panels.get(chain.getThisObject());
                    if (session != null) main.post(() -> startData(session));
                    return result;
                }));
            }
            hooks.add(hook(baseClass.getDeclaredMethod("onDestroyView")).intercept(chain -> {
                Session session = panels.get(chain.getThisObject());
                if (session != null && session.panel == chain.getThisObject()) {
                    session.stopData(); session.stopBattery(); session.body = null; session.card = null; session.image = null;
                }
                return chain.proceed();
            }));
            installLinks();
            for (String name : new String[]{"onStop", "onDestroy"}) {
                hooks.add(hook(host.getDeclaredMethod(name)).intercept(chain -> {
                    Activity activity = (Activity) chain.getThisObject();
                    Session session = sessions.get(activity);
                    if (session != null) session.stopData();
                    if (name.equals("onDestroy")) release(activity);
                    return chain.proceed();
                }));
            }
            hooks.add(hook(host.getDeclaredMethod("onStart")).intercept(chain -> {
                Object result = chain.proceed();
                Session session = sessions.get(chain.getThisObject());
                if (session != null) main.post(() -> startData(session));
                return result;
            }));
            ready = true;
            startIdentityUpdates();
            ProbeLog.info("MYDEVICES_NATIVE_PANEL_HOOK_READY");
        } catch (Throwable error) {
            ready = false;
            for (XposedInterface.HookHandle hook : hooks) {
                try { hook.unhook(); } catch (RuntimeException ignored) {}
            }
            hooks.clear();
            ProbeLog.failure("MYDEVICES_NATIVE_PANEL_HOOK_FAILED", error);
        }
    }

    /** Validate all mandatory view/link contracts before replacing any native callbacks. */
    private void verifyPanelContract(Class<?> host, Class<?> provider, Class<?> state)
            throws ReflectiveOperationException {
        if (!Activity.class.isAssignableFrom(host)) throw new NoSuchMethodException("Native panel host changed");
        HostContract.declaredInstance(host, "d0", provider);
        HostContract.declaredInstance(host, "S", void.class);
        HostContract.declaredInstance(host, "e0", void.class, boolean.class);
        for (String name : new String[]{"onStart", "onStop", "onDestroy"})
            HostContract.declaredInstance(host, name, void.class);
        baseClass.getConstructor();
        linksClass.getConstructor();
        jumpClass.getConstructor(Context.class);
        HostContract.declaredInstance(baseClass, "panelLayoutRes", int.class);
        HostContract.declaredInstance(baseClass, "shouldShowRemoveMenuItem", boolean.class);
        HostContract.declaredInstance(baseClass, "createLinksPreferenceFragment", load("androidx.fragment.app.Fragment"));
        for (String name : new String[]{"bindDeviceHeader", "bindDeviceStateContainer", "onPanelContentReloaded", "onDestroyView"})
            HostContract.declaredInstance(baseClass, name, void.class);
        for (String name : new String[]{"bindPanelBodyViews", "initView"})
            HostContract.declaredInstance(baseClass, name, void.class, View.class);
        HostContract.declaredInstance(linksClass, "onCreatePreferences", void.class, Bundle.class, String.class);
        for (Method method : new Method[]{
                HostContract.declaredInstance(linksClass, "onCreate", void.class, Bundle.class),
                HostContract.declaredInstance(linksClass, "onViewCreated", void.class, View.class, Bundle.class),
                HostContract.declaredInstance(linksClass, "onConfigurationChanged", void.class, Configuration.class)}) {
            HostContract.instance(linksClass.getSuperclass(), method.getName(), void.class, method.getParameterTypes());
        }
        HostContract.instance(preferenceClass, "D0", void.class, String.class);
        HostContract.instance(preferenceClass, "O0", void.class, CharSequence.class);
        HostContract.instance(preferenceClass, "H0", void.class, clickClass);
        HostContract.instance(preferenceClass, "x0", void.class, boolean.class);
        if (!clickClass.isInterface()) throw new NoSuchMethodException("Native preference listener changed");
        HostContract.instance(groupClass, "e1", void.class);
        HostContract.instance(groupClass, "W0", boolean.class, preferenceClass);
        Class<?> card = load("com.oplus.mydevices.bluetooth.BlueToothCardView");
        if (!View.class.isAssignableFrom(card) || !ImageView.class.isAssignableFrom(card.getField("g").getType()))
            throw new NoSuchMethodException("Native device header changed");
        HostContract.instance(card, "setDeviceName", void.class, String.class);
        HostContract.instance(card, "setConnectStatus", void.class, state);
        HostContract.instance(card, "setBatteryPower", void.class, int.class);
        resource("layout", "fragment_bluetooth_device_detail_page");
        resource("xml", "preference_bt_detail_links");
        resource("id", "bt_device_card");
        resource("drawable", "default_watch");
    }

    private void installLinks() throws ReflectiveOperationException {
        // Native BtDetailPageFragment is the speaker's concrete links renderer. Keep its
        // native preference superclass lifecycle, substituting only our scoped data binding.
        for (Method method : new Method[]{linksClass.getDeclaredMethod("onCreate", Bundle.class),
                linksClass.getDeclaredMethod("onViewCreated", View.class, Bundle.class),
                linksClass.getDeclaredMethod("onConfigurationChanged", Configuration.class)}) {
            Method parent = linksClass.getSuperclass().getMethod(method.getName(), method.getParameterTypes());
            hooks.add(hook(method).intercept(chain -> {
                if (!links.containsKey(chain.getThisObject())) return chain.proceed();
                Object[] args = new Object[method.getParameterCount()];
                for (int i = 0; i < args.length; i++) args[i] = chain.getArg(i);
                return module.getInvoker(parent).invokeSpecial(chain.getThisObject(), args);
            }));
        }
        hooks.add(hook(linksClass.getDeclaredMethod("onCreatePreferences", Bundle.class, String.class)).intercept(chain -> {
            Object fragment = chain.getThisObject();
            Session session = links.get(fragment);
            if (session == null) return chain.proceed();
            call(fragment, "setPreferencesFromResource", new Class<?>[]{int.class, String.class},
                    resource("xml", "preference_bt_detail_links"), null);
            Object category = call(fragment, "findPreference", new Class<?>[]{CharSequence.class}, "cat_bt_general");
            Object screen = call(fragment, "getPreferenceScreen", new Class<?>[]{});
            groupClass.getMethod("e1").invoke(screen); // removeAll: omit speaker disconnect/connect controls
            groupClass.getMethod("e1").invoke(category);
            groupClass.getMethod("W0", preferenceClass).invoke(screen, category); // addPreference
            addPreference(category, "华为运动健康", "watchlink_health", session, 1);
            addPreference(category, "WatchLink", "watchlink_app", session, 2);
            session.bluetoothPreference = addPreference(category, "系统蓝牙", "watchlink_bluetooth", session, 0);
            preferenceClass.getMethod("x0", boolean.class).invoke(session.bluetoothPreference, session.bluetoothReady);
            return null;
        }));
    }

    private Object addPreference(Object category, String title, String key, Session session, int action) throws ReflectiveOperationException {
        Object pref = jumpClass.getConstructor(Context.class).newInstance(session.activity);
        preferenceClass.getMethod("D0", String.class).invoke(pref, key); // setKey
        preferenceClass.getMethod("O0", CharSequence.class).invoke(pref, title); // setTitle
        Object listener = Proxy.newProxyInstance(loader, new Class<?>[]{clickClass}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) return proxyObject(proxy, method, args);
            if (!session.valid()) return true;
            if (action == 0) openBluetooth(session.activity, session.device);
            else openApp(session.activity, action == 1 ? TargetProfile.HEALTH.packageName : BuildConfig.APPLICATION_ID);
            return true;
        });
        preferenceClass.getMethod("H0", clickClass).invoke(pref, listener); // native preference listener
        groupClass.getMethod("W0", preferenceClass).invoke(category, pref);
        return pref;
    }

    private void bindBody(Session session, View body) throws ReflectiveOperationException {
        session.stopBattery();
        session.body = body;
        session.card = body.findViewById(resource("id", "bt_device_card"));
        if (session.card == null) throw new IllegalStateException("Missing native device header");
        // Field g is BlueToothCardView's selected native ImageView, assigned by k():void.
        session.image = (ImageView) session.card.getClass().getField("g").get(session.card);
        call(session.card, "setDeviceName", new Class<?>[]{String.class}, "华为手表");
        if (session.image != null) session.image.setImageResource(resource("drawable", "default_watch"));
        try {
            // Verified in the host's devicecard_control_preference_bt XML: this ProgressBar has
            // no charging input. Use the home card's native BatteryLottieView instead.
            ProgressBar progress = session.card.findViewById(resource("id", "device_electricity_progress"));
            if (progress == null) throw new IllegalStateException("Missing native battery view");
            session.battery = new MyDevicesPanelBattery(progress, loader);
            ProbeLog.info("MYDEVICES_PANEL_BATTERY_READY");
        } catch (ReflectiveOperationException | RuntimeException error) {
            ProbeLog.failure("MYDEVICES_PANEL_BATTERY_FAILED", error);
        }
        for (String id : new String[]{"fl_connect_layout", "panel_connect_host"}) {
            View strip = body.findViewById(resource("id", id));
            if (strip != null) strip.setVisibility(View.GONE);
        }
        if (session.state != null) render(session, session.state);
        else setUnknownHint(session);
    }

    private void startData(Session session) {
        if (!session.valid() || session.body == null || session.data != null) return;
        try {
            session.data = new MyDevicesPanelData(app, session.deviceId, worker, state -> {
                if (!session.valid() || session.card == null) return;
                session.state = state;
                if (state.fresh()) knownWatch = state.snapshot();
                try { render(session, state); }
                catch (ReflectiveOperationException | RuntimeException error) { ProbeLog.failure("MYDEVICES_NATIVE_PANEL_BIND_FAILED", error); }
            });
            session.data.start();
            worker.execute(() -> {
                BluetoothDevice device = findDevice(session.deviceId);
                main.post(() -> {
                    if (!session.valid()) return;
                    session.device = device;
                    session.bluetoothReady = true;
                    if (session.bluetoothPreference != null) {
                        try { preferenceClass.getMethod("x0", boolean.class).invoke(session.bluetoothPreference, true); }
                        catch (ReflectiveOperationException error) { ProbeLog.failure("MYDEVICES_NATIVE_PANEL_ACTION_BIND_FAILED", error); }
                    }
                });
            });
            ProbeLog.info("MYDEVICES_NATIVE_PANEL_SHOWN");
        } catch (RuntimeException error) {
            session.stopData();
            if (!closed) ProbeLog.failure("MYDEVICES_NATIVE_PANEL_DATA_FAILED", error);
        }
    }

    private void render(Session session, MyDevicesPanelData.State state) throws ReflectiveOperationException {
        MyDevicesCardCodec.CardSnapshot snap = state.snapshot();
        call(session.card, "setDeviceName", new Class<?>[]{String.class}, MyDevicesCardCodec.sanitizeDisplayName(snap.watchName()));
        Class<?> connectType = connected.getClass();
        call(session.card, "setConnectStatus", new Class<?>[]{connectType}, state.fresh() && snap.connected() ? connected : disconnected);
        call(session.card, "setBatteryPower", new Class<?>[]{int.class}, state.fresh() && snap.connected() ? snap.batteryPercent() : -1);
        if (session.battery != null) {
            try { session.battery.render(snap, state.fresh()); }
            catch (ReflectiveOperationException | RuntimeException error) {
                session.stopBattery();
                ProbeLog.failure("MYDEVICES_PANEL_BATTERY_FAILED", error);
            }
        }
        if (!state.fresh()) setUnknownHint(session);
        else {
            View hint = session.body.findViewById(resource("id", "device_not_connected_hint_id"));
            if (hint != null) setHintText(hint, "未连接");
        }
        if (session.image != null && state.image() != null) session.image.setImageBitmap(state.image());
    }

    private void setUnknownHint(Session session) {
        View hint = session.body.findViewById(resource("id", "device_not_connected_hint_id"));
        if (hint != null) setHintText(hint, "状态待更新");
    }
    private static void setHintText(View view, String text) {
        if (view instanceof TextView label) label.setText(text);
        else if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) setHintText(group.getChildAt(i), text);
    }

    private Session sessionFor(Activity activity) {
        if (!ready || closed || !enabled.getAsBoolean()) return null;
        Intent intent = activity.getIntent();
        String ticket = intent == null ? null : intent.getStringExtra(TICKET);
        if (ticket == null && intent != null) {
            // Verified PluginPanelHostActivity.b0/c0 keys. Do not match by watch
            // name, brand or WATCH type: other native devices must stay native.
            String id = MyDevicesPanelIdentity.resolve(intent.getStringExtra("device_id"),
                    intent.getStringExtra("device_mac_info"), knownWatch);
            if (id != null) {
                ticket = newRequest(id);
                if (ticket != null) {
                    intent.putExtra(TICKET, ticket);
                    ProbeLog.info("MYDEVICES_NATIVE_PANEL_ADOPTED route=HOST_ACTIVITY");
                }
            }
        }
        Session existing = sessions.get(activity);
        if (existing != null && existing.ticket.equals(ticket)) return existing;
        if (ticket == null) { if (existing != null) release(activity); return null; }
        Request request = requests.get(ticket);
        if (request == null || SystemClock.elapsedRealtime() - request.created() > 30_000L) return null;
        if (existing != null) release(activity);
        Session session = new Session(activity, ticket, request.deviceId());
        sessions.put(activity, session);
        return session;
    }

    boolean open(Context context, String deviceId) {
        if (!ready || closed || !enabled.getAsBoolean()) return false;
        String id = MyDevicesPanelIdentity.resolve(deviceId, null, knownWatch);
        if (id == null) return false;
        String ticket = newRequest(id);
        if (ticket == null) return false;
        try {
            context.startActivity(new Intent().setClassName(app.getPackageName(), HOST)
                    .putExtra(TICKET, ticket).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return true;
        } catch (RuntimeException error) {
            requests.remove(ticket);
            ProbeLog.failure("MYDEVICES_NATIVE_PANEL_LAUNCH_FAILED", error);
            return false;
        }
    }

    private String newRequest(String deviceId) {
        long now = SystemClock.elapsedRealtime();
        requests.entrySet().removeIf(entry -> now - entry.getValue().created() > 30_000L);
        if (requests.size() >= 16) return null;
        String ticket = UUID.randomUUID().toString();
        requests.put(ticket, new Request(deviceId, now));
        return ticket;
    }

    private void loadKnownWatch() {
        try {
            SharedPreferences prefs = app.getSharedPreferences(
                    BuildConfig.APPLICATION_ID + ".mydevices_card_cache_v1", Context.MODE_PRIVATE);
            MyDevicesCardCodec.CardSnapshot snapshot = new MyDevicesCardCodec.CardSnapshot(
                    prefs.getString("deviceId", ""), prefs.getString("watchName", ""),
                    prefs.getString("mac", ""), false, -1, false, prefs.getLong("updatedAt", 0));
            if (!closed && knownWatch == null && snapshot.valid()) knownWatch = snapshot;
        } catch (RuntimeException error) {
            ProbeLog.failure("MYDEVICES_PANEL_IDENTITY_CACHE_FAILED", error);
        }
    }

    private void startIdentityUpdates() {
        identityReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (closed || intent == null || !MyDevicesWire.ACTION_SYNC.equals(intent.getAction())) return;
                int uid = getSentFromUid();
                String pkg = getSentFromPackage();
                if (uid < 0 || !TargetProfile.HEALTH.packageName.equals(pkg)
                        || intent.getComponent() != null
                        || !TargetProfile.MY_DEVICES.packageName.equals(intent.getPackage())
                        || (intent.getFlags() & Intent.FLAG_RECEIVER_REGISTERED_ONLY) == 0) return;
                Intent copy = new Intent(intent);
                PendingResult pending = goAsync();
                try {
                    worker.execute(() -> {
                        try {
                            if (closed || !SenderVerifier.verifyReminderSender(app, TargetProfile.HEALTH, uid, pkg)) return;
                            MyDevicesCardCodec.CardSnapshot snapshot = MyDevicesWire.fromSyncIntent(copy);
                            if (snapshot != null) knownWatch = snapshot;
                        } catch (RuntimeException error) {
                            ProbeLog.failure("MYDEVICES_PANEL_IDENTITY_SYNC_FAILED", error);
                        } finally { pending.finish(); }
                    });
                } catch (RuntimeException stopped) { pending.finish(); }
            }
        };
        try {
            app.registerReceiver(identityReceiver, new IntentFilter(MyDevicesWire.ACTION_SYNC), Context.RECEIVER_EXPORTED);
        } catch (RuntimeException error) {
            identityReceiver = null;
            ProbeLog.failure("MYDEVICES_PANEL_IDENTITY_SUBSCRIBE_FAILED", error);
        }
        worker.execute(() -> {
            loadKnownWatch();
            if (!closed) MyDevicesWire.requestPullFromHealth(app);
        });
    }

    private void release(Activity activity) {
        Session session = sessions.remove(activity);
        if (session == null) return;
        session.stopData();
        session.stopBattery();
        requests.remove(session.ticket);
        panels.entrySet().removeIf(entry -> entry.getValue() == session);
        links.entrySet().removeIf(entry -> entry.getValue() == session);
    }

    private Class<?> load(String name) throws ClassNotFoundException {
        Class<?> type = Class.forName(name, false, loader);
        if (type.getClassLoader() != loader) throw new ClassNotFoundException("Native panel defining loader changed");
        return type;
    }
    private int resource(String type, String name) {
        int id = app.getResources().getIdentifier(name, type, app.getPackageName());
        if (id == 0) throw new IllegalStateException("Missing native panel resource");
        return id;
    }
    private static Object call(Object target, String name, Class<?>[] types, Object... args) throws ReflectiveOperationException {
        return target.getClass().getMethod(name, types).invoke(target, args);
    }
    private XposedInterface.HookBuilder hook(Method method) {
        XposedInterface.HookBuilder builder = module.hook(method);
        if (module.getApiVersion() >= XposedInterface.API_102) builder.setId("mydevices.native.panel." + method.getDeclaringClass().getSimpleName() + "." + method.getName());
        return builder;
    }
    private static Object proxyObject(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> args != null && args.length == 1 && proxy == args[0];
            case "toString" -> "WatchLinkNativePanelAdapter";
            default -> null;
        };
    }
    // MyDevices owns the permission, not the module manifest. Check its grant and handle revocation.
    @android.annotation.SuppressLint("MissingPermission")
    private BluetoothDevice findDevice(String id) {
        if (id == null || id.isEmpty()) return null;
        try {
            // This lookup executes under MyDevices' UID. Missing access falls back to Bluetooth settings.
            if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                ProbeLog.info("MYDEVICES_PANEL_DEVICE_LOOKUP_FAILED reason=PERMISSION_DENIED");
                return null;
            }
            BluetoothManager manager = app.getSystemService(BluetoothManager.class);
            if (manager == null || manager.getAdapter() == null) return null;
            for (BluetoothDevice device : manager.getAdapter().getBondedDevices()) {
                if (id.equals(MyDevicesCardCodec.syntheticDeviceId(device.getAddress(), null))) return device;
            }
        } catch (RuntimeException error) {
            ProbeLog.failure("MYDEVICES_PANEL_DEVICE_LOOKUP_FAILED", error);
        }
        return null;
    }

    private void openBluetooth(Activity activity, BluetoothDevice device) {
        if (device != null) {
            // Exact native BtDetailPageFragment.H(String) contract, MyDevices 17.25.15;
            // WirelessSettings 17.6.5 receives Bundle["device"] in its profile fragment.
            Bundle args = new Bundle();
            args.putParcelable("device", device);
            try {
                activity.startActivity(new Intent("wireless.settings.DEVICE_PROFILES_SETTINGS")
                        .setPackage("com.oplus.wirelesssettings")
                        .putExtra(":settings:show_fragment_args", args));
                activity.finish();
                return;
            } catch (RuntimeException error) {
                ProbeLog.failure("MYDEVICES_PANEL_BLUETOOTH_DETAIL_FALLBACK", error);
            }
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
            activity.finish();
        } catch (RuntimeException error) { failed(activity, error); }
    }

    private void openApp(Activity activity, String pkg) {
        try {
            Intent intent = app.getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent != null) activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            else activity.startIntentSender(app.getPackageManager().getLaunchIntentSenderForPackage(pkg), null, 0, 0, 0);
            activity.finish();
        } catch (RuntimeException | IntentSender.SendIntentException error) { failed(activity, error); }
    }

    private void failed(Activity activity, Exception error) {
        ProbeLog.failure("MYDEVICES_PANEL_ACTION_FAILED", error);
        Toast.makeText(activity, "无法打开目标页面，请确认应用已安装并启用", Toast.LENGTH_SHORT).show();
    }


    @Override public void close() {
        closed = true;
        ready = false;
        requests.clear();
        if (identityReceiver != null) {
            try { app.unregisterReceiver(identityReceiver); } catch (RuntimeException ignored) {}
            identityReceiver = null;
        }
        worker.shutdown();
        // Keep scoped fragment hooks until native destruction has completed; their parent
        // lifecycle adapter must still be present while the framework tears down the sheets.
        main.post(() -> {
            for (Activity activity : new ArrayList<>(sessions.keySet())) {
                Session session = sessions.get(activity);
                if (session != null) session.stopData();
                activity.finish();
            }
            main.post(() -> {
                for (Activity activity : new ArrayList<>(sessions.keySet())) release(activity);
                for (XposedInterface.HookHandle hook : hooks) hook.unhook();
                hooks.clear();
            });
        });
    }
}

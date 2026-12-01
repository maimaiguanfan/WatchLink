package io.github.watchlink.xposed;

import android.app.Activity;
import android.content.Context;
import android.content.IntentSender;
import android.os.Bundle;
import android.os.SystemClock;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import androidx.annotation.RequiresApi;
import io.github.libxposed.api.XposedInterface;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.alarm.probe.TargetProfile;
import io.github.watchlink.mydevices.MyDevicesCardCodec;
import io.github.watchlink.mydevices.MyDevicesTapGesture;
import io.github.watchlink.setup.WatchLinkPrefs;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.WeakHashMap;

/**
 * Lightweight UI-process bridge for com.heytap.mydevices:cards (which hosts DeviceCardHomeActivity
 * and HomeCardView). Virtual watch taps open a native host bottom sheet with three destinations.
 * Opening the panel never starts the WatchLink app process.
 */
@RequiresApi(34)
final class MyDevicesCardsUiBridge {
    private static final String VIRTUAL_PKG = BuildConfig.APPLICATION_ID;
    private static final String HOME_CARD_VIEW_CLASS =
            "com.oplus.mydevices.deviceui.devicecard.view.homecard.HomeCardView";

    private final XposedInterface module;
    private final ClassLoader loader;
    private final Context app;
    private final SharedPreferences remotePrefs;
    private final List<XposedInterface.HookHandle> handles = new ArrayList<>();

    private volatile boolean active = true;
    private MyDevicesWatchPanel panel;
    private final Map<View, MyDevicesTapGesture> tapGestures =
            Collections.synchronizedMap(new WeakHashMap<>());

    MyDevicesCardsUiBridge(XposedInterface module, ClassLoader loader, Context app, SharedPreferences remotePrefs) {
        this.module = module;
        this.loader = loader;
        this.app = app.getApplicationContext();
        this.remotePrefs = remotePrefs;
    }

    void install() {
        panel = new MyDevicesWatchPanel(module, loader, app, () -> active && isCardEnabled());
        installQuickAppTap();
        installDesktopTap();
        installDesktopProviderTap();
        try {
            Class<?> homeCardCls = Class.forName(HOME_CARD_VIEW_CLASS, false, loader);
            Method dispatchTouch = homeCardCls.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
            int touchSlop = ViewConfiguration.get(app).getScaledTouchSlop();
            XposedInterface.HookBuilder builder = module.hook(dispatchTouch);
            if (module.getApiVersion() >= XposedInterface.API_102) {
                builder.setId("mydevices.cards.tap");
            }
            XposedInterface.HookHandle h = builder.intercept(chain -> {
                Object target = chain.getThisObject();
                Object rawEv = chain.getArg(0);
                if (!(target instanceof View view) || !(rawEv instanceof MotionEvent ev)) {
                    return chain.proceed();
                }
                if (!active || !isCardEnabled() || !isWatchLinkCardView(view)) {
                    tapGestures.remove(view);
                    return chain.proceed();
                }
                MyDevicesTapGesture gesture = tapGestures.computeIfAbsent(view,
                        ignored -> new MyDevicesTapGesture(touchSlop));
                int action = ev.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    gesture.down(ev.getDownTime(), ev.getX(), ev.getY(), findDeviceId(view));
                } else if (action == MotionEvent.ACTION_MOVE) {
                    gesture.move(ev.getX(), ev.getY(), ev.getPointerCount());
                } else if (action == MotionEvent.ACTION_CANCEL
                        || action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
                    gesture.cancel();
                } else if (action == MotionEvent.ACTION_UP) {
                    String deviceId = findDeviceId(view);
                    long now = SystemClock.uptimeMillis();
                    if (gesture.up(ev.getDownTime(), ev.getEventTime(), now, ev.getX(), ev.getY(),
                            ev.getPointerCount(), deviceId, ViewConfiguration.getLongPressTimeout())) {
                        // 17.25.15: native dispatch feeds GestureDetector, cancels its
                        // longPressRunnable and resets the press animation on CANCEL.
                        // Complete that path BEFORE launching. Do not feed UP as well:
                        // it could invoke the native click and open a second panel.
                        MotionEvent cancel = MotionEvent.obtain(ev);
                        try {
                            cancel.setAction(MotionEvent.ACTION_CANCEL);
                            chain.proceed(new Object[]{cancel});
                        } finally { cancel.recycle(); }
                        if (gesture.canLaunch(now) && openPanel(view.getContext(), "HOME", deviceId)) {
                            gesture.launched(now);
                        }
                        // The native gesture has ended, even if launching failed or
                        // this was a debounced tap. Never replay its original UP.
                        return Boolean.TRUE;
                    }
                }
                return chain.proceed();
            });
            synchronized (handles) {
                handles.add(h);
            }
            ProbeLog.info("MYDEVICES_CARD_HOOK_READY route=HOME");
        } catch (Throwable error) {
            ProbeLog.failure("MYDEVICES_CARD_HOOK_FAILED route=HOME", error);
        }
    }

    void close() {
        active = false;
        tapGestures.clear();
        if (panel != null) panel.close();
        synchronized (handles) {
            for (XposedInterface.HookHandle h : handles) {
                try { h.unhook(); } catch (RuntimeException ignored) {}
            }
            handles.clear();
        }
    }

    private boolean isCardEnabled() {
        if (remotePrefs == null) return false;
        try {
            return remotePrefs.getBoolean(WatchLinkPrefs.KEY_MYDEVICES_CARD_ENABLED, false);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private String tapTarget() {
        if (remotePrefs == null) return WatchLinkPrefs.TAP_TARGET_HEALTH;
        try {
            return WatchLinkPrefs.normalizeTapTarget(
                    remotePrefs.getString(WatchLinkPrefs.KEY_MYDEVICES_TAP_TARGET, WatchLinkPrefs.TAP_TARGET_HEALTH));
        } catch (RuntimeException ignored) {
            return WatchLinkPrefs.TAP_TARGET_HEALTH;
        }
    }

    /**
     * MyDevices 17.25.15 classes.dex, :cards, host PackageReady classloader.
     * The Quick App desktop card calls jumpDeviceDetail with Bundle["deviceId"].
     * Its normal handler needs an OEM ICardCapabilityProvider; virtual watches have none.
     * Preserve the provider's public call dispatch and its empty-Bundle response contract.
     */
    private void installQuickAppTap() {
        try {
            Class<?> provider = Class.forName(
                    "com.oplus.mydevices.quickapp.provider.DeviceQuickAppCardWidgetProvider", false, loader);
            Method jump = provider.getDeclaredMethod("handleJumpDeviceDetail", String.class, Bundle.class);
            if (jump.getReturnType() != Bundle.class) throw new NoSuchMethodException("Quick App response changed");
            XposedInterface.HookBuilder builder = module.hook(jump);
            if (module.getApiVersion() >= XposedInterface.API_102) builder.setId("mydevices.cards.quickapp.tap");
            XposedInterface.HookHandle handle = builder.intercept(chain -> {
                if (active && chain.getArg(1) instanceof Bundle extras) {
                    try {
                        if (isVirtualDeviceId(extras.getString("deviceId"))) {
                            boolean enabled = isCardEnabled();
                            ProbeLog.info("MYDEVICES_CARD_TAP_RECEIVED route=QUICK_APP enabled=" + enabled);
                            if (enabled && openPanel(app, "QUICK_APP", extras.getString("deviceId"))) {
                                return new Bundle();
                            }
                        }
                    } catch (RuntimeException error) {
                        ProbeLog.failure("MYDEVICES_CARD_TAP_FAILED route=QUICK_APP", error);
                    }
                }
                return chain.proceed();
            });
            synchronized (handles) { handles.add(handle); }
            ProbeLog.info("MYDEVICES_CARD_HOOK_READY route=QUICK_APP");
        } catch (Throwable error) {
            ProbeLog.failure("MYDEVICES_CARD_HOOK_FAILED route=QUICK_APP", error);
        }
    }

    /** MyDevices 17.25.15, classes4.dex: onCreate -> F(IDevice, CardSpec, int).
     * Desktop widgets use this foreground trampoline, never HomeCardView touch dispatch.
     * Resolve by the unique parameter signature to tolerate method-name obfuscation.
     */
    private void installDesktopTap() {
        try {
            Class<?> activity = Class.forName(
                    "com.oplus.mydevices.remotecards.quickcardTmpActivity.QuickCardTmpActivity", false, loader);
            Class<?> device = Class.forName(
                    "com.oplus.mydevices.domain.ports.device.IDevice", false, loader);
            Class<?> spec = Class.forName(
                    "com.oplus.mydevices.domain.entities.model.CardSpec", false, loader);
            Method getId = device.getMethod("getMyDeviceId");
            Method tap = null;
            for (Method method : activity.getDeclaredMethods()) {
                if (method.getReturnType() == void.class
                        && java.util.Arrays.equals(method.getParameterTypes(),
                                new Class<?>[]{device, spec, int.class})) {
                    if (tap != null) throw new NoSuchMethodException("Ambiguous desktop tap");
                    tap = method;
                }
            }
            if (tap == null) throw new NoSuchMethodException("Missing desktop tap");
            XposedInterface.HookBuilder builder = module.hook(tap);
            if (module.getApiVersion() >= XposedInterface.API_102) builder.setId("mydevices.cards.desktop.tap");
            XposedInterface.HookHandle handle = builder.intercept(chain -> {
                if (active && isCardEnabled() && chain.getArg(0) != null) {
                    try {
                        Object id = getId.invoke(chain.getArg(0));
                        if (isVirtualDeviceId(id) && chain.getThisObject() instanceof Activity ctx
                                && openPanel(ctx, "DESKTOP_ACTIVITY", (String) id)) {
                            // The original onCreate finishes its trampoline after this method returns.
                            return null;
                        }
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        ProbeLog.failure("MYDEVICES_CARD_TAP_FAILED route=DESKTOP_ACTIVITY", error);
                    }
                }
                return chain.proceed();
            });
            synchronized (handles) { handles.add(handle); }
            ProbeLog.info("MYDEVICES_CARD_HOOK_READY route=DESKTOP_ACTIVITY");
        } catch (Throwable error) {
            ProbeLog.failure("MYDEVICES_CARD_HOOK_FAILED route=DESKTOP_ACTIVITY", error);
        }
    }

    /** Provider-based startPanel is a separate desktop entry in classes.dex.
     * Do not intercept clickRemoteCard: that event only records statistics.
     */
    private void installDesktopProviderTap() {
        try {
            Class<?> provider = Class.forName(
                    "com.oplus.mydevices.remotecards.provider.DeviceCardWidgetProvider", false, loader);
            Method call = provider.getDeclaredMethod("processCall", String.class, String.class, Bundle.class);
            XposedInterface.HookBuilder builder = module.hook(call);
            if (module.getApiVersion() >= XposedInterface.API_102) builder.setId("mydevices.cards.desktop.provider");
            XposedInterface.HookHandle handle = builder.intercept(chain -> {
                if (active && isCardEnabled()
                        && "com.oplus.mydevices.startPanel".equals(chain.getArg(0))
                        && chain.getArg(2) instanceof Bundle extras) {
                    try {
                        if (isVirtualDeviceId(extras.getString("com.oplus.cardparser.params.deviceId"))
                                && openPanel(app, "DESKTOP_PROVIDER", extras.getString("com.oplus.cardparser.params.deviceId"))) return null;
                    } catch (RuntimeException error) {
                        ProbeLog.failure("MYDEVICES_CARD_TAP_FAILED route=DESKTOP_PROVIDER", error);
                    }
                }
                return chain.proceed();
            });
            synchronized (handles) { handles.add(handle); }
            ProbeLog.info("MYDEVICES_CARD_HOOK_READY route=DESKTOP_PROVIDER");
        } catch (Throwable error) {
            ProbeLog.failure("MYDEVICES_CARD_HOOK_FAILED route=DESKTOP_PROVIDER", error);
        }
    }

    private static boolean isVirtualDeviceId(Object id) {
        return id instanceof String value && value.startsWith(MyDevicesCardCodec.DEVICE_ID_PREFIX);
    }

    private boolean openPanel(Context context, String route, String deviceId) {
        if (panel != null && panel.open(context, deviceId)) return true;
        // Future incompatible host versions retain the previously configured direct launch.
        ProbeLog.info("MYDEVICES_PANEL_UNAVAILABLE route=" + route);
        return launchConfiguredTapTarget(context, route);
    }

    private static String findDeviceId(Object view) {
        // HomeCardView stores its bound device ID as a String (17.25.15, field j).
        for (Field field : view.getClass().getDeclaredFields()) {
            if (field.getType() != String.class) continue;
            try {
                field.setAccessible(true);
                Object value = field.get(view);
                if (isVirtualDeviceId(value)) return (String) value;
            } catch (ReflectiveOperationException | RuntimeException ignored) {}
        }
        return null;
    }

    private boolean launchConfiguredTapTarget(Context context, String route) {
        String pkg = WatchLinkPrefs.TAP_TARGET_WATCHLINK.equals(tapTarget())
                ? BuildConfig.APPLICATION_ID : TargetProfile.HEALTH.packageName;
        try {
            Intent launch = app.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(launch);
            } else {
                // Public API 33+: works even when the host cannot query the target package.
                IntentSender sender = app.getPackageManager().getLaunchIntentSenderForPackage(pkg);
                context.startIntentSender(sender, null, 0, 0, 0);
            }
            ProbeLog.info("MYDEVICES_CARD_TAP_DISPATCHED route=" + route + " target=" + pkg);
            return true;
        } catch (RuntimeException | IntentSender.SendIntentException error) {
            ProbeLog.failure("MYDEVICES_CARD_TAP_FAILED route=" + route + " target=" + pkg, error);
            return false;
        }
    }

    private static boolean isWatchLinkCardView(Object view) {
        for (Class<?> c = view.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(view);
                    if (v == null) continue;
                    if (v instanceof String s) {
                        if (s.startsWith(MyDevicesCardCodec.DEVICE_ID_PREFIX) || VIRTUAL_PKG.equals(s)) {
                            return true;
                        }
                    } else {
                        String typeName = v.getClass().getName();
                        if (typeName.contains("QuickCardDeviceData") || typeName.contains("DeviceInfo")
                                || typeName.contains("DeviceCard")) {
                            String text = String.valueOf(v);
                            if (text.contains(MyDevicesCardCodec.DEVICE_ID_PREFIX)
                                    || text.contains(VIRTUAL_PKG)) {
                                return true;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        return false;
    }
}

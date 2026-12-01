package io.github.watchlink.xposed;

import android.content.Context;
import android.os.SystemClock;
import androidx.annotation.RequiresApi;
import io.github.libxposed.api.XposedInterface;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.live.LiveIconRequests;
import io.github.watchlink.live.LiveWindowPayload;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** PhoneService only. Uses the defining Health loader through installer.target(). */
@RequiresApi(34)
final class HealthLiveIconSync {
    private final Context app;
    private final ScheduledExecutorService worker;
    private final AlarmObserverInstaller installer;
    private final HealthSymbolResolver.Symbols symbols;
    private final LiveIconRequests requests = new LiveIconRequests();
    private final Map<String, ScheduledFuture<?>> pending = new HashMap<>();
    private volatile Set<String> allowed = Set.of();
    private volatile boolean enabled;
    private boolean available;
    private boolean closed;
    private long generation;
    private XposedInterface.HookHandle hook;
    private Method singleton, send;

    HealthLiveIconSync(Context app, ScheduledExecutorService worker, AlarmObserverInstaller installer,
                       HealthSymbolResolver.Symbols symbols) {
        this.app = app;
        this.worker = worker;
        this.installer = installer;
        this.symbols = symbols;
    }

    synchronized void enabled(boolean value) {
        if (closed || enabled == value) return;
        enabled = value;
        if (!value) { reset(); unhook(); return; }
        available = false;
        try {
            if (symbols == null || symbols.iconPushMgrClass().isEmpty()) {
                ProbeLog.info("HEALTH_LIVE_ICON_SYNC result=UNAVAILABLE reason=SYMBOLS");
                return;
            }
            Class<?> owner = installer.target(symbols.iconPushMgrClass());
            Method factory = null;
            for (Method method : owner.getDeclaredMethods()) {
                if (Modifier.isPublic(method.getModifiers()) && Modifier.isStatic(method.getModifiers())
                        && method.getParameterCount() == 0 && method.getReturnType() == owner) {
                    if (factory != null) throw new NoSuchMethodException("ambiguous icon singleton");
                    factory = method;
                }
            }
            if (factory == null) throw new NoSuchMethodException("icon singleton");
            Method cloud = owner.getDeclaredMethod(symbols.iconCloudListMethod());
            send = owner.getDeclaredMethod(symbols.iconSendSingleMethod(), String.class);
            if (cloud.getReturnType() != Set.class || Modifier.isStatic(cloud.getModifiers())
                    || send.getReturnType() != void.class || Modifier.isStatic(send.getModifiers())) throw new NoSuchMethodException("icon shape");
            singleton = factory;
            singleton.setAccessible(true);
            send.setAccessible(true);
            hook = installer.intercept("health.live.icon.cloud_list", cloud, chain -> {
                Object original = chain.proceed();
                Set<String> snapshot = allowed;
                if (!enabled || snapshot.isEmpty() || !(original instanceof Set<?> base)) return original;
                Set<Object> merged = new HashSet<>(base);
                merged.addAll(snapshot);
                return merged;
            });
            available = true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            unhook();
            ProbeLog.info("HEALTH_LIVE_ICON_SYNC result=UNAVAILABLE reason=INSTALL");
        }
    }

    synchronized void submitted(LiveWindowPayload card) {
        if (!enabled || !available || card.operation() == LiveWindowPayload.OP_CLOSE
                || card.isGameFlashback() || LiveWindowPayload.SOURCE_CLOCK_TIMER.equals(card.source())
                || LiveWindowPayload.SOURCE_TEST.equals(card.source())) return;
        String pkg = card.packageName();
        if (pkg.equals(LiveWindowPayload.DEFAULT_PACKAGE) || pkg.equals("com.huawei.health")
                || pkg.equals(BuildConfig.APPLICATION_ID)) return;
        if (!requests.begin(pkg, SystemClock.elapsedRealtime())) return;
        long ticket = generation;
        try {
            pending.put(pkg, worker.schedule(() -> trigger(pkg, ticket), 150, TimeUnit.MILLISECONDS));
        } catch (RuntimeException failure) {
            requests.complete(pkg, false, SystemClock.elapsedRealtime());
        }
    }

    private synchronized void trigger(String pkg, long ticket) {
        if (!enabled || !available || generation != ticket) return;
        pending.remove(pkg);
        boolean triggered = false;
        try {
            app.getPackageManager().getApplicationInfo(pkg, 0);
            Set<String> next = new HashSet<>(allowed);
            next.add(pkg);
            allowed = Set.copyOf(next);
            send.invoke(singleton.invoke(null), pkg);
            triggered = true;
        } catch (Exception | LinkageError failure) {
            Set<String> next = new HashSet<>(allowed);
            next.remove(pkg);
            allowed = Set.copyOf(next);
        }
        requests.complete(pkg, triggered, SystemClock.elapsedRealtime());
        ProbeLog.info("HEALTH_LIVE_ICON_SYNC result=" + (triggered ? "TRIGGERED" : "FAILED"));
    }

    synchronized void reset() {
        generation++;
        for (ScheduledFuture<?> task : pending.values()) task.cancel(false);
        pending.clear();
        allowed = Set.of();
        requests.clear();
    }

    private void unhook() {
        available = false;
        if (hook != null) {
            try { installer.releaseHook(hook); } catch (RuntimeException ignored) { }
            hook = null;
        }
        singleton = null;
        send = null;
    }

    synchronized void close() { closed = true; enabled = false; reset(); unhook(); }
}

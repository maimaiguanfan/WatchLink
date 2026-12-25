package io.github.watchlink.trim;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import io.github.libxposed.api.XposedInterface;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.setup.HealthTrimConfig;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Installs the Health UI-trim submodules in the {@code com.huawei.health} main process.
 * Ported from WristKit (GPL-3.0); configuration comes from WatchLink's RemotePreferences
 * through {@link HealthTrimConfig}, and nothing is hidden unless the user opts in.
 */
public final class HealthTrimBridge implements AutoCloseable {
    private final XposedInterface module;
    private final SharedPreferences remote;
    private final TrimConfig trimConfig = new TrimConfig();
    private final DetailSettings detailSettings = new DetailSettings(trimConfig);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<XposedInterface.HookHandle> handles = new ArrayList<>();
    private final AtomicBoolean started = new AtomicBoolean();
    private final SharedPreferences.OnSharedPreferenceChangeListener listener;
    private volatile boolean closed;
    private volatile Application application;
    private volatile Application.ActivityLifecycleCallbacks callbacks;

    public HealthTrimBridge(XposedInterface module, SharedPreferences remote) {
        this.module = module;
        this.remote = remote;
        this.listener = (prefs, key) -> {
            if (closed) return;
            if (key != null && !HealthTrimConfig.isKey(key)) return;
            reload(true);
        };
    }

    /**
     * @param existing already-created Application during a hot reload, or {@code null} on cold start
     */
    public synchronized void install(Application existing) {
        if (closed) return;
        try {
            if (remote != null) remote.registerOnSharedPreferenceChangeListener(listener);
        } catch (RuntimeException error) {
            TrimLog.failure("PREFS_LISTENER", error);
        }
        reload(false);
        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            XposedInterface.HookBuilder builder = module.hook(attach)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE);
            if (module.getApiVersion() >= XposedInterface.API_102) {
                builder.setId("health.trim.application");
            }
            handles.add(builder.intercept(chain -> {
                Object result = chain.proceed();
                if (chain.getThisObject() instanceof Application app) start(app);
                return result;
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            TrimLog.failure("BOOTSTRAP", error);
        }
        if (existing != null) start(existing);
        else scheduleApplicationFallback();
    }

    /** Some ROMs may skip the hooked Application.attach path; pick up the host Application late. */
    private void scheduleApplicationFallback() {
        main.postAtTime(() -> {
            if (closed || started.get()) return;
            try {
                Class<?> activityThread = Class.forName("android.app.ActivityThread");
                Object current = activityThread.getMethod("currentApplication").invoke(null);
                if (current instanceof Application app) start(app);
            } catch (Throwable error) {
                TrimLog.failure("BOOTSTRAP_FALLBACK", error);
            }
        }, this, SystemClock.uptimeMillis() + 1_500L);
    }

    private void start(Application app) {
        if (closed || app == null || !HealthTrimModule.HOST.equals(app.getPackageName())) return;
        if (!started.compareAndSet(false, true)) return;
        try {
            installModules(app);
        } catch (Throwable error) {
            ProbeLog.failure("HEALTH_TRIM_INSTALL_FAILED", error);
        }
    }

    private void reload(boolean notifyHost) {
        HealthTrimConfig next = HealthTrimConfig.DEFAULT;
        if (remote != null) {
            try {
                Map<String, ?> values = remote.getAll();
                next = HealthTrimConfig.read(values);
            } catch (RuntimeException error) {
                TrimLog.failure("PREFS_READ", error);
            }
        }
        trimConfig.update(next);
        TrimLog.mark(next.enabled() ? "CONFIG_ENABLED_" + next.uiEnabledCount() : "CONFIG_PAUSED");
        if (notifyHost && !closed) {
            // Settings changed while the host is alive: let open detail pages re-evaluate.
            main.postAtTime(() -> {
                if (!closed) NativeDetailRules.settingsChanged();
            }, this, SystemClock.uptimeMillis());
        }
    }

    private void installModules(Application app) {
        if (closed) return;
        ClassLoader loader = app.getClassLoader();
        trimConfig.attach(app);
        long hostVersion = hostVersion(app);
        TrimLog.mark(hostVersion == HealthTrimModule.VERIFIED_HOST_VERSION ? "HOST_EXACT" : "HOST_COMPAT");
        int ready = 0;
        if (safeInstall("NativeDetailRules", () -> NativeDetailRules.install(module))) ready++;
        if (safeInstall("HomeCardFilter", () -> new HomeCardFilter(trimConfig, detailSettings, hostVersion).install(module, loader))) ready++;
        if (safeInstall("SportPageTrim", () -> new SportPageTrim(trimConfig, hostVersion).install(module, loader))) ready++;
        if (safeInstall("DevicePageTrim", () -> new DevicePageTrim(trimConfig, hostVersion).install(module, loader))) ready++;
        if (safeInstall("MinePageTrim", () -> new MinePageTrim(trimConfig, hostVersion).install(module, loader))) ready++;
        if (safeInstall("ArkMarketingFilter", () -> new ArkMarketingFilter(detailSettings).install(module, loader))) ready++;
        if (safeInstall("WeightPageTrim", () -> WeightPageTrim.install(module, loader, detailSettings))) ready++;
        ProbeLog.info("HEALTH_TRIM_READY modules=" + ready + "/7 config=" + trimConfig.countActiveTrimRules());
        Application.ActivityLifecycleCallbacks lifecycle = new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityStarted(Activity activity) {
                try {
                    NativeDetailRules.Page page = NativeDetailRules.pageFor(activity.getClass().getName());
                    if (page != null && !closed) NativeDetailRules.attach(activity, page, detailSettings);
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void onActivityStopped(Activity activity) {
                try {
                    NativeDetailRules.detach(activity);
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
                try {
                    NativeDetailRules.remove(activity);
                } catch (Throwable ignored) {
                }
            }

            @Override public void onActivityCreated(Activity activity, android.os.Bundle state) {}
            @Override public void onActivityResumed(Activity activity) {}
            @Override public void onActivityPaused(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, android.os.Bundle state) {}
        };
        synchronized (this) {
            if (closed) return;
            application = app;
            callbacks = lifecycle;
            app.registerActivityLifecycleCallbacks(lifecycle);
        }
    }

    private static long hostVersion(Application app) {
        try {
            PackageInfo info = app.getPackageManager().getPackageInfo(HealthTrimModule.HOST, 0);
            if (info != null) {
                return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                        ? info.getLongVersionCode() : info.versionCode;
            }
        } catch (Throwable ignored) {
        }
        return -1L;
    }

    private boolean safeInstall(String name, Runnable installer) {
        if (closed) return false;
        try {
            installer.run();
            ProbeLog.info("HEALTH_TRIM_MODULE_READY " + name);
            return true;
        } catch (Throwable error) {
            ProbeLog.failure("HEALTH_TRIM_MODULE_FAILED_" + name, error);
            return false;
        }
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        Application app = application;
        Application.ActivityLifecycleCallbacks lifecycle = callbacks;
        application = null;
        callbacks = null;
        if (app != null && lifecycle != null) {
            try {
                app.unregisterActivityLifecycleCallbacks(lifecycle);
            } catch (RuntimeException ignored) {
            }
        }
        NativeDetailRules.shutdown();
        if (remote != null) {
            try {
                remote.unregisterOnSharedPreferenceChangeListener(listener);
            } catch (RuntimeException ignored) {
            }
        }
        for (XposedInterface.HookHandle handle : handles) {
            try {
                handle.unhook();
            } catch (RuntimeException ignored) {
            }
        }
        handles.clear();
        main.removeCallbacksAndMessages(this);
    }
}

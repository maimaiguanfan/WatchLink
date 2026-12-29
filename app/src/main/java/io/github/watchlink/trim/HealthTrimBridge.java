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
import io.github.watchlink.alarm.probe.SenderVerifier;
import io.github.watchlink.alarm.probe.TargetProfile;
import io.github.watchlink.setup.HealthTrimConfig;
import io.github.watchlink.trim.TrimConfig.Area;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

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
    private final EnumSet<Area> installed = EnumSet.noneOf(Area.class);
    private final Runnable refresh = () -> reload(true);
    private final SharedPreferences.OnSharedPreferenceChangeListener listener;
    private long hostVersion;
    private volatile boolean closed;
    private volatile Application application;
    private volatile Application.ActivityLifecycleCallbacks callbacks;

    public HealthTrimBridge(XposedInterface module, SharedPreferences remote) {
        this.module = module;
        this.remote = remote;
        this.listener = (prefs, key) -> {
            if (closed) return;
            if (key != null && !HealthTrimConfig.isKey(key)) return;
            // Apply the full snapshot once on the UI thread, even for a multi-key preset.
            main.removeCallbacks(refresh);
            main.postAtTime(refresh, this, SystemClock.uptimeMillis());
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
        if (!trimConfig.hasRules()) return;
        if (existing != null) {
            start(existing);
            return;
        }
        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            XposedInterface.HookBuilder builder = module.hook(attach)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE);
            if (module.getApiVersion() >= XposedInterface.API_102) {
                builder.setId("health.trim.application");
            }
            handles.add(builder.intercept(chain -> {
                Object result = chain.proceed();
                if (!closed && chain.getThisObject() instanceof Application app) {
                    // Class resolution and package queries must run outside Application.attach.
                    main.postAtTime(() -> start(app), this, SystemClock.uptimeMillis());
                }
                return result;
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            TrimLog.failure("BOOTSTRAP", error);
        }
        scheduleApplicationFallback();
    }

    /** Some ROMs may skip the hooked Application.attach path; pick up the host Application late. */
    private void scheduleApplicationFallback() {
        main.postAtTime(() -> {
            if (closed || application != null || !trimConfig.hasRules()) return;
            try {
                Class<?> activityThread = Class.forName("android.app.ActivityThread");
                Object current = activityThread.getMethod("currentApplication").invoke(null);
                if (current instanceof Application app) start(app);
            } catch (Throwable error) {
                TrimLog.failure("BOOTSTRAP_FALLBACK", error);
            }
        }, this, SystemClock.uptimeMillis() + 1_500L);
    }

    private synchronized void start(Application app) {
        if (closed || app == null || application != null || !trimConfig.hasRules()) return;
        try {
            if (!SenderVerifier.verifyReminderSender(app, TargetProfile.HEALTH,
                    android.os.Process.myUid(), app.getPackageName())) {
                TrimLog.mark("UNSUPPORTED_HOST");
                return;
            }
            application = app;
            trimConfig.attach(app);
            hostVersion = hostVersion(app);
            TrimLog.mark(hostVersion == HealthTrimModule.VERIFIED_HOST_VERSION ? "HOST_EXACT" : "HOST_COMPAT");
            installModules(app);
        } catch (Throwable error) {
            ProbeLog.failure("HEALTH_TRIM_INSTALL_FAILED", error);
        }
    }

    private synchronized void reload(boolean notifyHost) {
        if (closed) return;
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
        if (notifyHost) {
            if (application != null) installModules(application);
            else if (trimConfig.hasRules()) scheduleApplicationFallback();
            if (trimConfig.active(Area.DETAIL)) NativeDetailRules.settingsChanged();
            else if (callbacks != null) NativeDetailRules.shutdown();
        }
    }

    private void installModules(Application app) {
        ClassLoader loader = app.getClassLoader();
        install(Area.DETAIL, NativeDetailRules::install);
        install(Area.HOME, hooks -> new HomeCardFilter(trimConfig, detailSettings, hostVersion).install(hooks, loader));
        install(Area.SPORT, hooks -> new SportPageTrim(trimConfig, hostVersion).install(hooks, loader));
        install(Area.DEVICE, hooks -> new DevicePageTrim(trimConfig, hostVersion).install(hooks, loader));
        install(Area.MINE, hooks -> new MinePageTrim(trimConfig, hostVersion).install(hooks, loader));
        install(Area.ARK, hooks -> new ArkMarketingFilter(detailSettings).install(hooks, loader));
        install(Area.WEIGHT, hooks -> WeightPageTrim.install(hooks, loader, detailSettings));
        ProbeLog.info("HEALTH_TRIM_READY modules=" + installed.size() + "/7 config=" + trimConfig.countActiveTrimRules());
        if (!trimConfig.active(Area.DETAIL) || callbacks != null) return;
        Application.ActivityLifecycleCallbacks lifecycle = new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityStarted(Activity activity) {
                try {
                    NativeDetailRules.Page page = NativeDetailRules.pageFor(activity.getClass().getName());
                    if (page != null && !closed && trimConfig.active(Area.DETAIL)) {
                        NativeDetailRules.attach(activity, page, detailSettings);
                    }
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
        app.registerActivityLifecycleCallbacks(lifecycle);
        callbacks = lifecycle;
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

    private void install(Area area, Consumer<Hooks> installer) {
        if (closed || !trimConfig.active(area) || !installed.add(area)) return;
        try {
            installer.accept(new Hooks(area));
            ProbeLog.info("HEALTH_TRIM_MODULE_READY " + area);
        } catch (Throwable error) {
            ProbeLog.failure("HEALTH_TRIM_MODULE_FAILED_" + area, error);
        }
    }

    /** All UI hooks share the same lifecycle and bypass their callbacks once disabled. */
    final class Hooks {
        private final Area area;
        private int sequence;

        Hooks(Area area) {
            this.area = area;
        }

        void hook(Executable target, XposedInterface.Hooker hooker) {
            ClassLoader defining = target.getDeclaringClass().getClassLoader();
            if (closed || Modifier.isAbstract(target.getModifiers())
                    || (defining != application.getClassLoader() && defining != Application.class.getClassLoader())) {
                return;
            }
            XposedInterface.HookBuilder builder = module.hook(target)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE);
            if (module.getApiVersion() >= XposedInterface.API_102) {
                builder.setId("health.trim." + area + "." + sequence++);
            }
            handles.add(builder.intercept(chain -> closed || !trimConfig.active(area)
                    ? chain.proceed() : hooker.intercept(chain)));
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
        main.removeCallbacksAndMessages(this);
        Runnable cleanup = () -> {
            trimConfig.update(HealthTrimConfig.DEFAULT);
            trimConfig.clearObservers();
            NativeDetailRules.shutdown();
        };
        if (Looper.myLooper() == Looper.getMainLooper()) cleanup.run();
        else main.post(cleanup);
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
    }
}

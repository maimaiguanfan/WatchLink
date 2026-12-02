package io.github.watchlink.xposed;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.SystemClock;
import io.github.watchlink.setup.HealthPurificationConfig;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Executes only in Health; native WorkManager/AlarmManager keep ownership of persistent schedules. */
final class HealthPurificationScheduling implements AutoCloseable {
    private static final String STEP_COUNTER = "health.compact.a.LogicalStepCounter";
    private final HealthPurificationBridge host;
    private volatile Set<String> unusedWidgets = Set.of();
    private volatile long nativeTokenDelay;
    private final ThreadLocal<Boolean> rearmingToken = new ThreadLocal<>();
    private ScheduledFuture<?> widgetCheck;
    private final Set<Handler> sensorHandlers = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private boolean cloudHookReady;
    private boolean tokenHookReady;
    private volatile Object successfulWork;
    private final HealthWorkOperationQueue operations = new HealthWorkOperationQueue();
    private final java.util.Map<String, HealthPurificationBridge.CheckedAction> actions = new java.util.HashMap<>();
    private final ThreadLocal<java.util.List<java.util.concurrent.Future<?>>> captured = new ThreadLocal<>();
    private ScheduledFuture<?> batchTask;
    private long retrySeconds = 30;
    private static final String JOURNAL = "work_ack_v1_1700010330_";

    HealthPurificationScheduling(HealthPurificationBridge host) { this.host = host; }

    void install() {
        host.attempt("WORK_RESULT", () -> {
            Class<?> future = host.type("androidx.work.impl.utils.futures.SettableFuture");
            Object done = future.getMethod("create").invoke(null);
            Object result = host.type("androidx.work.ListenableWorker$Result").getMethod("success").invoke(null);
            future.getMethod("set", Object.class).invoke(done, result);
            successfulWork = done;
        });
        for (String name : workerClasses()) {
            host.attempt("WORKER_" + name, () -> host.intercept(name, "startRemoteWork",
                    host.type("com.google.common.util.concurrent.ListenableFuture"), "worker." + name, chain -> {
                        if (successfulWork != null && HealthPurificationPolicy.skipWorker(name, host.config, unusedWidgets)) {
                            host.hit("worker." + name);
                            return successfulWork;
                        }
                        return chain.proceed();
                    }));
        }
        host.attempt("CLOUD_INTERVAL", () -> {
            var builder = host.type("androidx.work.PeriodicWorkRequest$Builder");
            host.add(builder.getDeclaredConstructor(Class.class, long.class, TimeUnit.class), "cloud.interval", chain -> {
                Object workerClass = chain.getArg(0);
                if (host.config.throttlePeriodic() && workerClass instanceof Class<?> cls
                        && cls.getClassLoader() == host.loader && HealthPurificationPolicy.CLOUD_WORKER.equals(cls.getName())) {
                    Object[] args = chain.getArgs().toArray();
                    args[1] = (long) host.config.cloudHours();
                    args[2] = TimeUnit.HOURS;
                    host.hit("cloud_interval");
                    return chain.proceed(args);
                }
                return chain.proceed();
            }, true);
            cloudHookReady = true;
        });
        host.attempt("TOKEN_INTERVAL", () -> {
            host.intercept(HealthPurificationPolicy.TOKEN_MANAGER, "timedRefreshAt", void.class, "token.interval", chain -> {
                long deadline = (Long) chain.getArg(0);
                long now = System.currentTimeMillis();
                if (!Boolean.TRUE.equals(rearmingToken.get()) && deadline > now) {
                    long delta = deadline - now;
                    nativeTokenDelay = delta;
                    host.execute(() -> {
                        if (host.local != null) host.local.edit().putLong("native_token_delay", delta).apply();
                    });
                }
                long adjusted = HealthPurificationPolicy.tokenDeadline(deadline, now, host.config);
                if (adjusted == deadline) return chain.proceed();
                Object[] args = chain.getArgs().toArray();
                args[0] = adjusted;
                host.hit("token_interval");
                return chain.proceed(args);
            }, long.class);
            tokenHookReady = true;
        });
        host.attempt("STEP_WORK_INIT", () -> host.suppress(HealthPurificationPolicy.STEP_MANAGER, "a",
                "step.work.init", () -> host.config.throttlePeriodic()));
        installWidgetInit("com.huawei.health.ui.notification.utils.MenstrualWidgetWorkManager", "e", "com.huawei.health.ui.widget.MenstrualCycleWidgetProvider");
        installWidgetInit("com.huawei.health.ui.notification.utils.DietRecordWidgetWorkManager", "b", "com.huawei.health.ui.widget.DietRecordWidgetProvider");
        installWidgetInit("com.huawei.health.util.DrinkWaterWidgetWorkManager", "c", "com.huawei.health.ui.widget.DrinkWaterWidgetProvider");
        host.attempt("WIDGET_XIAOMI", () -> host.suppress("com.huawei.health.ui.notification.utils.XiaomiWidgetWorkManager",
                "a", "widget.xiaomi.init", () -> host.isDaemon && host.config.throttlePeriodic()
                        && unusedWidgets.contains("com.huawei.health.ui.widget.XiaomiWidgetProvider"), boolean.class));
        // These alarms restart the PHONE step sensor, despite their UPLOAD_STATICS name.
        for (String name : List.of("a", "e")) host.attempt("STEP_ALARM", () ->
                host.suppress("com.huawei.health.manager.util.UploadStaticAlarmUtil", name,
                        "step.alarm." + name, () -> host.config.throttlePeriodic(), Context.class, long.class));
        if (host.isDaemon) {
            installSensorStart("health.compact.a.StandStepCounter", "b");
            // ExtendStepCounter itself is abstract; hook only the APK's concrete implementations.
            for (String implementation : List.of(
                    "com.huawei.health.connectivity.extendstepcounter.MidwareStepCounter",
                    "com.huawei.health.connectivity.extendstepcounter.MotionStepCounter",
                    "health.compact.a.ExtendStepCounterAdapter", "health.compact.a.MockStepCounter"))
                installSensorStart(implementation, "startStepCounter");
            host.attempt("SPORT_REMINDER", () -> host.suppress("com.huawei.health.threeCircle.remind.receiver.SportRemindReceiver",
                    "onReceive", "sport.reminder", () -> host.config.throttlePeriodic(), Context.class, Intent.class));
            host.attempt("STEP_SENSOR", () -> {
                host.intercept(STEP_COUNTER, "at", void.class, "step.sensor.start", chain -> {
                    if (!host.config.throttlePeriodic()) {
                        Object result = chain.proceed();
                        host.execute(() -> { if (host.local != null) host.local.edit().putBoolean("sensor_paused", false).apply(); });
                        return result;
                    }
                    host.execute(() -> { if (host.local != null) host.local.edit().putBoolean("sensor_paused", true).apply(); });
                    host.hit("phone_step_sensor");
                    return null;
                });
                host.intercept(STEP_COUNTER, "p", void.class, "step.user.stop", chain -> {
                    // Honor a user disabling counting in Health while purification is enabled.
                    host.execute(() -> { if (host.local != null) host.local.edit().putBoolean("sensor_paused", false).apply(); });
                    return chain.proceed();
                });
            });
        }
    }

    private void installSensorStart(String owner, String method) {
        host.attempt("STEP_SENSOR_START", () -> host.intercept(owner, method, void.class, "step.start." + owner, chain -> {
            if (!host.config.throttlePeriodic()) return chain.proceed();
            host.execute(() -> { if (host.local != null) host.local.edit().putBoolean("sensor_paused", true).apply(); });
            host.hit("phone_step_sensor");
            return null;
        }));
    }

    private void installWidgetInit(String type, String method, String provider) {
        host.attempt("WIDGET_INIT", () -> host.suppress(type, method, "widget.init." + method + type,
                () -> host.isDaemon && host.config.throttlePeriodic() && unusedWidgets.contains(provider)));
    }

    private static Set<String> workerClasses() {
        Set<String> names = new HashSet<>(HealthPurificationPolicy.WIDGETS.keySet());
        names.add(HealthPurificationPolicy.STEP_WORKER);
        names.add(HealthPurificationPolicy.LOG_WORKER);
        return names;
    }

    void apply(HealthPurificationConfig previous, HealthPurificationConfig config) {
        if (host.closed || !host.compatible) return;
        refreshWidgets();
        if (!host.isDaemon) return;
        if (config.disableTelemetry()) cancelTag(HealthPurificationPolicy.LOG_WORKER);
        else forget("cancel:" + HealthPurificationPolicy.LOG_WORKER);
        if (!config.throttlePeriodic()) {
            forget("cancel:" + HealthPurificationPolicy.STEP_WORKER);
            for (String tag : HealthPurificationPolicy.WIDGETS.keySet()) forget("cancel:" + tag);
        }
        boolean owned = host.local.getBoolean("periodic_owned", false);
        boolean changed = previous == null || previous.throttlePeriodic() != config.throttlePeriodic()
                || previous.cloudHours() != config.cloudHours() || previous.tokenHours() != config.tokenHours();
        if (!changed) return;
        boolean restored = true;
        if (config.throttlePeriodic()) {
            // Persist rollback intent before changing any durable schedule.
            if (!host.local.edit().putBoolean("periodic_owned", true).commit()) {
                host.event("FAILED operation=PERIODIC_BACKUP");
                return;
            }
            cancelTag(HealthPurificationPolicy.STEP_WORKER);
            for (var entry : HealthPurificationPolicy.WIDGETS.entrySet())
                if (unusedWidgets.contains(entry.getValue())) cancelTag(entry.getKey());
            cancelStepAlarms();
            updateSensor(true);
            host.local.edit().remove("periodic_restore_ready").apply();
        }
        if (!config.throttlePeriodic() && (owned || host.local.getBoolean("sensor_paused", false)))
            updateSensor(false);
        if (config.throttlePeriodic() || owned) {
            if (!cloudHookReady) restored = false;
            else {
                queue("cloud", config.throttlePeriodic() ? "limited:" + config.cloudHours() : "native", () -> {
                    if (!config.throttlePeriodic()) {
                        host.method(HealthPurificationPolicy.STEP_MANAGER, "a", void.class).invoke(null);
                        if (!restoreUsedWidgets()) throw new IllegalStateException("Widget restore failed");
                    }
                    // Capture every restoration/UPDATE Future, not merely the void native entry point.
                    host.method(HealthPurificationPolicy.CLOUD_MANAGER, "d", void.class).invoke(null);
                });
            }
            if (tokenHookReady) restored &= rearmToken(config);
            else restored = false;
            if (!config.throttlePeriodic() && restored)
                host.local.edit().putBoolean("periodic_restore_ready", true).apply();
            if (!config.throttlePeriodic() && !restored) host.event("RESTORE_PENDING retry=next_start");
        }
        if (widgetCheck != null) widgetCheck.cancel(false);
        widgetCheck = null;
        if (config.throttlePeriodic()) widgetCheck = host.worker.scheduleWithFixedDelay(() -> {
            if (host.closed || !host.config.throttlePeriodic()) return;
            Set<String> before = unusedWidgets;
            refreshWidgets();
            if (!before.equals(unusedWidgets)) {
                restoreUsedWidgets();
                for (var entry : HealthPurificationPolicy.WIDGETS.entrySet()) {
                    if (unusedWidgets.contains(entry.getValue())) cancelTag(entry.getKey());
                    else forget("cancel:" + entry.getKey());
                }
            }
        }, 60, 60, TimeUnit.SECONDS);
    }

    private boolean rearmToken(HealthPurificationConfig config) {
        return host.attempt("TOKEN_RESCHEDULE", () -> {
            // 3,600,000 ms is the APK's saveTokenInfo fallback; when observed, preserve its server-derived delay.
            long normal = nativeTokenDelay > 0 ? nativeTokenDelay : host.local.getLong("native_token_delay", 3_600_000L);
            long delay = config.throttlePeriodic() ? config.tokenIntervalMillis() : Math.max(1_000L, normal);
            var cls = host.type(HealthPurificationPolicy.TOKEN_MANAGER);
            Object manager = cls.getMethod("getInstance").invoke(null);
            rearmingToken.set(true);
            try {
                // The original runnable still checks logout state and exact-alarm permission.
                cls.getMethod("timedRefreshAt", long.class).invoke(manager,
                        HealthPurificationPolicy.saturatedAdd(System.currentTimeMillis(), delay));
            } finally { rearmingToken.remove(); }
            host.event("TOKEN_SCHEDULE_REQUESTED");
        });
    }

    private void cancelTag(String tag) {
        queue("cancel:" + tag, "cancelled", () -> {
            Class<?> cls = host.type("androidx.work.multiprocess.RemoteWorkManager");
            Object manager = cls.getMethod("getInstance", Context.class).invoke(null, host.context);
            cls.getMethod("cancelAllWorkByTag", String.class).invoke(manager, tag);
        });
    }

    // Called from the exact RemoteWorkManagerClient.execute hook on the same invocation thread.
    void capture(java.util.concurrent.Future<?> future) {
        var list = captured.get();
        if (list != null) list.add(future);
    }

    private void forget(String key) {
        operations.forget(key);
        actions.remove(key);
        host.local.edit().remove(JOURNAL + key).apply();
    }

    private void queue(String key, String value, HealthPurificationBridge.CheckedAction action) {
        actions.put(key, action);
        operations.want(key, value, host.local.getString(JOURNAL + key, ""));
        scheduleBatch(500, TimeUnit.MILLISECONDS);
    }

    void resume() {
        if (host.isDaemon && !host.closed) scheduleBatch(500, TimeUnit.MILLISECONDS);
    }

    private void scheduleBatch(long delay, TimeUnit unit) {
        if (host.closed || host.workPaused() || !operations.pending()) return;
        if (batchTask == null || batchTask.isDone()) batchTask = host.worker.schedule(this::runBatch, delay, unit);
    }

    private void runBatch() {
        batchTask = null;
        if (host.closed || host.workPaused()) return;
        // All requests in this burst enter the client before completion listeners run on this worker.
        for (var operation : operations.take().values()) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            boolean submitted;
            captured.set(futures);
            try {
                var action = actions.get(operation.key());
                submitted = action != null && host.attempt("WORK_OPERATION", action);
            } finally { captured.remove(); }
            if (!submitted || futures.isEmpty()) {
                // A native restore may enqueue one RPC before a later reflection call fails.
                // Release those partial requests as well; do not strand their client bindings.
                for (var future : futures) if (!future.isDone()) future.cancel(false);
                finish(operation, false);
                continue;
            }
            var remaining = new java.util.concurrent.atomic.AtomicInteger(futures.size());
            var failed = new java.util.concurrent.atomic.AtomicBoolean();
            // These futures acknowledge enqueue/cancel RPCs, not the duration of the cloud work.
            // A lost callback must not suppress retries or block hot reload indefinitely.
            var timeout = host.worker.schedule(() -> {
                for (var future : futures) if (!future.isDone()) future.cancel(false);
            }, 30, TimeUnit.SECONDS);
            for (var future : futures) {
                boolean registered = host.attempt("WORK_ACK_LISTENER", () ->
                    host.type("com.google.common.util.concurrent.ListenableFuture")
                        .getMethod("addListener", Runnable.class, java.util.concurrent.Executor.class)
                        .invoke(future, (Runnable) () -> {
                            try { future.get(); } // listener only runs when complete; never blocks the worker
                            catch (Exception error) { failed.set(true); }
                            if (remaining.decrementAndGet() == 0) { timeout.cancel(false); finish(operation, !failed.get()); }
                        }, (java.util.concurrent.Executor) host::execute));
                if (!registered) {
                    failed.set(true);
                    future.cancel(false);
                    if (remaining.decrementAndGet() == 0) { timeout.cancel(false); finish(operation, false); }
                }
            }
        }
    }

    private void finish(HealthWorkOperationQueue.Operation operation, boolean success) {
        if (host.closed) return;
        if (operations.finish(operation, success)) {
            boolean saved = host.local.edit().putString(JOURNAL + operation.key(), operation.value()).commit();
            if (!saved) {
                operations.want(operation.key(), operation.value(), "");
                success = false;
            } else {
                host.event("WORK_OPERATION_CONFIRMED operation=" + (operation.key().equals("cloud") ? "cloud" : "cancel"));
                if (operation.key().equals("cloud") && operation.value().equals("native")
                        && !host.config.throttlePeriodic() && host.local.getBoolean("periodic_restore_ready", false))
                    host.local.edit().putBoolean("periodic_owned", false).remove("periodic_restore_ready").apply();
            }
        }
        if (success) retrySeconds = 30;
        else { host.event("WORK_OPERATION_PENDING retry_seconds=" + retrySeconds); }
        scheduleBatch(success ? 1 : retrySeconds, TimeUnit.SECONDS);
        if (!success) retrySeconds = Math.min(300, retrySeconds * 2);
    }

    private void cancelStepAlarms() {
        try {
            AlarmManager alarm = host.context.getSystemService(AlarmManager.class);
            if (alarm == null) return;
            Intent intent = new Intent("com.huawei.health.action.UPLOAD_STATICS").setPackage(HealthPurificationPolicy.PACKAGE);
            for (int request : new int[]{2017, 2018}) {
                PendingIntent pending = PendingIntent.getBroadcast(host.context, request, intent,
                        PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
                if (pending != null) alarm.cancel(pending);
            }
        } catch (RuntimeException error) { host.failure("STEP_ALARM_CANCEL", error); }
    }

    private void refreshWidgets() {
        if (host.context == null || host.closed) return;
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(host.context);
            Set<String> unused = new HashSet<>();
            for (String provider : HealthPurificationPolicy.WIDGETS.values()) {
                int[] ids = manager.getAppWidgetIds(new ComponentName(HealthPurificationPolicy.PACKAGE, provider));
                if (ids != null && ids.length == 0) unused.add(provider);
            }
            unusedWidgets = Set.copyOf(unused);
        } catch (RuntimeException error) {
            unusedWidgets = Set.of();
            host.failure("WIDGET_QUERY", error);
        }
    }

    private boolean restoreUsedWidgets() {
        boolean restored = restoreWidget("com.huawei.health.ui.notification.utils.MenstrualWidgetWorkManager", "e", "com.huawei.health.ui.widget.MenstrualCycleWidgetProvider");
        restored &= restoreWidget("com.huawei.health.ui.notification.utils.DietRecordWidgetWorkManager", "b", "com.huawei.health.ui.widget.DietRecordWidgetProvider");
        restored &= restoreWidget("com.huawei.health.util.DrinkWaterWidgetWorkManager", "c", "com.huawei.health.ui.widget.DrinkWaterWidgetProvider");
        if (!unusedWidgets.contains("com.huawei.health.ui.widget.XiaomiWidgetProvider")) restored &= host.attempt("WIDGET_RESTORE", () ->
                host.method("com.huawei.health.ui.notification.utils.XiaomiWidgetWorkManager", "a", void.class, boolean.class).invoke(null, true));
        return restored;
    }

    private boolean restoreWidget(String cls, String method, String provider) {
        return unusedWidgets.contains(provider) || host.attempt("WIDGET_RESTORE", () -> host.method(cls, method, void.class).invoke(null));
    }

    private void updateSensor(boolean pause) {
        host.attempt("STEP_SENSOR_CHANGE", () -> {
            Class<?> cls = host.type(STEP_COUNTER);
            Object sensor = HealthPurificationBridge.field(cls, "a").get(null);
            if (sensor == null) return;
            Object raw = HealthPurificationBridge.field(cls, "bq").get(sensor);
            if (!(raw instanceof Handler handler)) return;
            sensorHandlers.add(handler);
            handler.postAtTime(() -> {
                if (host.closed || host.config.throttlePeriodic() != pause) return;
                host.attempt("STEP_SENSOR_CHANGE", () -> {
                    boolean running = HealthPurificationBridge.field(cls, "ak").getBoolean(sensor);
                    if (pause && running) {
                        // au() stops sensors without changing the user's phone-counting preference.
                        host.method(STEP_COUNTER, "au", void.class).invoke(sensor);
                        host.execute(() -> { if (host.local != null) host.local.edit().putBoolean("sensor_paused", true).apply(); });
                    } else if (!pause && host.local.getBoolean("sensor_paused", false)) {
                        // A native mode switch can set its flag even when the concrete sensor start was skipped.
                        if (running) host.method(STEP_COUNTER, "au", void.class).invoke(sensor);
                        host.method(STEP_COUNTER, "at", void.class).invoke(sensor);
                        host.execute(() -> { if (host.local != null) host.local.edit().putBoolean("sensor_paused", false).apply(); });
                    }
                });
            }, this, SystemClock.uptimeMillis());
        });
    }

    @Override public void close() {
        if (widgetCheck != null) widgetCheck.cancel(false);
        if (batchTask != null) batchTask.cancel(false);
        for (Handler handler : sensorHandlers) handler.removeCallbacksAndMessages(this);
        sensorHandlers.clear();
        successfulWork = null;
    }
}

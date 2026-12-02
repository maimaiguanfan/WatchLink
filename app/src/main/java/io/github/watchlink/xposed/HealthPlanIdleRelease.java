package io.github.watchlink.xposed;

import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.SystemClock;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/** Exact classes32/classes31 contract, Health 17.0.10.330, main defining loader only.
 * Observes native queries; never issues a DB/device query or shortens an active transfer.
 */
final class HealthPlanIdleRelease implements AutoCloseable {
    static final String SERVICE = "com.huawei.health.suggestion.service.PlanSendService";
    private final HealthPurificationBridge host;
    private final HealthMainProcessRelease release;
    private final Map<Object, HealthPlanIdleState> sessions = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Object, Run> callbacks = Collections.synchronizedMap(new WeakHashMap<>());
    private final ThreadLocal<Run> current = new ThreadLocal<>();
    private volatile boolean ready;
    private Field handler;
    private Field starts;

    private static final class Run {
        volatile boolean firstEmpty;
        volatile boolean secondEmpty;
        boolean finishCheckedEmpty;
        boolean nullResult;
        Object firstCallback;
        Object secondCallback;
    }

    HealthPlanIdleRelease(HealthPurificationBridge host, HealthMainProcessRelease release) {
        this.host = host;
        this.release = release;
    }

    void install() {
        ready = host.attempt("PLAN_IDLE", () -> {
            Class<?> service = host.type(SERVICE);
            Class<?> plan = host.type("com.huawei.basefitnessadvice.model.intplan.IntPlan");
            Class<?> runPlan = host.type("rov");
            handler = HealthPurificationBridge.field(service, "d");
            starts = HealthPurificationBridge.field(service, "c");
            if (handler.getType() != Handler.class || starts.getType() != AtomicInteger.class)
                throw new NoSuchFieldException("Plan state contract");
            observeCallback("$5", "onSuccess", service, CountDownLatch.class,
                    Array.newInstance(runPlan, 0).getClass(), true);
            observeCallback("$4", "onSuccessFirst", service,
                    Array.newInstance(plan, 0).getClass(), CountDownLatch.class, false);
            host.intercept(SERVICE, "onCreate", void.class, "plan.create", chain -> {
                if (ready) sessions.put(chain.getThisObject(), new HealthPlanIdleState());
                return chain.proceed();
            });
            host.intercept(SERVICE, "onStartCommand", int.class, "plan.start", chain -> {
                HealthPlanIdleState state = sessions.get(chain.getThisObject());
                if (state != null) state.started((Integer) chain.getArg(2));
                return chain.proceed();
            }, Intent.class, int.class, int.class);
            host.intercept(SERVICE, "f", void.class, "plan.queue", chain -> {
                HealthPlanIdleState state = sessions.get(chain.getThisObject());
                if (state != null) state.queued();
                return chain.proceed();
            });
            host.intercept(SERVICE, "d", plan, "plan.query", chain -> {
                Object value = chain.proceed();
                Run run = current.get();
                if (run != null) run.nullResult = value == null;
                return value;
            });
            host.intercept("com.huawei.health.plan.impl.PlanImpl", "isNeedSendFinishPlanToDevice",
                    boolean.class, "plan.finish_query", chain -> {
                        Object value = chain.proceed();
                        Run run = current.get();
                        if (run != null) run.finishCheckedEmpty = Boolean.FALSE.equals(value);
                        return value;
                    }, String.class);
            host.intercept(SERVICE, "e", void.class, "plan.work", chain -> {
                Object serviceObject = chain.getThisObject();
                HealthPlanIdleState state = sessions.get(serviceObject);
                if (!ready || state == null) return chain.proceed();
                Run run = new Run();
                Run previous = current.get();
                current.set(run);
                boolean returned = false;
                try {
                    Object result = chain.proceed();
                    returned = true;
                    return result;
                } finally {
                    current.set(previous);
                    // Both actual success callbacks must have completed with null values. A timeout,
                    // failed callback, absent API/device, nonempty plan, or finish send preserves native behavior.
                    boolean empty = returned && run.firstEmpty && run.secondEmpty
                            && run.nullResult && run.finishCheckedEmpty;
                    state.completed(empty);
                    if (run.firstCallback != null) callbacks.remove(run.firstCallback);
                    if (run.secondCallback != null) callbacks.remove(run.secondCallback);
                    if (empty && host.active(this::earlyFinishEnabled)) {
                        long generation = state.generation();
                        host.main.postAtTime(() -> stopEmpty(serviceObject, state, generation),
                                this, SystemClock.uptimeMillis());
                    }
                }
            });
            host.intercept(SERVICE, "onDestroy", void.class, "plan.destroy", chain -> {
                HealthPlanIdleState state = sessions.remove(chain.getThisObject());
                if (state != null) state.destroy();
                Object result = chain.proceed();
                release.requestCheck(1_000L);
                host.backgroundWorkFinished();
                return result;
            });
        });
    }

    private void observeCallback(String suffix, String success, Class<?> service, Class<?> arg1,
                                 Class<?> arg2, boolean first) throws ReflectiveOperationException {
        Class<?> callback = host.type(SERVICE + suffix);
        host.add(callback.getDeclaredConstructor(service, arg1, arg2), "plan.callback" + suffix, chain -> {
            Object result = chain.proceed();
            Run run = current.get();
            if (run != null) {
                Object instance = chain.getThisObject();
                callbacks.put(instance, run);
                if (first) run.firstCallback = instance; else run.secondCallback = instance;
            }
            return result;
        }, true);
        host.intercept(SERVICE + suffix, success, void.class, "plan.success" + suffix, chain -> {
            Run run = callbacks.get(chain.getThisObject());
            Object result = chain.proceed();
            if (run != null && chain.getArg(0) == null) {
                if (first) run.firstEmpty = true; else run.secondEmpty = true;
            }
            return result;
        }, Object.class);
    }

    private void stopEmpty(Object object, HealthPlanIdleState state, long generation) {
        if (!ready || !host.active(this::earlyFinishEnabled) || sessions.get(object) != state) return;
        host.attempt("PLAN_EARLY_FINISH", () -> {
            int id = state.stoppableStartId(generation, ((AtomicInteger) starts.get(object)).get());
            if (id == 0) return;
            // Runs on the service main looper: a newer startId cannot be stopped by this request.
            if (((Service) object).stopSelfResult(id)) {
                ((Handler) handler.get(object)).removeMessages(1);
                state.destroy();
                host.hit("plan_empty_completed");
            }
        });
    }

    private boolean earlyFinishEnabled() {
        return host.config.releaseMain() || host.config.releaseOnTaskRemoved() && !host.foregroundActive();
    }

    @Override public void close() {
        ready = false;
        host.main.removeCallbacksAndMessages(this);
        synchronized (sessions) { sessions.values().forEach(HealthPlanIdleState::destroy); sessions.clear(); }
        callbacks.clear();
    }
}

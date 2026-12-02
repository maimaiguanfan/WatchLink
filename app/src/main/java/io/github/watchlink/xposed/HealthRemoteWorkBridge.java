package io.github.watchlink.xposed;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;

/** Exact classes4.dex client protocol, Health 17.0.10.330, defining host loader.
 * The native client lock serializes acquisition, request counts and detachment. Never wait for
 * a Future here. Only the last completed request may detach; stale failure callbacks cannot
 * clear a replacement session. Android bindings are tracked even with the switches disabled.
 */
final class HealthRemoteWorkBridge implements AutoCloseable {
    static final String CLIENT = "androidx.work.multiprocess.RemoteWorkManagerClient";
    static final String SESSION = CLIENT + "$Session";
    private final HealthPurificationBridge host;
    private final Map<Object, Context> bindings = new IdentityHashMap<>();
    private final Map<Object, Map<Future<?>, Boolean>> requests = new IdentityHashMap<>();
    private final ThreadLocal<Object> failureSession = new ThreadLocal<>();
    private final ThreadLocal<Object> failureFuture = new ThreadLocal<>();
    private Field lock, session, sessionClient, sessionFuture, handler, tracker;
    private Method addListener, createFuture, setException;
    private volatile boolean ready;

    HealthRemoteWorkBridge(HealthPurificationBridge host) { this.host = host; }
    private boolean enabled() { return host.config.releaseMain() || host.config.releaseOnTaskRemoved(); }

    void install() {
        host.attempt("WORK_CLIENT", () -> {
            Class<?> client = host.type(CLIENT), connection = host.type(SESSION);
            lock = HealthPurificationBridge.field(client, "mLock");
            session = HealthPurificationBridge.field(client, "mSession");
            handler = HealthPurificationBridge.field(client, "mHandler");
            tracker = HealthPurificationBridge.field(client, "mSessionTracker");
            sessionClient = HealthPurificationBridge.field(connection, "mClient");
            sessionFuture = HealthPurificationBridge.field(connection, "mFuture");
            Class<?> future = host.type("com.google.common.util.concurrent.ListenableFuture");
            addListener = future.getMethod("addListener", Runnable.class, Executor.class);
            Class<?> settable = host.type("androidx.work.impl.utils.futures.SettableFuture");
            createFuture = settable.getMethod("create");
            setException = settable.getMethod("setException", Throwable.class);
            Class<?> impl = Class.forName("android.app.ContextImpl", false, Context.class.getClassLoader());
            host.add(impl.getDeclaredMethod("bindService", Intent.class, ServiceConnection.class, int.class),
                    "work.bind", chain -> {
                Intent intent = (Intent) chain.getArg(0);
                Object conn = chain.getArg(1);
                ComponentName target = intent == null ? null : intent.getComponent();
                if (target == null || conn == null || !HealthPurificationPolicy.waiveBinding(
                        target.getPackageName(), target.getClassName(), conn.getClass().getName(),
                        conn.getClass().getClassLoader() == host.loader)) return chain.proceed();
                if (host.workPaused()) return false;
                // ContextImpl is the actual registration context (wrappers delegate here).
                synchronized (bindings) { bindings.put(conn, (Context) chain.getThisObject()); }
                Object[] args = chain.getArgs().toArray();
                if (enabled()) args[2] = ((Integer) args[2]) | Context.BIND_WAIVE_PRIORITY;
                return chain.proceed(args);
            }, true);
            host.add(impl.getDeclaredMethod("unbindService", ServiceConnection.class), "work.unbind", chain -> {
                Object result = chain.proceed();
                synchronized (bindings) { bindings.remove(chain.getArg(0)); }
                return result;
            }, true);
            host.intercept(CLIENT, "getSession", future, "work.acquire", chain ->
                    host.workPaused() ? failedFuture() : chain.proceed(), Intent.class);
            host.intercept(CLIENT, "execute", future, "work.request", chain -> {
                if (host.workPaused()) return failedFuture();
                Object clientObject = chain.getThisObject();
                synchronized (lock.get(clientObject)) {
                    if (host.workPaused()) return failedFuture();
                    Future<?> result = (Future<?>) chain.proceed();
                    host.captureWorkRequest(result);
                    synchronized (requests) {
                        requests.computeIfAbsent(clientObject, ignored -> new IdentityHashMap<>()).put(result, true);
                    }
                    addListener.invoke(result, (Runnable) () -> completed(clientObject, result), (Executor) host::execute);
                    return result;
                }
            }, host.type("androidx.work.multiprocess.RemoteDispatcher"));
            host.intercept(CLIENT, "cleanUp", void.class, "work.cleanup", chain -> {
                if (!enabled()) return chain.proceed();
                Object clientObject = chain.getThisObject();
                synchronized (lock.get(clientObject)) {
                    Object current = session.get(clientObject);
                    // Old Session / old asynchronous get() failure must not detach a newer binding.
                    if (current != null && (failureSession.get() == null || failureSession.get() == current)
                            && (failureFuture.get() == null || failureFuture.get() == sessionFuture.get(current)))
                        detach(clientObject, current);
                }
                return null;
            });
            for (String api : new String[]{"onServiceDisconnected", "onBindingDied", "onNullBinding"}) {
                host.intercept(SESSION, api, void.class, "work.failure." + api, chain -> {
                    if (!enabled()) return chain.proceed();
                    Object previous = failureSession.get();
                    Object conn = chain.getThisObject();
                    failureSession.set(conn);
                    try { return chain.proceed(); }
                    finally {
                        failureSession.set(previous);
                        Object clientObject = sessionClient.get(conn);
                        synchronized (lock.get(clientObject)) { detach(clientObject, conn); }
                    }
                }, ComponentName.class);
            }
            Field pendingSession = HealthPurificationBridge.field(host.type(CLIENT + "$11"), "val$session");
            host.intercept(CLIENT + "$11", "run", void.class, "work.dispatch.failure", chain -> {
                Object previous = failureFuture.get();
                failureFuture.set(pendingSession.get(chain.getThisObject()));
                try { return chain.proceed(); }
                finally { failureFuture.set(previous); }
            });
            host.intercept(CLIENT, "getSessionTimeout", long.class, "work.timeout", chain -> {
                long original = (Long) chain.proceed();
                return enabled() && original > 10_000L ? 10_000L : original;
            });
            Field trackerClient = HealthPurificationBridge.field(host.type(CLIENT + "$SessionTracker"), "mClient");
            host.intercept(CLIENT + "$SessionTracker", "run", void.class, "work.tracker", chain -> {
                Object clientObject = trackerClient.get(chain.getThisObject());
                synchronized (lock.get(clientObject)) {
                    synchronized (requests) {
                        if (enabled() && requests.containsKey(clientObject)) return null;
                    }
                    return chain.proceed();
                }
            });
            ready = true;
        });
    }

    private Object failedFuture() throws ReflectiveOperationException {
        Object result = createFuture.invoke(null);
        setException.invoke(result, new java.util.concurrent.CancellationException("WorkManager paused after task removal"));
        return result;
    }

    private void completed(Object client, Future<?> result) {
        host.attempt("WORK_COMPLETED", () -> {
            synchronized (lock.get(client)) {
                boolean idle;
                synchronized (requests) {
                    Map<Future<?>, Boolean> pending = requests.get(client);
                    if (pending == null) return;
                    pending.remove(result);
                    idle = pending.isEmpty();
                    if (idle) requests.remove(client);
                }
                if (idle && enabled()) detach(client, session.get(client));
            }
        });
    }

    /** Caller holds the SDK's mLock. Unbind is queued using the captured connection, never mSession. */
    private void detach(Object client, Object conn) throws ReflectiveOperationException {
        if (conn == null) return;
        if (session.get(client) == conn) {
            session.set(client, null);
            ((Handler) handler.get(client)).removeCallbacks((Runnable) tracker.get(client));
        }
        host.execute(() -> unbind(conn));
    }

    private void unbind(Object conn) {
        Context context;
        synchronized (bindings) { context = bindings.remove(conn); }
        if (context == null) return;
        try { context.unbindService((ServiceConnection) conn); host.event("WORK_UNBOUND"); }
        catch (IllegalArgumentException ignored) { /* native timeout already unregistered it */ }
        catch (RuntimeException error) { host.failure("WORK_UNBIND", error); }
    }

    void pause() {
        if (!ready) return;
        ArrayList<Object> connections;
        synchronized (bindings) { connections = new ArrayList<>(bindings.keySet()); }
        for (Object conn : connections) host.attempt("WORK_PAUSE", () -> {
            Object client = sessionClient.get(conn);
            synchronized (lock.get(client)) {
                // Wake requests still waiting for onServiceConnected with a real failure.
                setException.invoke(sessionFuture.get(conn), new java.util.concurrent.CancellationException("WorkManager paused"));
                detach(client, conn);
            }
            unbind(conn);
        });
        ArrayList<Future<?>> pending = new ArrayList<>();
        synchronized (requests) { for (var value : requests.values()) pending.addAll(value.keySet()); }
        for (Future<?> future : pending) future.cancel(false);
    }

    boolean busy() { synchronized (requests) { return !requests.isEmpty(); } }
    @Override public void close() {
        // Hot reload is deferred while requests run. Detach idle sessions before removing hooks.
        ArrayList<Object> connections;
        synchronized (bindings) { connections = new ArrayList<>(bindings.keySet()); }
        for (Object conn : connections) {
            try {
                Object client = sessionClient.get(conn);
                synchronized (lock.get(client)) {
                    if (session.get(client) == conn) session.set(client, null);
                    ((Handler) handler.get(client)).removeCallbacks((Runnable) tracker.get(client));
                }
                unbind(conn);
            } catch (ReflectiveOperationException | RuntimeException error) { host.failure("WORK_CLOSE", error); }
        }
    }
}

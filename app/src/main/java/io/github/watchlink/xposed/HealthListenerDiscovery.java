package io.github.watchlink.xposed;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import io.github.watchlink.alarm.probe.ProbeLog;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Recover an already running Health 17.0.10.330 listener after late installation/hot reload.
 * Its APK defines onBind(Intent): action "health" returns its own music binder for the Health UID.
 * We only observe that verified onBind callback; never call the binder. No AUTO_CREATE, rebind,
 * component toggle or notification-access changes. All bindings are bounded and released on main.
 */
@androidx.annotation.RequiresApi(34)
final class HealthListenerDiscovery implements AutoCloseable {
    private final Context app;
    private final BooleanSupplier needed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean closed;
    private ServiceConnection connection;
    private int attempts;
    private final Runnable retry = this::attempt;
    private final Runnable release = this::releaseAndRetry;
    HealthListenerDiscovery(Context app, BooleanSupplier needed) { this.app = app; this.needed = needed; }
    void request() { main.post(retry); }
    private void attempt() {
        if (closed || !needed.getAsBoolean() || connection != null || attempts >= 3) return;
        attempts++;
        ServiceConnection candidate = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) { if (connection == this) releaseAndRetry(); }
            @Override public void onServiceDisconnected(ComponentName name) { if (connection == this) releaseAndRetry(); }
            @Override public void onNullBinding(ComponentName name) { if (connection == this) releaseAndRetry(); }
            @Override public void onBindingDied(ComponentName name) { if (connection == this) releaseAndRetry(); }
        };
        connection = candidate;
        Intent intent = new Intent("health")
                .setComponent(new ComponentName(app, HealthNotificationRecovery.LISTENER))
                // A distinct filter forces onBind even if the native music client is already bound.
                .setData(Uri.parse("watchlink-listener:" + UUID.randomUUID()));
        try {
            if (!app.bindService(intent, candidate, 0)) { releaseAndRetry(); return; }
            main.postDelayed(release, 1_500L);
        } catch (RuntimeException error) {
            ProbeLog.failure("DAEMON_LIVE_SNAPSHOT", error);
            releaseAndRetry();
        }
    }
    private void releaseAndRetry() {
        main.removeCallbacks(release);
        ServiceConnection old = connection; connection = null;
        if (old != null) try { app.unbindService(old); } catch (RuntimeException ignored) {}
        if (!closed && needed.getAsBoolean() && attempts < 3) {
            main.removeCallbacks(retry); main.postDelayed(retry, 2_000L);
        }
    }
    void captured() { main.post(() -> { attempts = 0; main.removeCallbacks(retry); releaseAndRetry(); }); }
    @Override public void close() {
        closed = true;
        main.post(() -> { main.removeCallbacks(retry); releaseAndRetry(); });
    }
}

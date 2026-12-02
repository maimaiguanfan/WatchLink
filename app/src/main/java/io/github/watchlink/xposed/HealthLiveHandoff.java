package io.github.watchlink.xposed;

import android.content.Context;
import android.content.Intent;
import android.os.*;
import androidx.annotation.RequiresApi;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.live.LiveWindowPayload;
import io.github.watchlink.live.LiveWindowWire;
import io.github.watchlink.live.LiveNotificationRoutes;
import io.github.watchlink.notify.NotificationHandoff;
import io.github.watchlink.validation.DailyAlarmWire;
import io.github.watchlink.alarm.probe.ProbeLog;
import java.util.concurrent.Executor;

/** Same-UID, single-use admission. PhoneService claims only after checking support and capacity.
 * A missing/late receiver returns the still-current notification to Health's original callback.
 * Admission is ownership of the retry queue, not a watch delivery acknowledgement. */
@RequiresApi(34)
final class HealthLiveHandoff implements AutoCloseable {
    private static final String DESCRIPTOR = BuildConfig.APPLICATION_ID + ".live.HANDOFF_V1";
    private static final int CLAIM = IBinder.FIRST_CALL_TRANSACTION, RELEASE = CLAIM + 1;
    private static final String PEER = "PhoneService";
    private record Offer(String key, Runnable nativeCall) {}
    private final java.util.Map<String, Offer> fallbackQueued = new java.util.HashMap<>();
    private final LiveNotificationRoutes routes = new LiveNotificationRoutes();
    private final NotificationHandoff<Offer> pending = new NotificationHandoff<>(32, 2_000, 5_000);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context app;
    private final Executor worker;
    private volatile boolean closed;
    private final Binder gate = new Binder() {
        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code != CLAIM && code != RELEASE) return super.onTransact(code, data, reply, flags);
            data.enforceInterface(DESCRIPTOR);
            if (Binder.getCallingUid() != android.os.Process.myUid()) throw new SecurityException("Live admission UID");
            long token = data.readLong();
            boolean admitted;
            synchronized (HealthLiveHandoff.this) {
                Offer offer = code == CLAIM && !closed ? pending.claim(token, PEER, SystemClock.elapsedRealtime()) : null;
                admitted = offer != null;
                if (admitted) routes.admitted(offer.key());
                else fallback(token);
            }
            reply.writeNoException(); reply.writeInt(admitted ? 1 : 0); return true;
        }
    };
    HealthLiveHandoff(Context app, Executor worker) { this.app = app; this.worker = worker; }
    synchronized boolean offer(String rawKey, LiveWindowPayload payload, Runnable nativeFallback) {
        if (closed) return false;
        long token = pending.offer(rawKey, new Offer(rawKey, nativeFallback), SystemClock.elapsedRealtime());
        if (token == 0) { routes.nativeOnly(rawKey); return false; }
        routes.pending(rawKey);
        LiveWindowPayload captured = payload.withObservation(SystemClock.elapsedRealtime());
        main.postDelayed(() -> fallback(token), 2_000);
        try {
            worker.execute(() -> {
                if (!pending.contains(token)) return;
                try {
                    Intent event = LiveWindowWire.toIntent(captured).putExtra("liveHandoffToken", token);
                    Bundle extras = new Bundle(); extras.putBinder("liveHandoff", gate); event.putExtras(extras);
                    DailyAlarmWire.send(app, event);
                } catch (RuntimeException e) { ProbeLog.failure("DAEMON_LIVE_FORWARD", e); fallback(token); }
            });
            return true;
        } catch (RuntimeException e) { pending.release(token); routes.nativeOnly(rawKey); return false; }
    }
    synchronized void cancel(String rawKey) { pending.remove(rawKey); fallbackQueued.remove(rawKey); routes.cancel(rawKey); }
    synchronized void nativeOnly(String rawKey) { routes.nativeOnly(rawKey); }
    LiveNotificationRoutes.Route route(String rawKey) { return routes.route(rawKey); }
    boolean snapshotAllowed() { return routes.snapshotAllowed(); }
    private synchronized void fallback(long token) {
        Offer offer = pending.release(token);
        if (offer != null) {
            routes.nativeOnly(offer.key());
            postFallback(offer);
        }
    }
    private void postFallback(Offer offer) {
        fallbackQueued.put(offer.key(), offer);
        main.post(() -> {
            synchronized (HealthLiveHandoff.this) {
                if (!fallbackQueued.remove(offer.key(), offer)) return;
            }
            offer.nativeCall().run();
        });
    }
    synchronized void releaseAll() {
        for (Offer offer : pending.drain()) { routes.nativeOnly(offer.key()); postFallback(offer); }
    }
    static boolean present(Intent event) { return event.hasExtra("liveHandoffToken"); }
    static boolean finish(Intent event, boolean admit) {
        try {
            Bundle extras = event.getExtras();
            IBinder binder = extras == null ? null : extras.getBinder("liveHandoff");
            if (binder == null) return false;
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESCRIPTOR); data.writeLong(event.getLongExtra("liveHandoffToken", 0));
                if (!binder.transact(admit ? CLAIM : RELEASE, data, reply, 0)) return false;
                reply.readException(); return reply.readInt() == 1;
            } finally { data.recycle(); reply.recycle(); }
        } catch (RemoteException | RuntimeException e) { return false; }
    }
    @Override public synchronized void close() { closed = true; for (Offer offer : pending.close()) postFallback(offer); }
}

package io.github.watchlink.xposed;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.RequiresApi;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.alarm.probe.SenderVerifier;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.alarm.probe.TargetProfile;
import io.github.watchlink.mydevices.MyDevicesCardCodec;
import io.github.watchlink.mydevices.MyDevicesIconCache;
import io.github.watchlink.mydevices.MyDevicesWire;
import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** Visible-panel-only subscriber to the existing authenticated Health -> MyDevices wire. */
@RequiresApi(34)
final class MyDevicesPanelData implements AutoCloseable {
    record State(MyDevicesCardCodec.CardSnapshot snapshot, Bitmap image, boolean fresh) {}
    private final Context app;
    private final String deviceId;
    private final ExecutorService worker;
    private final Consumer<State> listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean closed;
    private BroadcastReceiver receiver;

    MyDevicesPanelData(Context app, String deviceId, ExecutorService worker, Consumer<State> listener) {
        this.app = app;
        this.deviceId = deviceId;
        this.worker = worker;
        this.listener = listener;
    }

    void start() {
        if (deviceId == null) return;
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (closed || intent == null || !MyDevicesWire.ACTION_SYNC.equals(intent.getAction())) return;
                int uid = getSentFromUid();
                String pkg = getSentFromPackage();
                if (uid < 0 || !TargetProfile.HEALTH.packageName.equals(pkg) || intent.getComponent() != null
                        || !TargetProfile.MY_DEVICES.packageName.equals(intent.getPackage())
                        || (intent.getFlags() & Intent.FLAG_RECEIVER_REGISTERED_ONLY) == 0) return;
                PendingResult pending = goAsync();
                try {
                    worker.execute(() -> {
                        try {
                            if (closed || !SenderVerifier.verifyReminderSender(app, TargetProfile.HEALTH, uid, pkg)) return;
                            MyDevicesCardCodec.CardSnapshot snapshot = MyDevicesWire.fromSyncIntent(intent);
                            if (snapshot == null || !deviceId.equals(snapshot.deviceId())) return;
                            Bitmap image = decode(intent.getByteArrayExtra(MyDevicesWire.EXTRA_ICON_PNG));
                            if (image == null) image = cachedImage();
                            publish(new State(snapshot, image, true));
                        } catch (RuntimeException error) {
                            ProbeLog.failure("MYDEVICES_PANEL_STATE_FAILED", error);
                        } finally { pending.finish(); }
                    });
                } catch (RuntimeException stopped) { pending.finish(); }
            }
        };
        try {
            app.registerReceiver(receiver, new IntentFilter(MyDevicesWire.ACTION_SYNC), Context.RECEIVER_EXPORTED);
        } catch (RuntimeException error) {
            receiver = null;
            ProbeLog.failure("MYDEVICES_PANEL_STATE_SUBSCRIBE_FAILED", error);
        }
        worker.execute(() -> {
            if (closed) return;
            try {
                // Own module cache schema, shared UID with the main MyDevices bridge. Treat it
                // strictly as cached data: never infer a live connection from a saved snapshot.
                SharedPreferences prefs = app.getSharedPreferences(
                        BuildConfig.APPLICATION_ID + ".mydevices_card_cache_v1", Context.MODE_PRIVATE);
                if (deviceId.equals(prefs.getString("deviceId", ""))) {
                    MyDevicesCardCodec.CardSnapshot cached = new MyDevicesCardCodec.CardSnapshot(deviceId,
                            prefs.getString("watchName", "HUAWEI WATCH"), "", false,
                            prefs.getInt("battery", -1), false, prefs.getLong("updatedAt", 0));
                    publish(new State(cached, cachedImage(), false));
                }
                if (!closed) MyDevicesWire.requestPullFromHealth(app);
            } catch (RuntimeException error) {
                ProbeLog.failure("MYDEVICES_PANEL_STATE_PULL_FAILED", error);
            }
        });
    }

    private Bitmap cachedImage() {
        // Never select another watch's image, even when its file is newer.
        File[] images = new File(app.getCacheDir(), "device_image").listFiles((dir, name) ->
                MyDevicesIconCache.belongsTo(deviceId, name));
        if (images == null) return null;
        File latest = null;
        for (File image : images) {
            if (image.length() > 64 && image.length() <= 220 * 1024
                    && (latest == null || image.lastModified() > latest.lastModified())) latest = image;
        }
        if (latest == null) return null;
        try { return decode(Files.readAllBytes(latest.toPath())); }
        catch (Exception ignored) { return null; }
    }

    private static Bitmap decode(byte[] bytes) {
        if (bytes == null || bytes.length <= 64 || bytes.length > 220 * 1024) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0 || options.outWidth > 8192 || options.outHeight > 8192) return null;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 512) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    private void publish(State state) {
        main.post(() -> { if (!closed) listener.accept(state); });
    }

    @Override public void close() {
        closed = true;
        if (receiver != null) {
            try { app.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
            receiver = null;
        }
    }
}

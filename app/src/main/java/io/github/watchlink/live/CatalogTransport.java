package io.github.watchlink.live;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.setup.WatchLinkPrefs;

/**
 * Ships the catalog snapshot from the UMS process to the WatchLink UI.
 * Both transports are implemented; {@link #MODE} selects the active one. The module's
 * RemotePreferences instance inside a hooked host process is read-only on LSPosed (its
 * {@code edit()} throws UnsupportedOperationException), so the explicit-package broadcast
 * (UID tagged, received by {@link CatalogBroadcastReceiver}) is the active transport.
 */
public final class CatalogTransport {
    public enum Mode { REMOTE_PREFS, BROADCAST }

    /** Active transport; the host process can only read RemotePreferences, so publish via broadcast. */
    public static final Mode MODE = Mode.BROADCAST;
    public static final String BROADCAST_ACTION = BuildConfig.APPLICATION_ID + ".live.CATALOG_SNAPSHOT";
    public static final String EXTRA_SNAPSHOT = "snapshot";
    public static final String EXTRA_SENDER_UID = "senderUid";
    /** App-private store written by receivers; readable even when LSPosed is still binding. */
    private static final String LOCAL_STORE = "watchlink_live_channel_v1";

    private final Mode mode;
    private final Context app;
    private final SharedPreferences remote;
    private volatile String lastSnapshot;

    public CatalogTransport(Context app, SharedPreferences remote) {
        this(MODE, app, remote);
    }

    public CatalogTransport(Mode mode, Context app, SharedPreferences remote) {
        this.mode = mode == null ? Mode.REMOTE_PREFS : mode;
        this.app = app;
        this.remote = remote;
    }

    public Mode mode() {
        return mode;
    }

    /** Publishes the latest snapshot; returns true when a send was attempted. */
    public boolean publish(String snapshotJson) {
        if (snapshotJson == null || snapshotJson.isEmpty()) return false;
        // A broadcast cannot confirm delivery: if the app was not running the frame is lost,
        // so identical snapshots are re-sent on the next debounced publish (already 15 s apart).
        if (mode == Mode.REMOTE_PREFS && snapshotJson.equals(lastSnapshot)) return false;
        boolean sent;
        try {
            sent = mode == Mode.BROADCAST ? broadcast(snapshotJson) : writeRemote(snapshotJson);
        } catch (RuntimeException unavailable) {
            io.github.watchlink.alarm.probe.ProbeLog.info("CATALOG_WRITE_FAILED type="
                    + unavailable.getClass().getSimpleName() + " len=" + snapshotJson.length());
            return false;
        }
        if (!sent) {
            io.github.watchlink.alarm.probe.ProbeLog.info("CATALOG_WRITE_UNAVAILABLE mode=" + mode
                    + " len=" + snapshotJson.length());
        }
        if (sent) lastSnapshot = snapshotJson;
        return sent;
    }

    private boolean writeRemote(String snapshotJson) {
        if (remote == null) return false;
        // commit() is synchronous so a rejected/uncommitted write is reported instead of being
        // silently lost in apply()'s background flush (callers already run on a worker thread).
        return remote.edit().putString(WatchLinkPrefs.KEY_LIVE_CATALOG_SNAPSHOT, snapshotJson).commit();
    }

    private boolean broadcast(String snapshotJson) {
        if (app == null) return false;
        try {
            Intent intent = new Intent(BROADCAST_ACTION)
                    .setPackage(BuildConfig.APPLICATION_ID)
                    .putExtra(EXTRA_SNAPSHOT, snapshotJson)
                    .putExtra(EXTRA_SENDER_UID, android.os.Process.myUid());
            sendWithIdentity(app, intent);
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /**
     * Sends a broadcast that exposes the caller's UID/package to the receiver. Android 14+
     * hides sender identity from manifest receivers unless the sender opts in, and the
     * receivers' trusted-sender check depends on {@code getSentFromUid()}.
     */
    public static void sendWithIdentity(Context context, Intent intent) {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            android.os.Bundle options = android.app.BroadcastOptions.makeBasic()
                    .setShareIdentityEnabled(true).toBundle();
            context.sendBroadcast(intent, null, options);
        } else {
            context.sendBroadcast(intent);
        }
    }

    /** Reads the latest snapshot stored by the UMS process (empty when absent). */
    public static String readSnapshot(SharedPreferences remote) {
        if (remote == null) return "";
        try {
            String value = remote.getString(WatchLinkPrefs.KEY_LIVE_CATALOG_SNAPSHOT, "");
            return value == null ? "" : value;
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    /** App-private copy delivered by receivers; the UI prefers it over the remote mirror. */
    public static String readLocal(Context app, String key) {
        if (app == null || key == null || key.isEmpty()) return "";
        try {
            String value = app.getSharedPreferences(LOCAL_STORE, Context.MODE_PRIVATE).getString(key, "");
            return value == null ? "" : value;
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    /** Stores one receiver-delivered value in the app-private channel store. */
    public static boolean writeLocal(Context app, String key, String value) {
        if (app == null || key == null || key.isEmpty() || value == null) return false;
        try {
            return app.getSharedPreferences(LOCAL_STORE, Context.MODE_PRIVATE)
                    .edit().putString(key, value).commit();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}

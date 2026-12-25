package io.github.watchlink.live;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.setup.WatchLinkPrefs;

/**
 * Ships the catalog snapshot from the UMS process to the WatchLink UI.
 * Both transports are implemented; {@link #MODE} selects the active one. RemotePreferences is
 * the default; the explicit-package broadcast (UID tagged) is the fallback if the hook process
 * cannot write shared preferences reliably.
 */
public final class CatalogTransport {
    public enum Mode { REMOTE_PREFS, BROADCAST }

    /** Active transport; decided by the on-device spike in W6 before shipping. */
    public static final Mode MODE = Mode.REMOTE_PREFS;
    public static final String BROADCAST_ACTION = BuildConfig.APPLICATION_ID + ".live.CATALOG_SNAPSHOT";
    public static final String EXTRA_SNAPSHOT = "snapshot";
    public static final String EXTRA_SENDER_UID = "senderUid";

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

    /** Publishes only when the snapshot content changed; returns true when a send was attempted. */
    public boolean publish(String snapshotJson) {
        if (snapshotJson == null || snapshotJson.isEmpty()) return false;
        if (snapshotJson.equals(lastSnapshot)) return false;
        boolean sent = mode == Mode.BROADCAST ? broadcast(snapshotJson) : writeRemote(snapshotJson);
        if (sent) lastSnapshot = snapshotJson;
        return sent;
    }

    private boolean writeRemote(String snapshotJson) {
        if (remote == null) return false;
        try {
            remote.edit().putString(WatchLinkPrefs.KEY_LIVE_CATALOG_SNAPSHOT, snapshotJson).apply();
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private boolean broadcast(String snapshotJson) {
        if (app == null) return false;
        try {
            Intent intent = new Intent(BROADCAST_ACTION)
                    .setPackage(BuildConfig.APPLICATION_ID)
                    .putExtra(EXTRA_SNAPSHOT, snapshotJson)
                    .putExtra(EXTRA_SENDER_UID, android.os.Process.myUid());
            app.sendBroadcast(intent);
            return true;
        } catch (RuntimeException unavailable) {
            return false;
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
}

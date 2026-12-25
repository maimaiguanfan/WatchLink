package io.github.watchlink.live;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import io.github.watchlink.setup.WatchLinkPrefs;
import java.util.Objects;

/**
 * Fallback receiver for {@link CatalogTransport.Mode#BROADCAST}: the UMS process sends the
 * catalog snapshot to this application package, and this receiver persists it into the same
 * shared preference the UI reads.
 *
 * A package-restricted broadcast can still be targeted by other apps, so the sender UID is
 * resolved to its package list and must own {@code com.oplus.pantanal.ums}. The snapshot body
 * is size-checked and must look like the versioned JSON snapshot.
 */
public final class CatalogBroadcastReceiver extends BroadcastReceiver {
    static final String UMS_PACKAGE = "com.oplus.pantanal.ums";
    private static final int MAX_SNAPSHOT_CHARS = CatalogSnapshot.MAX_BYTES * 2;

    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!CatalogTransport.BROADCAST_ACTION.equals(intent.getAction())) return;
        String snapshot = intent.getStringExtra(CatalogTransport.EXTRA_SNAPSHOT);
        if (snapshot == null || snapshot.isEmpty() || snapshot.length() > MAX_SNAPSHOT_CHARS) return;
        if (!snapshot.startsWith("{\"v\":")) return;
        int senderUid;
        if (Build.VERSION.SDK_INT >= 34) {
            senderUid = getSentFromUid();
        } else {
            senderUid = intent.getIntExtra(CatalogTransport.EXTRA_SENDER_UID, -1);
        }
        String[] packages;
        try {
            packages = context.getPackageManager().getPackagesForUid(senderUid);
        } catch (RuntimeException ignored) {
            packages = null;
        }
        if (!trustedSender(packages)) return;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            SharedPreferences prefs = app.getSharedPreferences(WatchLinkPrefs.GROUP, Context.MODE_PRIVATE);
            prefs.edit().putString(WatchLinkPrefs.KEY_LIVE_CATALOG_SNAPSHOT, snapshot).apply();
        } catch (RuntimeException ignored) {
            // Storage unavailable: leave the last snapshot in place.
        }
    }

    /** Only a sender UID that owns the UMS package (the hooked process) may supply a snapshot. */
    static boolean trustedSender(String[] uidPackages) {
        if (uidPackages == null) return false;
        for (String pkg : uidPackages) {
            if (Objects.equals(UMS_PACKAGE, pkg)) return true;
        }
        return false;
    }
}

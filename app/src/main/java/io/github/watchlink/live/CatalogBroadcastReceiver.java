package io.github.watchlink.live;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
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
        // Sender UID comes from the system on API 34+; older releases cannot attest the sender,
        // and the module only ships on ColorOS 17, so reject instead of trusting intent extras.
        if (Build.VERSION.SDK_INT < 34) return;
        int senderUid = getSentFromUid();
        String[] packages;
        try {
            packages = context.getPackageManager().getPackagesForUid(senderUid);
        } catch (RuntimeException ignored) {
            packages = null;
        }
        if (!trustedSender(packages)) {
            io.github.watchlink.alarm.probe.ProbeLog.info("LIVE_CHANNEL_REJECTED uid=" + senderUid
                    + " pkgs=" + (packages == null ? -1 : packages.length));
            return;
        }
        io.github.watchlink.alarm.probe.ProbeLog.info("LIVE_CATALOG_RECEIVED");
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            // The UI reads the app-private copy first; it survives a cold start where LSPosed is
            // not bound yet. The remote mirror lets the UMS process carry the last catalog over.
            if (!snapshot.equals(CatalogTransport.readLocal(app, WatchLinkPrefs.KEY_LIVE_CATALOG_SNAPSHOT))) {
                CatalogTransport.writeLocal(app, WatchLinkPrefs.KEY_LIVE_CATALOG_SNAPSHOT, snapshot);
            }
            io.github.watchlink.setup.ModuleScope.writeLiveCatalogSnapshot(snapshot, ok -> { });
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

package io.github.watchlink.live;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.setup.ModuleScope;
import io.github.watchlink.setup.WatchLinkPrefs;

/**
 * Receives one official-icon response frame broadcast by the UMS process (the host-side
 * RemotePreferences is read-only on LSPosed). The frame is validated, the sender UID must own
 * {@code com.oplus.pantanal.ums}, then it is cached app-privately and mirrored to the shared
 * RemotePreferences the UI reads.
 */
public final class LiveIconResponseReceiver extends BroadcastReceiver {
    public static final String ACTION = BuildConfig.APPLICATION_ID + ".live.ICON_RESPONSE";
    public static final String EXTRA_RESPONSE = "response";
    public static final String EXTRA_SENDER_UID = "senderUid";
    private static final int MAX_FRAME_CHARS = LiveIconWire.MAX_RESPONSE_CHARS + 64;

    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!ACTION.equals(intent.getAction())) return;
        String response = intent.getStringExtra(EXTRA_RESPONSE);
        if (response == null || response.isEmpty() || response.length() > MAX_FRAME_CHARS) return;
        if (LiveIconWire.decodeResponse(response) == null) return;
        if (Build.VERSION.SDK_INT < 34) return;
        int senderUid = getSentFromUid();
        String[] packages;
        try {
            packages = context.getPackageManager().getPackagesForUid(senderUid);
        } catch (RuntimeException ignored) {
            packages = null;
        }
        if (!CatalogBroadcastReceiver.trustedSender(packages)) {
            io.github.watchlink.alarm.probe.ProbeLog.info("LIVE_CHANNEL_REJECTED");
            return;
        }
        io.github.watchlink.alarm.probe.ProbeLog.info("LIVE_ICON_RECEIVED");
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            CatalogTransport.writeLocal(app, WatchLinkPrefs.KEY_LIVE_ICON_RESPONSE, response);
            ModuleScope.writeLiveIconResponse(response, ok -> { });
        } catch (RuntimeException ignored) {
            // Storage unavailable: leave the previous response in place.
        }
    }
}

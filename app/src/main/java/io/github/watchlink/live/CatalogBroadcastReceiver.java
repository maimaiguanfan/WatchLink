package io.github.watchlink.live;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.alarm.probe.SenderVerifier;
import io.github.watchlink.alarm.probe.TargetProfile;
import io.github.watchlink.validation.DailyAlarmWire;
import java.util.function.Consumer;

/** Transient response channel. Register only while the source page is resumed. */
public final class CatalogBroadcastReceiver extends BroadcastReceiver {
    private final Consumer<String> snapshot;
    private final Consumer<String> icon;
    private boolean registered;
    private String pendingToken;

    public CatalogBroadcastReceiver(Consumer<String> snapshot, Consumer<String> icon) {
        this.snapshot = snapshot;
        this.icon = icon;
    }

    public boolean open(Context app) {
        if (Build.VERSION.SDK_INT < 34) return false;
        if (registered) return true;
        IntentFilter filter = new IntentFilter(CatalogTransport.CATALOG);
        filter.addAction(CatalogTransport.ICON);
        try {
            app.registerReceiver(this, filter, Context.RECEIVER_EXPORTED);
            registered = true;
            return true;
        } catch (RuntimeException failure) {
            ProbeLog.failure("LIVE_CHANNEL_REJECTED", failure);
            return false;
        }
    }

    public void expect(String token) {
        if (registered) pendingToken = token;
    }

    static boolean matches(String expected, String received) {
        return DailyAlarmWire.isRun(expected) && expected.equals(received);
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (!registered || Build.VERSION.SDK_INT < 34 || intent == null
                || !BuildConfig.APPLICATION_ID.equals(intent.getPackage()) || intent.getComponent() != null
                || (intent.getFlags() & Intent.FLAG_RECEIVER_REGISTERED_ONLY) == 0) return;
        if (!SenderVerifier.verifyReminderSender(context, TargetProfile.UMS, getSentFromUid(), getSentFromPackage())) {
            ProbeLog.info("LIVE_CHANNEL_REJECTED");
            return;
        }
        try {
            String frame = intent.getStringExtra(CatalogTransport.FRAME);
            if (CatalogTransport.CATALOG.equals(intent.getAction())) {
                if (!matches(pendingToken, intent.getStringExtra(CatalogTransport.TOKEN))
                        || !CatalogTransport.validSnapshot(frame)) return;
                pendingToken = null;
                snapshot.accept(frame);
                ProbeLog.info("LIVE_CATALOG_RECEIVED");
            } else if (CatalogTransport.ICON.equals(intent.getAction())
                    && frame != null && frame.length() <= LiveIconWire.MAX_RESPONSE_CHARS) {
                icon.accept(frame);
            }
        } catch (RuntimeException failure) {
            ProbeLog.failure("LIVE_CHANNEL_REJECTED", failure);
        }
    }

    public void close(Context app) {
        if (!registered) return;
        registered = false;
        pendingToken = null;
        try { app.unregisterReceiver(this); } catch (RuntimeException ignored) {}
    }
}

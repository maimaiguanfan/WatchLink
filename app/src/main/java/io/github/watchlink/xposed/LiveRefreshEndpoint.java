package io.github.watchlink.xposed;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import androidx.annotation.RequiresApi;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.alarm.probe.SenderVerifier;
import io.github.watchlink.alarm.probe.TargetProfile;
import io.github.watchlink.live.LiveRefreshWire;
import io.github.watchlink.validation.DailyAlarmWire;
import io.github.watchlink.validation.PendingBroadcasts;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Source-side endpoint; all verification and snapshot reads run on the existing host worker. */
@RequiresApi(34)
final class LiveRefreshEndpoint implements AutoCloseable {
    private final PendingBroadcasts broadcasts = new PendingBroadcasts();
    private final Context app;
    private final BroadcastReceiver receiver;
    private volatile boolean closed;
    LiveRefreshEndpoint(Context app, Executor worker, Consumer<String> capture) {
        this.app = app;
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (closed || intent == null || !LiveRefreshWire.REQUEST.equals(intent.getAction())
                        || !app.getPackageName().equals(intent.getPackage()) || intent.getComponent() != null
                        || (intent.getFlags() & Intent.FLAG_RECEIVER_REGISTERED_ONLY) == 0) return;
                int uid = getSentFromUid(); String pkg = getSentFromPackage();
                PendingResult pending = goAsync();
                broadcasts.execute(worker, pending::finish, () -> {
                    try {
                        String token = intent.getStringExtra("token");
                        if (!closed && LiveRefreshWire.fresh(intent) && DailyAlarmWire.isRun(token)
                                && SenderVerifier.verifyReminderSender(app, TargetProfile.HEALTH, uid, pkg)) capture.accept(token);
                    } catch (RuntimeException err) { ProbeLog.failure("LIVE_REFRESH_SOURCE", err); }
                });
            }
        };
        app.registerReceiver(receiver, new IntentFilter(LiveRefreshWire.REQUEST), Context.RECEIVER_EXPORTED);
    }
    @Override public void close() {
        broadcasts.close();
        closed = true;
        try { app.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
    }
}

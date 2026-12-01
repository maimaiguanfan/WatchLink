package io.github.watchlink.live;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import androidx.annotation.RequiresApi;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.alarm.probe.TargetProfile;
import io.github.watchlink.validation.DailyAlarmWire;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Bounded, registered-host-only snapshot exchange. Receiver must authenticate OS sender identity. */
@RequiresApi(34)
public final class LiveRefreshWire {
    public static final String REQUEST = BuildConfig.APPLICATION_ID + ".live.REFRESH_V1";
    public static final String SNAPSHOT = BuildConfig.APPLICATION_ID + ".live.SNAPSHOT_V1";
    public static final String READY = BuildConfig.APPLICATION_ID + ".live.READY_V1";
    public static final int MAX_ITEMS = 32;
    public record Snapshot(List<LiveWindowPayload> payloads, Set<String> retained, boolean complete) {}
    private LiveRefreshWire() {}
    private static Intent message(String action, String pkg) {
        return DailyAlarmWire.route(action, pkg).putExtra("at", System.currentTimeMillis())
                .putExtra("elapsed", SystemClock.elapsedRealtime());
    }
    public static boolean fresh(Intent i) {
        return DailyAlarmWire.inWindow(i.getLongExtra("at", 0), i.getLongExtra("elapsed", -1), 15_000L);
    }
    public static void request(Context app, String pkg, String token) {
        DailyAlarmWire.send(app, message(REQUEST, pkg).putExtra("token", token));
    }
    public static void ready(Context app) {
        DailyAlarmWire.send(app, message(READY, TargetProfile.HEALTH.packageName));
    }
    public static void reply(Context app, String token, List<LiveWindowPayload> payloads,
                             Set<String> retained, boolean complete) {
        ArrayList<Intent> items = new ArrayList<>();
        for (LiveWindowPayload p : payloads) {
            if (items.size() == MAX_ITEMS) { complete = false; break; }
            items.add(LiveWindowWire.toIntent(p));
        }
        ArrayList<String> keys = new ArrayList<>();
        for (String key : retained) {
            if (keys.size() == 128) { complete = false; break; }
            keys.add(key);
        }
        DailyAlarmWire.send(app, message(SNAPSHOT, TargetProfile.HEALTH.packageName)
                .putExtra("token", token).putExtra("complete", complete)
                .putParcelableArrayListExtra("items", items).putStringArrayListExtra("retained", keys));
    }
    public static Snapshot decode(Intent intent, String source) {
        ArrayList<Intent> raw = intent.getParcelableArrayListExtra("items", Intent.class);
        ArrayList<String> keys = intent.getStringArrayListExtra("retained");
        if (raw == null || raw.size() > MAX_ITEMS || keys == null || keys.size() > 128) return null;
        String prefix = LiveWindowPayload.SOURCE_UMS.equals(source) ? "ums:" : "daemon:";
        List<LiveWindowPayload> payloads = new ArrayList<>();
        for (Intent item : raw) {
            LiveWindowPayload p = LiveWindowWire.fromIntent(item, source);
            if (p == null || !p.stableKey().startsWith(prefix) || p.isGameFlashback()
                    || p.operation() == LiveWindowPayload.OP_CLOSE) return null;
            payloads.add(p);
        }
        for (String key : keys) if (key == null || key.length() > 160 || !key.startsWith(prefix)) return null;
        return new Snapshot(payloads, Set.copyOf(keys), intent.getBooleanExtra("complete", false));
    }
}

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
import io.github.watchlink.live.LiveRefreshSession.Snapshot;

/** Bounded, registered-host-only snapshot exchange. Receiver must authenticate OS sender identity. */
@RequiresApi(34)
public final class LiveRefreshWire {
    // Separate actions keep an older host from treating the first page as a complete snapshot.
    public static final String REQUEST = BuildConfig.APPLICATION_ID + ".live.REFRESH_V3";
    public static final String SNAPSHOT = BuildConfig.APPLICATION_ID + ".live.SNAPSHOT_V3";
    public static final String READY = BuildConfig.APPLICATION_ID + ".live.READY_V3";
    public static final int MAX_ITEMS = 32;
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
        List<LiveWindowPayload> bounded = payloads.subList(0, Math.min(payloads.size(), 128));
        if (payloads.size() > 128 || retained.size() > 128) complete = false;
        ArrayList<String> keys = new ArrayList<>(retained.stream().limit(128).toList());
        int pages = Math.max(1, (bounded.size() + MAX_ITEMS - 1) / MAX_ITEMS);
        for (int page = 0; page < pages; page++) {
            ArrayList<Intent> items = new ArrayList<>();
            for (int i = page * MAX_ITEMS; i < Math.min(bounded.size(), (page + 1) * MAX_ITEMS); i++)
                items.add(LiveWindowWire.toIntent(bounded.get(i)));
            DailyAlarmWire.send(app, message(SNAPSHOT, TargetProfile.HEALTH.packageName)
                    .putExtra("token", token).putExtra("complete", complete)
                    .putExtra("page", page).putExtra("pages", pages)
                    .putParcelableArrayListExtra("items", items).putStringArrayListExtra("retained", keys));
        }
    }
    public static Snapshot decode(Intent intent, String source) {
        int page = intent.getIntExtra("page", 0), pages = intent.getIntExtra("pages", 1);
        if (pages < 1 || pages > 4 || page < 0 || page >= pages) return null;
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
        return new Snapshot(payloads, Set.copyOf(keys), intent.getBooleanExtra("complete", false), page, pages);
    }
}

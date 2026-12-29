package io.github.watchlink.live;

import android.content.Context;
import androidx.annotation.RequiresApi;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.validation.DailyAlarmWire;
import java.nio.charset.StandardCharsets;

/** UMS replies only to the running source page. Host RemotePreferences are read-only. */
public final class CatalogTransport {
    static final String CATALOG = BuildConfig.APPLICATION_ID + ".live.CATALOG_SNAPSHOT";
    static final String ICON = BuildConfig.APPLICATION_ID + ".live.ICON_RESPONSE";
    static final String TOKEN = "token";
    static final String FRAME = "frame";

    private CatalogTransport() {}

    static boolean validSnapshot(String value) {
        return value != null && value.length() <= CatalogSnapshot.MAX_BYTES
                && value.startsWith("{\"v\":" + CatalogSnapshot.VERSION + ",")
                && value.endsWith("}") && value.getBytes(StandardCharsets.UTF_8).length <= CatalogSnapshot.MAX_BYTES;
    }

    @RequiresApi(34)
    public static void reply(Context app, String token, String snapshot) {
        if (!DailyAlarmWire.isRun(token) || !validSnapshot(snapshot)) return;
        DailyAlarmWire.send(app, DailyAlarmWire.route(CATALOG, BuildConfig.APPLICATION_ID)
                .putExtra(TOKEN, token).putExtra(FRAME, snapshot));
    }

    @RequiresApi(34)
    public static void replyIcon(Context app, String response) {
        DailyAlarmWire.send(app, DailyAlarmWire.route(ICON, BuildConfig.APPLICATION_ID)
                .putExtra(FRAME, response));
    }
}

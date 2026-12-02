package io.github.watchlink.xposed;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.BitmapShader;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import androidx.annotation.RequiresApi;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.alarm.probe.ProbeLog;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Health 17.0.10.330, PhoneService defining loader. All preparation/transmission is worker-only. */
@RequiresApi(34)
final class HealthWechatPresentation {
    // A transport identity, not an installed package or a new Android component.
    static final String PACKAGE = BuildConfig.APPLICATION_ID + ".wechat";
    private final Context app;
    private final HostSettings settings;
    private volatile boolean active;
    private volatile Drawable icon;
    private volatile Object appInfo;
    private volatile boolean linksSupported;
    private Method managerGetter, modernSupport, legacySupport, enqueueApps, sendLegacy, encodeIcon;
    private Method deepLinkSupport, setPackage, setVersion, setName, setKind;
    private java.lang.reflect.Constructor<?> infoConstructor;
    private long lastAttempt;
    private String version;

    HealthWechatPresentation(Context app, HostSettings settings) {
        this.app = app; this.settings = settings;
    }

    void install(AlarmObserverInstaller installer) {
        try {
            Class<?> info = installer.target("mum");
            Class<?> util = installer.target("oby");
            Class<?> icons = installer.target("occ");
            infoConstructor = info.getConstructor();
            setPackage = installer.method(info, "e", void.class, false, String.class);
            setVersion = installer.method(info, "a", void.class, false, String.class);
            setName = installer.method(info, "d", void.class, false, String.class);
            setKind = installer.method(info, "b", void.class, false, int.class);
            managerGetter = installer.staticMethod(icons, "a", icons);
            modernSupport = installer.method(icons, "b", boolean.class, false);
            legacySupport = installer.method(icons, "o", boolean.class, true);
            enqueueApps = installer.method(icons, "c", void.class, true, List.class);
            sendLegacy = installer.method(icons, "d", void.class, true,
                    String.class, String.class, String.class, byte[].class);
            legacySupport.setAccessible(true);
            enqueueApps.setAccessible(true);
            sendLegacy.setAccessible(true);
            encodeIcon = installer.staticMethod(installer.target("nei"), "b", byte[].class,
                    String.class, Drawable.class);
            deepLinkSupport = installer.staticMethod(installer.target("ocr"), "b", boolean.class);
            Method infoLookup = installer.staticMethod(util, "a", info, String.class);
            Method iconLookup = installer.staticMethod(util, "c", Drawable.class, String.class);
            installer.intercept("health.wechat.icon.info", infoLookup, chain -> {
                Object cached = appInfo;
                return active && settings.isWechatSilentTakeoverEnabled() && cached != null && PACKAGE.equals(chain.getArg(0))
                        ? cached : chain.proceed();
            });
            installer.intercept("health.wechat.icon.drawable", iconLookup, chain -> {
                Drawable cached = icon;
                return active && settings.isWechatSilentTakeoverEnabled() && cached != null && PACKAGE.equals(chain.getArg(0))
                        ? cached : chain.proceed();
            });
            // Native callers may have inlined these small lookups before module installation.
            installer.deoptimize(installer.method(icons, "q", void.class, true));
            installer.deoptimize(installer.method(icons, "d", void.class, false, JSONObject.class));
            active = true;
        } catch (Throwable err) {
            ProbeLog.failure("WECHAT_PRESENTATION_UNAVAILABLE", err);
        }
    }

    /** Called before dispatch on the existing Health worker, never from an Xposed callback. */
    void prepare() {
        if (!active || !settings.isWechatSilentTakeoverEnabled()) return;
        long now = SystemClock.elapsedRealtime();
        if (lastAttempt != 0 && now - lastAttempt < 60_000) return;
        lastAttempt = now;
        try {
            linksSupported = Boolean.TRUE.equals(deepLinkSupport.invoke(null));
            PackageInfo pkg = app.getPackageManager().getPackageInfo(HealthWechatTakeover.WECHAT, 0);
            // A new icon revision invalidates both native metadata hashes and the old square cache.
            String nextVersion = Long.toString(Math.addExact(Math.multiplyExact(pkg.getLongVersionCode(), 10), 2));
            if (icon == null || !nextVersion.equals(version)) {
                Drawable source = app.getPackageManager().getApplicationIcon(HealthWechatTakeover.WECHAT);
                Bitmap sourceBitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888);
                source.setBounds(0, 0, 192, 192);
                source.draw(new Canvas(sourceBitmap));
                // Keep the native transfer dimensions. Transparent padding reduces the visible
                // glyph; an antialiased circular shader removes launcher-icon square corners.
                Bitmap bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888);
                BitmapShader shader = new BitmapShader(sourceBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                Matrix transform = new Matrix();
                transform.setScale(2f / 3f, 2f / 3f);
                transform.postTranslate(32, 32);
                shader.setLocalMatrix(transform);
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
                paint.setShader(shader);
                new Canvas(bitmap).drawCircle(96, 96, 64, paint);
                Object metadata = infoConstructor.newInstance();
                setPackage.invoke(metadata, PACKAGE);
                setVersion.invoke(metadata, nextVersion);
                setName.invoke(metadata, "微信");
                setKind.invoke(metadata, 1); // oby.a(String)'s installed-application metadata kind.
                icon = new BitmapDrawable(app.getResources(), bitmap);
                appInfo = metadata;
                version = nextVersion;
            }
            Object manager = managerGetter.invoke(null);
            boolean modern = Boolean.TRUE.equals(modernSupport.invoke(manager));
            if (modern) {
                // Native queue owns concurrency, capability filtering, hashing and file transfers.
                enqueueApps.invoke(manager, new ArrayList<>(List.of(PACKAGE)));
            }
            boolean legacy = Boolean.TRUE.equals(legacySupport.invoke(manager));
            if (legacy) {
                byte[] bytes = (byte[]) encodeIcon.invoke(null, PACKAGE, icon);
                if (bytes != null && bytes.length > 0) {
                    sendLegacy.invoke(manager, PACKAGE, "微信", version, bytes);
                }
            }
            ProbeLog.info("WECHAT_ICON_REQUESTED modern=" + modern + " legacy=" + legacy
                    + " link_capability=" + linksSupported);
        } catch (Exception | LinkageError err) {
            ProbeLog.failure("WECHAT_ICON_UNAVAILABLE", err);
        }
    }

    /** Only preserve an actual WeChat-provided watch target; never invent open-mode enums/URIs. */
    String sourceWatchLink(String raw) {
        if (!linksSupported || raw == null || raw.length() > 4096) return null;
        try {
            JSONArray candidates = new JSONArray(raw);
            if (candidates.length() > 4) return null;
            for (int i = 0; i < candidates.length(); i++) {
                JSONObject source = candidates.getJSONObject(i);
                if (!"com.tencent.wechatrtos".equals(source.optString("ping_package_name"))) continue;
                int remote = source.getInt("ping_open_remote");
                int type = source.getInt("ping_open_type");
                if (remote < 0 || remote > 255 || type < 0 || type > 255) continue;
                String className = source.optString("ping_class_name", "");
                String url = source.optString("ping_url", "");
                if (className.length() > 256 || url.length() > 1024) continue;
                JSONObject target = new JSONObject();
                target.put("ping_open_remote", remote).put("ping_open_type", type)
                        .put("ping_package_name", "com.tencent.wechatrtos")
                        .put("button_content", "打开微信");
                if (!className.isEmpty()) target.put("ping_class_name", className);
                if (!url.isEmpty()) target.put("ping_url", url);
                return new JSONArray().put(target).toString();
            }
        } catch (Exception ignored) { }
        return null;
    }

    void reconnect() { lastAttempt = 0; }
    void close() { active = false; linksSupported = false; icon = null; appInfo = null; }
}

package io.github.watchlink.xposed;

import android.content.Context;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.RequiresApi;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.live.LiveWindowPayload;
import io.github.watchlink.live.LiveWindowTracker;
import io.github.watchlink.live.LiveWindowFlush;
import io.github.watchlink.live.LiveWindowWire;
import io.github.watchlink.live.LiveRefreshWire;
import io.github.watchlink.live.PantanalFluidParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Channel B Fluid Cloud observer inside com.oplus.pantanal.ums (ColorOS Pantanal UMS).
 * Captures active Pantanal Fluid Cloud cards via:
 *   1. Decision ContentProvider (content://com.oplus.pantanal.ums.decision/systemui/services) + ContentObserver
 *   2. Real-time strategy push/remove hooks (dynamically resolved via UmsSymbolResolver)
 * Explicitly excludes Clock timer/stopwatch cards and never hooks SystemUI.
 */
@RequiresApi(34)
final class UmsFluidBridge {
    private static final Uri DECISION_SYSUI_URI =
            Uri.parse("content://com.oplus.pantanal.ums.decision/systemui/services");
    private static final String DECISION_KEY_PREFIX = "ums:";
    private static final String GAME_DECISION_KEY_PREFIX = LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX + DECISION_KEY_PREFIX;
    private static final int MAX_PROTO_BYTES = 65_536;
    private static final long DEBOUNCE_SYNC_MS = 280L;

    private final Context app;
    private final HostSettings settings;
    private final String[] sources;
    private final LiveWindowTracker tracker = new LiveWindowTracker();
    private final Map<Integer, String> cardTypeToStableKey = new ConcurrentHashMap<>();
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "WatchLink-ums-fluid");
        t.setDaemon(true);
        return t;
    });

    private final LiveWindowFlush pendingUpdates = new LiveWindowFlush(
            tracker, worker, SystemClock::elapsedRealtime, payload -> {
                if (this.installed && isPayloadEnabled(payload)) sendToHealth(payload, false);
            });
    private int incompleteSnapshotRetries;
    private static final int MAX_SNAPSHOT_RETRIES = 3;
    private ContentObserver decisionObserver;
    private ScheduledFuture<?> pendingDecisionSync;
    private Method parseClientProto;
    private Method parseUiProto;
    private volatile boolean installed;
    private HostStartupCapture startup;
    private LiveRefreshEndpoint refreshEndpoint;

    UmsFluidBridge(Context app, HostSettings settings, String[] sources) {
        this.app = app;
        this.settings = settings;
        this.sources = sources;
        worker.setRemoveOnCancelPolicy(true);
    }

    void install(AlarmObserverInstaller installer, HostStartupCapture early) {
        startup = early;
        resolveProtoParsers(installer);

        ApkSymbolCache cache = new ApkSymbolCache(app, "ums");
        UmsSymbolResolver.Symbols symbols = UmsSymbolResolver.resolve(installer, cache, sources);
        String resolverSource = symbols != null && symbols.complete() ? symbols.source() : "DEGRADED";
        ProbeLog.info("UMS_SYMBOLS_RESOLVED source=UMS resolver=" + resolverSource);

        boolean strategyHooked = symbols != null && symbols.complete() && installStrategyHooks(installer, symbols);
        if (!strategyHooked && startup != null) { startup.close(); startup = null; }
        installPolicyUnobserveHook(installer);
        registerDecisionObserver();

        settings.onLiveWindowChanged(enabled -> {
            if (Boolean.TRUE.equals(enabled)) {
                scheduleDecisionSync(100L);
            } else {
                worker.execute(() -> {
                    tracker.closeSourceGroup(false);
                    cardTypeToStableKey.values().removeIf(k -> !k.startsWith(LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX));
                });
            }
        });
        settings.onGameFlashbackChanged(enabled -> {
            if (Boolean.TRUE.equals(enabled)) {
                scheduleDecisionSync(100L);
            } else {
                worker.execute(() -> {
                    tracker.closeGameFlashback();
                    cardTypeToStableKey.values().removeIf(k -> k.startsWith(LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX));
                });
            }
        });

        installed = true;
        refreshEndpoint = new LiveRefreshEndpoint(app, worker, this::syncDecisionSnapshotOnWorker);
        LiveRefreshWire.ready(app);
        if (startup != null) startup.attach((key, event) -> worker.execute(() -> {
            if (event == null) handleRemoveOnWorker(Integer.parseInt(key));
            else if (io.github.watchlink.validation.PhoneRingWire.fresh(event.at(), event.elapsed(),
                    System.currentTimeMillis(), SystemClock.elapsedRealtime()))
                handlePushOnWorker((Integer) event.args()[0], (String) event.args()[1], (byte[]) event.args()[2]);
        }));
        ProbeLog.info("UMS_LIVE_READY source=UMS resolver=" + (strategyHooked ? resolverSource : "DEGRADED"));
        if (anyLiveFeatureEnabled()) {
            scheduleDecisionSync(1_000L);
        }
    }

    private boolean anyLiveFeatureEnabled() {
        return settings.isLiveWindowEnabled() || settings.isGameFlashbackEnabled();
    }

    private boolean isPayloadEnabled(LiveWindowPayload payload) {
        if (payload == null) return false;
        return payload.isGameFlashback() ? settings.isGameFlashbackEnabled() : settings.isLiveWindowEnabled();
    }

    void close() {
        installed = false;
        if (refreshEndpoint != null) { refreshEndpoint.close(); refreshEndpoint = null; }
        settings.onLiveWindowChanged(null);
        settings.onGameFlashbackChanged(null);
        if (pendingDecisionSync != null) {
            pendingDecisionSync.cancel(false);
            pendingDecisionSync = null;
        }
        if (decisionObserver != null) {
            try { app.getContentResolver().unregisterContentObserver(decisionObserver); }
            catch (RuntimeException ignored) {}
            decisionObserver = null;
        }
        pendingUpdates.close();
        tracker.closeAll();
        cardTypeToStableKey.clear();
        worker.shutdownNow();
    }

    private void resolveProtoParsers(AlarmObserverInstaller installer) {
        try {
            Class<?> c = installer.target("com.oplus.pantanal.ums.cardservice.valueobject.model.UIDataClientProto");
            parseClientProto = c.getMethod("parseFrom", byte[].class);
        } catch (Throwable ignored) {}
        try {
            Class<?> c = installer.target("com.oplus.pantanal.ums.cardservice.valueobject.model.UIDataProto");
            parseUiProto = c.getMethod("parseFrom", byte[].class);
        } catch (Throwable ignored) {}
    }

    private boolean installStrategyHooks(AlarmObserverInstaller installer, UmsSymbolResolver.Symbols symbols) {
        try {
            Class<?> strategyCls = installer.target(symbols.strategyClass());
            Class<?> idCls = installer.target(UmsSymbolResolver.CARD_IDENTIFY);
            Method pushMethod = null;
            Method removeMethod = null;
            for (Method m : strategyCls.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (symbols.pushMethod().equals(m.getName()) && p.length == 3
                        && p[0] == idCls && p[1] == byte[].class) {
                    pushMethod = m;
                } else if (symbols.removeMethod().equals(m.getName()) && p.length == 1 && p[0] == idCls) {
                    removeMethod = m;
                }
            }
            if (pushMethod == null || removeMethod == null) return false;
            if (startup != null && startup.matches(pushMethod, removeMethod)) return true;
            if (startup != null) { startup.close(); startup = null; }

            installer.observe("ums.fluid.push", pushMethod, (chain, result) -> {
                if (!installed || !anyLiveFeatureEnabled()) return;
                Object cardIdObj = chain.getArg(0);
                Object rawArg = chain.getArg(1);
                if (cardIdObj == null || !(rawArg instanceof byte[] bytes) || bytes.length == 0 || bytes.length > MAX_PROTO_BYTES) {
                    return;
                }
                int cardType = callInt(cardIdObj, "getCardType", -1);
                String widgetCode = callStr(cardIdObj, "getWidgetCode");
                byte[] copy = bytes.clone();
                worker.execute(() -> handlePushOnWorker(cardType, widgetCode, copy));
            });

            installer.observe("ums.fluid.remove", removeMethod, (chain, result) -> {
                if (!installed || !anyLiveFeatureEnabled()) return;
                Object cardIdObj = chain.getArg(0);
                int cardType = cardIdObj == null ? -1 : callInt(cardIdObj, "getCardType", -1);
                worker.execute(() -> handleRemoveOnWorker(cardType));
            });
            return true;
        } catch (Throwable err) {
            ProbeLog.failure("UMS_LIVE_READY", err);
            return false;
        }
    }

    private void installPolicyUnobserveHook(AlarmObserverInstaller installer) {
        try {
            Class<?> policyCls = installer.target("com.oplus.pantanal.ums.cardservice.valueobject.policy.UiDataChannelPolicy");
            Method unObserve = policyCls.getDeclaredMethod("unObserve", String.class);
            installer.observe("ums.fluid.unobserve", unObserve, (chain, result) -> {
                if (installed && anyLiveFeatureEnabled()) {
                    scheduleDecisionSync(DEBOUNCE_SYNC_MS);
                }
            });
        } catch (Throwable ignored) {}
    }

    private void registerDecisionObserver() {
        try {
            ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override public void onChange(boolean selfChange) {
                    if (installed && anyLiveFeatureEnabled()) {
                        scheduleDecisionSync(DEBOUNCE_SYNC_MS);
                    }
                }
            };
            app.getContentResolver().registerContentObserver(DECISION_SYSUI_URI, true, observer);
            decisionObserver = observer;
        } catch (RuntimeException err) {
            ProbeLog.failure("UMS_LIVE_READY", err);
        }
    }

    private void scheduleDecisionSync(long delayMs) {
        scheduleDecisionSync(delayMs, true);
    }

    private void scheduleDecisionSync(long delayMs, boolean newObservation) {
        if (!installed) return;
        try {
            synchronized (this) {
                if (newObservation) incompleteSnapshotRetries = 0;
                if (pendingDecisionSync != null) pendingDecisionSync.cancel(false);
                pendingDecisionSync = worker.schedule(() -> syncDecisionSnapshotOnWorker(), delayMs, TimeUnit.MILLISECONDS);
            }
        } catch (RuntimeException ignored) {}
    }

    private synchronized void retryIncompleteSnapshot() {
        if (incompleteSnapshotRetries >= MAX_SNAPSHOT_RETRIES || !installed || !anyLiveFeatureEnabled()) return;
        long delay = 1_000L << incompleteSnapshotRetries++;
        scheduleDecisionSync(delay, false);
    }

    private void closeCapturedKey(String key) {
        if (key == null || key.isEmpty()) return;
        LiveWindowPayload close = tracker.onRemove(key);
        if (close != null) sendToHealth(close, true);
        if (!key.startsWith(LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX)) {
            close = tracker.onRemove(LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX + key);
            if (close != null) sendToHealth(close, true);
        }
        pendingUpdates.schedule();
    }

    private void syncDecisionSnapshotOnWorker() {
        syncDecisionSnapshotOnWorker(null);
    }

    private void syncDecisionSnapshotOnWorker(String requestToken) {
        if (!installed || !anyLiveFeatureEnabled()) return;
        Set<String> presentKeys = new HashSet<>();
        List<LiveWindowPayload> snapshot = new ArrayList<>();
        long nowElapsed = SystemClock.elapsedRealtime();
        boolean complete = false;
        try (Cursor c = app.getContentResolver().query(DECISION_SYSUI_URI, null, null, null, null)) {
            if (c == null) { retryIncompleteSnapshot(); return; }
            int idxServiceId = colIndex(c, "serviceId", "service_id");
            int idxInstanceId = colIndex(c, "serviceInstanceId", "service_instance_id");
            int idxHostPkg = colIndex(c, "hostPackage", "host_package");
            int idxDomain = colIndex(c, "domain");
            int idxSubDomain = colIndex(c, "subDomain", "sub_domain");
            int idxBizData = colIndex(c, "businessData", "business_data");
            int idxParam = colIndex(c, "param");
            int idxAvailable = colIndex(c, "available");

            if (idxServiceId < 0 || idxInstanceId < 0) { retryIncompleteSnapshot(); return; }
            int rows = 0;
            while (true) {
                if (!c.moveToNext()) { complete = true; break; }
                if (rows++ >= 24) break;
                if (idxAvailable >= 0 && c.getType(idxAvailable) == Cursor.FIELD_TYPE_INTEGER && c.getInt(idxAvailable) == 0) {
                    continue;
                }
                long serviceId = readLong(c, idxServiceId);
                String instanceId = readString(c, idxInstanceId);
                String hostPkg = readString(c, idxHostPkg);
                String domain = readString(c, idxDomain);
                String subDomain = readString(c, idxSubDomain);
                String bizData = readString(c, idxBizData);
                String param = readString(c, idxParam);

                PantanalFluidParser.Capture capture = PantanalFluidParser.captureDecisionRow(
                        serviceId, instanceId, hostPkg, domain, subDomain, bizData, param);
                if (capture.excluded()) {
                    closeCapturedKey(capture.stableKey());
                    continue;
                }
                LiveWindowPayload parsed = capture.payload();
                if (parsed == null) {
                    // An existing but temporarily unparseable row is not a confirmed removal.
                    presentKeys.add(capture.stableKey());
                    presentKeys.add(LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX + capture.stableKey());
                    continue;
                }
                if (!isPayloadEnabled(parsed)) continue;
                if (requestToken != null && parsed.isGameFlashback()) continue;
                presentKeys.add(parsed.stableKey());
                if (!parsed.isGameFlashback()) snapshot.add(parsed);
                LiveWindowPayload outbound = tracker.onUpsert(parsed, nowElapsed);
                if (outbound != null && requestToken == null) {
                    sendToHealth(outbound, false);
                }
            }
        } catch (Throwable err) {
            ProbeLog.failure("UMS_LIVE_FORWARD", err);
            retryIncompleteSnapshot();
            return;
        } finally {
            pendingUpdates.schedule();
            if (requestToken != null) {
                Set<String> retained = new HashSet<>(presentKeys);
                retained.removeIf(k -> !k.startsWith(DECISION_KEY_PREFIX));
                LiveRefreshWire.reply(app, requestToken, snapshot, retained,
                        complete && settings.isLiveWindowEnabled());
            }
        }

        if (!complete) retryIncompleteSnapshot();
        else synchronized (this) { incompleteSnapshotRetries = 0; }
        List<LiveWindowPayload> removed = tracker.reconcilePrefix(DECISION_KEY_PREFIX, presentKeys, complete);
        for (LiveWindowPayload close : removed) {
            sendToHealth(close, true);
        }
        List<LiveWindowPayload> removedGames = tracker.reconcilePrefix(GAME_DECISION_KEY_PREFIX, presentKeys,
                complete && requestToken == null);
        for (LiveWindowPayload close : removedGames) {
            sendToHealth(close, true);
        }
    }

    private void handlePushOnWorker(int cardType, String widgetCode, byte[] raw) {
        if (!installed || !anyLiveFeatureEnabled()) return;
        DecodedProto decoded = decodeUiBytes(raw);
        if (decoded == null || decoded.json == null || decoded.json.isEmpty()) return;

        String existingKey = cardType > 0 ? cardTypeToStableKey.get(cardType) : null;
        PantanalFluidParser.Capture capture = PantanalFluidParser.capturePushData(
                cardType, decoded.cardId, widgetCode, decoded.layoutName, decoded.cardName,
                decoded.json, "", existingKey);
        if (capture.excluded()) {
            closeCapturedKey(capture.stableKey());
            if (cardType > 0) cardTypeToStableKey.remove(cardType);
            return;
        }
        LiveWindowPayload parsed = capture.payload();
        if (!isPayloadEnabled(parsed)) return;
        if (cardType > 0) {
            cardTypeToStableKey.put(cardType, parsed.stableKey());
        }
        LiveWindowPayload outbound = tracker.onUpsert(parsed, SystemClock.elapsedRealtime());
        if (outbound != null) {
            sendToHealth(outbound, false);
        }
        pendingUpdates.schedule();
    }

    private void handleRemoveOnWorker(int cardType) {
        if (!installed) return;
        if (cardType > 0) {
            String key = cardTypeToStableKey.remove(cardType);
            if (key != null) {
                LiveWindowPayload close = tracker.onRemove(key);
                if (close != null) {
                    sendToHealth(close, true);
                }
            }
        }
        pendingUpdates.schedule();
        // Also reconcile decision rows quickly (captures milestone cards like pickup codes removed on tap).
        scheduleDecisionSync(DEBOUNCE_SYNC_MS);
    }

    private void sendToHealth(LiveWindowPayload payload, boolean removal) {
        try {
            LiveWindowWire.sendToHealth(app, payload);
            ProbeLog.info((removal ? "UMS_LIVE_REMOVE" : "UMS_LIVE_FORWARD")
                    + " source=UMS live_event=" + payload.eventType());
        } catch (RuntimeException err) {
            ProbeLog.failure("UMS_LIVE_FORWARD", err);
        }
    }

    private record DecodedProto(int cardId, String cardName, String layoutName, String json) {}

    private DecodedProto decodeUiBytes(byte[] raw) {
        DecodedProto res = tryDecodeProto(parseClientProto, raw);
        if (res != null) return res;
        res = tryDecodeProto(parseUiProto, raw);
        if (res != null) return res;
        String plain = decodeMaybeCompressed(raw);
        return plain != null && plain.trim().startsWith("{") ? new DecodedProto(-1, "", "", plain) : null;
    }

    private DecodedProto tryDecodeProto(Method parseMethod, byte[] raw) {
        if (parseMethod == null || raw == null || raw.length == 0) return null;
        try {
            Object proto = parseMethod.invoke(null, (Object) raw);
            if (proto == null) return null;
            int cardId = callInt(proto, "getCardId", -1);
            String name = callStr(proto, "getName");
            String layout = callStr(proto, "getLayoutName");
            String data = extractProtoData(proto);
            if (data == null || data.isEmpty()) data = extractProtoBytes(proto, "getValue");
            if (data == null || data.isEmpty()) return null;
            return new DecodedProto(cardId, name, layout, data);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractProtoData(Object proto) {
        try {
            Method m = proto.getClass().getMethod("getData");
            Object v = m.invoke(proto);
            if (v instanceof String s) return s;
            if (v != null) {
                byte[] bytes = (byte[]) v.getClass().getMethod("toByteArray").invoke(v);
                return decodeMaybeCompressed(bytes);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String extractProtoBytes(Object proto, String getter) {
        try {
            Method m = proto.getClass().getMethod(getter);
            Object v = m.invoke(proto);
            if (v == null) return null;
            byte[] bytes = (byte[]) v.getClass().getMethod("toByteArray").invoke(v);
            return decodeMaybeCompressed(bytes);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String decodeMaybeCompressed(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        try {
            if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B) {
                try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
                    return new String(readLimited(in, MAX_PROTO_BYTES), StandardCharsets.UTF_8);
                }
            }
            if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0x78) {
                try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(bytes))) {
                    return new String(readLimited(in, MAX_PROTO_BYTES), StandardCharsets.UTF_8);
                }
            }
        } catch (Throwable ignored) {}
        return new String(bytes, 0, Math.min(bytes.length, MAX_PROTO_BYTES), StandardCharsets.UTF_8);
    }

    private static byte[] readLimited(InputStream in, int maxBytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) > 0 && out.size() < maxBytes) {
            out.write(buf, 0, Math.min(n, maxBytes - out.size()));
        }
        return out.toByteArray();
    }

    private static int colIndex(Cursor c, String... names) {
        for (String name : names) {
            int idx = c.getColumnIndex(name);
            if (idx >= 0) return idx;
        }
        return -1;
    }

    private static long readLong(Cursor c, int idx) {
        if (idx < 0 || c.isNull(idx)) return -1L;
        if (c.getType(idx) == Cursor.FIELD_TYPE_INTEGER) return c.getLong(idx);
        if (c.getType(idx) == Cursor.FIELD_TYPE_STRING) {
            try { return Long.parseLong(c.getString(idx).trim()); }
            catch (NumberFormatException ignored) { return -1L; }
        }
        return -1L;
    }

    private static String readString(Cursor c, int idx) {
        if (idx < 0 || c.isNull(idx)) return "";
        int t = c.getType(idx);
        if (t == Cursor.FIELD_TYPE_STRING) return c.getString(idx);
        if (t == Cursor.FIELD_TYPE_INTEGER) return Long.toString(c.getLong(idx));
        return "";
    }

    private static String callStr(Object obj, String method) {
        try {
            Object v = obj.getClass().getMethod(method).invoke(obj);
            return v instanceof String s ? s : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int callInt(Object obj, String method, int fallback) {
        try {
            Object v = obj.getClass().getMethod(method).invoke(obj);
            return v instanceof Integer n ? n : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}

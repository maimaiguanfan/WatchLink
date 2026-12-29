package io.github.watchlink.xposed;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.RequiresApi;
import io.github.watchlink.BuildConfig;
import io.github.watchlink.alarm.probe.ProbeLog;
import io.github.watchlink.live.AndroidIconDownscaler;
import io.github.watchlink.live.CatalogSnapshot;
import io.github.watchlink.live.CatalogTransport;
import io.github.watchlink.live.LiveIconService;
import io.github.watchlink.live.LiveIconWire;
import io.github.watchlink.validation.DailyAlarmWire;
import io.github.watchlink.live.LiveGateKey;
import io.github.watchlink.live.LiveGatePolicy;
import io.github.watchlink.live.LiveWindowPayload;
import io.github.watchlink.live.SourceGate;
import io.github.watchlink.live.UmsSourceState;
import io.github.watchlink.live.LiveWindowTracker;
import io.github.watchlink.live.LiveWindowFlush;
import io.github.watchlink.live.LiveRefreshScheduler;
import io.github.watchlink.live.LiveSourceLedger;
import io.github.watchlink.live.LiveWindowWire;
import io.github.watchlink.live.LiveRefreshWire;
import io.github.watchlink.live.PantanalFluidParser;
import io.github.watchlink.live.UpkScanner;
import java.lang.reflect.Method;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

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
    private static final long DEBOUNCE_SYNC_MS = 280L;

    private final Context app;
    private final HostSettings settings;
    private final String[] sources;
    private final LiveWindowTracker tracker = new LiveWindowTracker();
    private final UmsSourceState sourcesState = new UmsSourceState();
    // new stableKey -> pre-learning key for the same card; closed once the new key is sent.
    private final java.util.Map<String, String> legacyAliases = new java.util.concurrent.ConcurrentHashMap<>();
    // Cards whose display package is generic (no learned ownership): gateKey -> title, for the UI list.
    private final java.util.LinkedHashMap<String, String> observedUnknown = new java.util.LinkedHashMap<>();
    private static final int MAX_OBSERVED_UNKNOWN = 24;
    // Check on capture or an explicit foreground request. No periodic wake-up for the catalog.
    private static final long CATALOG_SCAN_REQUEST_MIN_MS = 30_000L;
    private volatile long lastCatalogScanRequestAt = Long.MIN_VALUE / 2;
    private UpkScanner upkScanner;
    private final LiveIconService iconService = new LiveIconService();
    private final LiveIconService.Downscaler iconDownscaler = new AndroidIconDownscaler();
    // ZIP reads and image decoding must never queue ahead of time-sensitive pushes or refreshes.
    private final ThreadPoolExecutor catalogWorker = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), r -> {
                Thread t = new Thread(r, "WatchLink-ums-catalog");
                t.setDaemon(true);
                return t;
            }, new ThreadPoolExecutor.DiscardPolicy());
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
    private java.util.concurrent.ScheduledFuture<?> pushVisibilityCheck;
    private static final int MAX_SNAPSHOT_RETRIES = 3;
    private ContentObserver decisionObserver;
    private final LiveRefreshScheduler decisionSync = new LiveRefreshScheduler(worker,
            this::syncDecisionSnapshotOnWorker);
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
        LiveSourceLedger.install(new NoBackupLedgerBackend(app));
        LiveSourceLedger.setLearningEnabled(settings.isLiveWindowEnabled());
        installCatalogPipeline();
        UpkScanner.setProfileEnabled(settings.liveUpkProfileEnabled());
        settings.onUpkProfileEnabledChanged(enabled -> {
            UpkScanner.setProfileEnabled(Boolean.TRUE.equals(enabled));
            if (installed && settings.isLiveWindowEnabled()) scheduleDecisionSync(DEBOUNCE_SYNC_MS);
        });
        resolveProtoParsers(installer);

        ApkSymbolCache cache = new ApkSymbolCache(app, "ums");
        UmsSymbolResolver.Symbols symbols = UmsSymbolResolver.resolve(installer, cache, sources);
        String resolverSource = symbols != null && symbols.complete() ? symbols.source() : "DEGRADED";
        ProbeLog.info("UMS_SYMBOLS_RESOLVED source=UMS resolver=" + resolverSource);

        boolean strategyHooked = symbols != null && symbols.complete() && installStrategyHooks(installer, symbols);
        if (!strategyHooked && startup != null) { startup.close(); startup = null; }
        installPolicyUnobserveHook(installer);
        registerDecisionObserver();

        settings.onLiveSourceGateChanged(key -> worker.execute(() -> {
            if (installed && anyLiveFeatureEnabled()) scheduleDecisionSync(100L);
        }));
        settings.onLiveIconRequested(request -> catalogWorker.execute(() -> handleLiveIconRequestOnWorker(request)));
        settings.onCatalogRequested(token -> worker.execute(() -> {
            if (!installed || !DailyAlarmWire.isRun(token)) return;
            // This map belongs to the capture worker. Pass an immutable copy to the I/O worker.
            var observed = observedUnknown.entrySet().stream()
                    .map(item -> new CatalogSnapshot.Observed(item.getKey(), item.getValue())).toList();
            catalogWorker.execute(() -> replyCatalogOnWorker(token, observed));
        }));
        settings.onLiveWindowChanged(enabled -> {
            LiveSourceLedger.setLearningEnabled(Boolean.TRUE.equals(enabled));
            if (Boolean.TRUE.equals(enabled)) {
                scheduleDecisionSync(100L);
            } else {
                worker.execute(() -> {
                    tracker.closeSourceGroup(false);
                    sourcesState.clearGroup(false);
                    observedUnknown.clear();
                    legacyAliases.clear();
                });
            }
        });
        settings.onGameFlashbackChanged(enabled -> {
            if (Boolean.TRUE.equals(enabled)) {
                scheduleDecisionSync(100L);
            } else {
                worker.execute(() -> {
                    tracker.closeGameFlashback();
                    sourcesState.clearGroup(true);
                });
            }
        });

        installed = true;
        refreshEndpoint = new LiveRefreshEndpoint(app, worker, this::syncDecisionSnapshotOnWorker);
        LiveRefreshWire.ready(app);
        if (startup != null) {
            startup.captureWhen(this::anyLiveFeatureEnabled);
            startup.attach((key, event) -> worker.execute(() -> {
                if (event == null || !io.github.watchlink.validation.PhoneRingWire.fresh(event.at(), event.elapsed(),
                        System.currentTimeMillis(), SystemClock.elapsedRealtime())) return;
                if (event.args().length == 2)
                    handleRemoveOnWorker((Integer) event.args()[0], (String) event.args()[1]);
                else handlePushOnWorker((Integer) event.args()[0], (String) event.args()[1], (byte[]) event.args()[2]);
            }));
        }
        ProbeLog.info("UMS_LIVE_READY source=UMS resolver=" + (strategyHooked ? resolverSource : "DEGRADED"));
        if (anyLiveFeatureEnabled()) {
            scheduleDecisionSync(1_000L);
        }
        requestCatalogScan();
    }

    private boolean anyLiveFeatureEnabled() {
        return settings.isLiveWindowEnabled() || settings.isGameFlashbackEnabled();
    }

    /** Recheck on the worker after startup or a settings reset, even without a per-key callback. */
    private boolean prepareCaptureOnWorker() {
        if (!installed) return false;
        boolean live = settings.isLiveWindowEnabled();
        LiveSourceLedger.setLearningEnabled(live);
        return live || settings.isGameFlashbackEnabled();
    }

    private boolean isPayloadEnabled(LiveWindowPayload payload) {
        if (payload == null) return false;
        return payload.isGameFlashback() ? settings.isGameFlashbackEnabled() : settings.isLiveWindowEnabled();
    }

    void close() {
        installed = false;
        if (refreshEndpoint != null) { refreshEndpoint.close(); refreshEndpoint = null; }
        settings.onLiveWindowChanged(null);
        settings.onLiveSourceGateChanged(null);
        settings.onLiveIconRequested(null);
        settings.onCatalogRequested(null);
        settings.onGameFlashbackChanged(null);
        decisionSync.close();
        if (decisionObserver != null) {
            try { app.getContentResolver().unregisterContentObserver(decisionObserver); }
            catch (RuntimeException ignored) {}
            decisionObserver = null;
        }
        if (startup != null) { startup.close(); startup = null; }
        pendingUpdates.close();
        catalogWorker.shutdownNow();
        tracker.closeAll();
        sourcesState.clear();
        legacyAliases.clear();
        observedUnknown.clear();
        settings.onUpkProfileEnabledChanged(null);
        UpkScanner.setProfileEnabled(true);
        LiveSourceLedger.shutdown();
        UpkScanner.clearPublished();
        worker.shutdownNow();
    }

    private void installCatalogPipeline() {
        try {
            SharedPreferences scanState = app.getSharedPreferences(
                    BuildConfig.APPLICATION_ID + ".upk_scan_v1", Context.MODE_PRIVATE);
            UpkScanner.StateStore state = new UpkScanner.StateStore() {
                @Override public String fingerprint() {
                    return scanState.getString("fingerprint", "");
                }

                @Override public long scannedAt() {
                    return scanState.getLong("scanned_at", 0L);
                }

                @Override public void save(String fingerprint, long at) {
                    scanState.edit().putString("fingerprint", fingerprint).putLong("scanned_at", at).apply();
                }
            };
            upkScanner = new UpkScanner(UpkScanner.storeDir(app.getFilesDir()), state,
                    System::currentTimeMillis, UpkScanner.RESCAN_INTERVAL_MS);
        } catch (RuntimeException err) {
            upkScanner = null;
            ProbeLog.failure("UMS_CATALOG_INIT", err);
        }
    }

    /** Builds the in-process field profiles. Only the foreground UI may request a snapshot. */
    private void runCatalogScanOnWorker() {
        if (!installed || upkScanner == null) return;
        lastCatalogScanRequestAt = SystemClock.elapsedRealtime();
        try {
            UpkScanner.Catalog catalog = upkScanner.scanIfNeeded();
            if (catalog == null) {
                ProbeLog.info("UMS_UPK_SCAN result=EMPTY_or_throttled");
            } else {
                ProbeLog.info("UMS_UPK_SCAN cards=" + catalog.cards().size()
                        + " profiles=" + catalog.profiles().size());
                // The first decision read can finish before the profiles become available.
                if (installed && settings.isLiveWindowEnabled() && UpkScanner.profileEnabled())
                    scheduleDecisionSync(DEBOUNCE_SYNC_MS);
            }
        } catch (RuntimeException err) {
            ProbeLog.failure("UMS_UPK_SCAN", err);
        }
    }

    /** Card activity asks for an early fingerprint check (throttled so polling stays cheap). */
    private void requestCatalogScan() {
        if (!installed || upkScanner == null || !settings.isLiveWindowEnabled()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastCatalogScanRequestAt < CATALOG_SCAN_REQUEST_MIN_MS) return;
        lastCatalogScanRequestAt = now;
        catalogWorker.execute(() -> {
            if (installed && settings.isLiveWindowEnabled()) runCatalogScanOnWorker();
        });
    }

    private void replyCatalogOnWorker(String token, java.util.List<CatalogSnapshot.Observed> observed) {
        if (!installed || !DailyAlarmWire.isRun(token)) return;
        try {
            if (SystemClock.elapsedRealtime() - lastCatalogScanRequestAt >= CATALOG_SCAN_REQUEST_MIN_MS) {
                runCatalogScanOnWorker();
            }
            if (!installed) return;
            // An unreadable UPK store must not hide learned or unrecognised sources.
            var cards = UpkScanner.current().cards();
            String json = CatalogSnapshot.encode(cards, LiveSourceLedger.snapshot(), observed);
            if (!installed) return;
            CatalogTransport.reply(app, token, json);
            ProbeLog.info("UMS_CATALOG_PUBLISH result=SENT mode=BROADCAST len=" + json.length()
                    + " cards=" + cards.size());
        } catch (RuntimeException err) {
            ProbeLog.failure("UMS_CATALOG_PUBLISH", err);
        }
    }

    /** Answers one UI icon request: reads the scanned package's official icon and replies on the worker. */
    private void handleLiveIconRequestOnWorker(String request) {
        if (!installed) return;
        // An unaddressable frame cannot be replied to: writing an empty-req error would only
        // risk overwriting the response of a valid in-flight request in the shared pref.
        if (LiveIconWire.decodeRequest(request) == null) {
            ProbeLog.info("UMS_ICON_REQUEST_INVALID");
            return;
        }
        String response;
        try {
            response = iconService.handle(request, UpkScanner.current(),
                    UpkScanner.storeDir(app.getFilesDir()), iconDownscaler);
        } catch (RuntimeException err) {
            ProbeLog.failure("UMS_ICON_REQUEST", err);
            return;
        }
        if (!installed || response == null) return;
        try {
            CatalogTransport.replyIcon(app, response);
            ProbeLog.info("UMS_ICON_RESPONSE_SENT mode=BROADCAST len=" + response.length());
        } catch (RuntimeException err) {
            ProbeLog.failure("UMS_ICON_RESPONSE", err);
        }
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
                if (cardIdObj == null || !(rawArg instanceof byte[] bytes) || bytes.length == 0 || bytes.length > UmsPushDecoder.MAX_BYTES) {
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
                String widget = cardIdObj == null ? "" : callStr(cardIdObj, "getWidgetCode");
                worker.execute(() -> handleRemoveOnWorker(cardType, widget));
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
                decisionSync.request(delayMs);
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
        observedUnknown.remove(LiveGateKey.STABLE_KEY_PREFIX + key);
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
        if (!prepareCaptureOnWorker()) return;
        io.github.watchlink.live.UmsDecisionScan collector = new io.github.watchlink.live.UmsDecisionScan(this::isPayloadEnabled,
                key -> tracker.isActive(key) || sourcesState.known(key));
        long now = SystemClock.elapsedRealtime();
        boolean complete = false;
        try (Cursor c = app.getContentResolver().query(DECISION_SYSUI_URI, null, null, null, null)) {
            if (c != null) {
                int service = colIndex(c, "serviceId", "service_id");
                int instance = colIndex(c, "serviceInstanceId", "service_instance_id");
                int host = colIndex(c, "hostPackage", "host_package");
                int domain = colIndex(c, "domain"), subDomain = colIndex(c, "subDomain", "sub_domain");
                int business = colIndex(c, "businessData", "business_data"), param = colIndex(c, "param");
                int available = colIndex(c, "available");
                if (service >= 0 && instance >= 0) {
                    complete = true;
                    // Scan the entire cursor. Historical/unrelated rows consume no card capacity.
                    while (c.moveToNext()) {
                        if (readLong(c, available) == 0) {
                            collector.inactive(readLong(c, service), readString(c, instance));
                            continue;
                        }
                        PantanalFluidParser.Capture capture = PantanalFluidParser.captureDecisionRow(
                                readLong(c, service), readString(c, instance), readString(c, host),
                                readString(c, domain), readString(c, subDomain), readString(c, business), readString(c, param));
                        if (capture.payload() != null) capture = new PantanalFluidParser.Capture(capture.stableKey(),
                                capture.payload().withObservation(now), capture.excluded(), capture.legacyStableKey());
                        rememberLegacyAlias(capture);
                        collector.accept(capture);
                    }
                }
            }
        } catch (RuntimeException err) {
            complete = false;
            ProbeLog.failure("UMS_LIVE_FORWARD", err);
        }
        UmsSourceState.Snapshot captured = collector.finish(complete);
        UmsSourceState.Snapshot scan = sourcesState.scan(captured.payloads(), captured.retained(),
                collector.withdrawn(), captured.complete(), now);
        if (!scan.complete()) retryIncompleteSnapshot();
        else synchronized (this) { incompleteSnapshotRetries = 0; }
        if (requestToken != null) {
            // A read is not an acknowledgement: do not mutate the live sender's tracker or flush.
            if (!settings.isLiveWindowEnabled()) return;
            var reply = LiveGatePolicy.forRefresh(scan, settings::liveSourceGate);
            if (!scan.complete() || !scan.payloads().isEmpty()) {
                long deliveries = scan.payloads().stream().filter(io.github.watchlink.live.LiveDeliverySources::eligible).count();
                ProbeLog.info("UMS_LIVE_SNAPSHOT source=UMS complete=" + scan.complete()
                        + " count=" + scan.payloads().size() + " delivery_count=" + deliveries
                        + " allowed_count=" + reply.payloads().size());
            }
            LiveRefreshWire.reply(app, requestToken, reply.payloads(), reply.retained(), reply.complete());
            return;
        }
        for (LiveWindowPayload p : scan.payloads()) {
            if (!isPayloadEnabled(p)) continue;
            trackAndSend(p, now);
        }
        // Add the decision alias before retiring its push so Health keeps the same order open.
        for (String key : sourcesState.takeRetired()) closeCapturedKey(key);
        for (LiveWindowPayload close : tracker.reconcilePrefix(DECISION_KEY_PREFIX, scan.retained(), scan.complete()))
            sendToHealth(close, true);
        for (LiveWindowPayload close : tracker.reconcilePrefix(LiveWindowPayload.GAME_FLASHBACK_KEY_PREFIX + DECISION_KEY_PREFIX,
                scan.retained(), scan.complete())) sendToHealth(close, true);
        // Disabled unknown sources are displayed in the picker without taking tracker slots.
        // A complete snapshot or explicit removal still retires their in-memory labels.
        if (scan.complete()) observedUnknown.keySet().removeIf(key ->
                !scan.retained().contains(key.substring(LiveGateKey.STABLE_KEY_PREFIX.length())));
        long expiryDelay = sourcesState.nextOrderExpiryDelay(SystemClock.elapsedRealtime());
        if (expiryDelay >= 0) scheduleDecisionSync(expiryDelay, false);
        if (tracker.takeRefreshWhenAvailable()) scheduleDecisionSync(DEBOUNCE_SYNC_MS, false);
        pendingUpdates.schedule();
        requestCatalogScan();
    }

    private void handlePushOnWorker(int cardType, String widgetCode, byte[] raw) {
        if (!prepareCaptureOnWorker()) return;
        // A push invalidates the decision even when this UI template cannot be decoded or classified.
        scheduleDecisionSync(DEBOUNCE_SYNC_MS);
        UmsPushDecoder.Data decoded = UmsPushDecoder.decode(raw, parseClientProto, parseUiProto);
        if (decoded == null) {
            if (settings.isLiveWindowEnabled()) ProbeLog.info("UMS_LIVE_SKIPPED source=UMS reason=DECODE_FAILED");
            return;
        }

        PantanalFluidParser.Capture capture = PantanalFluidParser.capturePushData(
                cardType, decoded.cardId(), widgetCode, decoded.layoutName(), decoded.cardName(),
                decoded.json(), "", "");
        rememberLegacyAlias(capture);
        if (capture.excluded()) {
            closeCapturedKey(capture.stableKey());
            for (String key : sourcesState.remove(new UmsSourceState.Selector(cardType, widgetCode),
                    capture.stableKey(), SystemClock.elapsedRealtime())) closeCapturedKey(key);
            return;
        }
        LiveWindowPayload parsed = capture.payload();
        if (!isPayloadEnabled(parsed)) return;
        parsed = parsed.withObservation(SystemClock.elapsedRealtime());
        var bound = sourcesState.push(new UmsSourceState.Selector(cardType, widgetCode), parsed, SystemClock.elapsedRealtime());
        if (bound == null) {
            ProbeLog.info("UMS_LIVE_SKIPPED source=UMS live_event=" + parsed.eventType() + " reason=WAITING_DECISION");
            return;
        }
        parsed = bound;
        trackAndSend(parsed, SystemClock.elapsedRealtime());
        for (String key : sourcesState.takeRetired()) closeCapturedKey(key);
        pendingUpdates.schedule();
        requestCatalogScan();
        if (pushVisibilityCheck != null) pushVisibilityCheck.cancel(false);
        pushVisibilityCheck = worker.schedule(() -> {
            pushVisibilityCheck = null;
            if (installed && anyLiveFeatureEnabled()) syncDecisionSnapshotOnWorker();
        }, 5_000L, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private void handleRemoveOnWorker(int cardType, String widget) {
        if (!installed) return;
        for (String key : sourcesState.remove(new UmsSourceState.Selector(cardType, widget), SystemClock.elapsedRealtime())) closeCapturedKey(key);
        scheduleDecisionSync(DEBOUNCE_SYNC_MS);
    }

    private void trackAndSend(LiveWindowPayload payload, long now) {
        // Block before allocating one of the eight tracker slots. A source may have just
        // changed from a generic placeholder to an app the user previously turned off.
        boolean allowed = LiveGatePolicy.shouldSend(payload, false, settings.liveSourceGate(LiveGateKey.prefKeyOf(payload)));
        if (!allowed) {
            ProbeLog.info("UMS_LIVE_SKIPPED source=UMS live_event=" + payload.eventType() + " reason=SOURCE_DISABLED");
            LiveWindowPayload previous = tracker.onRemove(payload.stableKey());
            if (previous != null) sendToHealth(previous, true);
        }
        rememberObserved(payload);
        closeLegacyAlias(payload);
        if (!allowed) return;
        LiveWindowPayload outbound = tracker.onUpsert(payload, now);
        if (outbound != null) sendToHealth(outbound, false);
        else if (!tracker.isActive(payload.stableKey()) && tracker.activeCount() >= LiveWindowTracker.MAX_ACTIVE)
            ProbeLog.info("UMS_LIVE_SKIPPED source=UMS live_event=" + payload.eventType() + " result=CAPACITY");
    }

    private void sendToHealth(LiveWindowPayload payload, boolean removal) {
        if (payload == null) return;
        if (removal) clearObserved(payload);
        SourceGate gate = settings.liveSourceGate(LiveGateKey.prefKeyOf(payload));
        // Policy bypasses removal/OP_CLOSE/game-flashback: a disabled source must still be able
        // to retire what the watch is already showing.
        if (!LiveGatePolicy.shouldSend(payload, removal, gate)) {
            ProbeLog.info("UMS_LIVE_SKIPPED source=UMS live_event=" + payload.eventType() + " reason=SOURCE_DISABLED");
            return;
        }
        try {
            LiveWindowWire.sendToHealth(app, removal ? payload.withObservation(SystemClock.elapsedRealtime()) : payload);
            ProbeLog.info((removal ? "UMS_LIVE_REMOVE" : "UMS_LIVE_FORWARD")
                    + " source=UMS live_event=" + payload.eventType());
        } catch (RuntimeException err) {
            ProbeLog.failure("UMS_LIVE_FORWARD", err);
        }
    }

    /** Records cards lacking a concrete source package so the UI can list them as unknown-ownership entries. */
    private void rememberObserved(LiveWindowPayload payload) {
        if (payload.isGameFlashback()) return;
        if (payload.operation() == LiveWindowPayload.OP_CLOSE
                || PantanalFluidParser.isConcretePackage(payload.packageName())) {
            clearObserved(payload);
            return;
        }
        String gateKey = LiveGateKey.of(payload);
        if (gateKey == null || payload.title().isEmpty()) return;
        observedUnknown.remove(gateKey);
        observedUnknown.put(gateKey, payload.title());
        while (observedUnknown.size() > MAX_OBSERVED_UNKNOWN) {
            java.util.Iterator<String> it = observedUnknown.keySet().iterator();
            if (!it.hasNext()) break;
            it.next();
            it.remove();
        }
    }

    /**
     * Once a card's source package is learned (or the card closes), drop any unknown-ownership
     * entry left over from its pre-learning key so the same card does not appear in both lists.
     */
    private void clearObserved(LiveWindowPayload payload) {
        String stableKey = payload.stableKey();
        observedUnknown.remove(LiveGateKey.STABLE_KEY_PREFIX + stableKey);
        String legacyKey = legacyAliases.get(stableKey);
        if (legacyKey != null && !legacyKey.equals(stableKey)) {
            observedUnknown.remove(LiveGateKey.STABLE_KEY_PREFIX + legacyKey);
        }
    }

    private void rememberLegacyAlias(PantanalFluidParser.Capture capture) {
        if (capture == null || capture.legacyStableKey() == null || capture.payload() == null
                || capture.payload().isGameFlashback() || !settings.isLiveWindowEnabled()) return;
        if (!capture.legacyStableKey().equals(capture.stableKey())
                && (tracker.isActive(capture.legacyStableKey())
                || observedUnknown.containsKey(LiveGateKey.STABLE_KEY_PREFIX + capture.legacyStableKey()))) {
            // A snapshot-only alias might never be sent. Keep at most a full scan's worth.
            if (legacyAliases.size() >= 128) {
                var keys = legacyAliases.keySet().iterator();
                if (keys.hasNext()) legacyAliases.remove(keys.next());
            }
            legacyAliases.put(capture.stableKey(), capture.legacyStableKey());
        }
    }

    /**
     * After the runtime ledger learns a source's real package, that card's stable key can change.
     * Close the pre-learning key once so the watch does not keep a stale duplicate card.
     */
    private void closeLegacyAlias(LiveWindowPayload payload) {
        if (payload.isGameFlashback()) return;
        String legacyKey = legacyAliases.remove(payload.stableKey());
        if (legacyKey == null || legacyKey.equals(payload.stableKey())) return;
        LiveWindowPayload legacy = tracker.onRemove(legacyKey);
        if (legacy == null) return;
        try {
            LiveWindowWire.sendToHealth(app, legacy.withObservation(SystemClock.elapsedRealtime()));
            ProbeLog.info("UMS_LIVE_MIGRATE source=UMS live_event=" + payload.eventType());
        } catch (RuntimeException err) {
            ProbeLog.failure("UMS_LIVE_MIGRATE", err);
        }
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

    /** Ledger storage in the UMS process's own no-backup dir; never needs root or another app's files. */
    private static final class NoBackupLedgerBackend implements LiveSourceLedger.Backend {
        private static final String FILE_NAME = "live_sources_v1.txt";
        private final Context app;
        private final Object io = new Object();

        NoBackupLedgerBackend(Context app) {
            this.app = app;
        }

        private java.io.File file() {
            return new java.io.File(app.getNoBackupFilesDir(), FILE_NAME);
        }

        @Override public String read() {
            synchronized (io) {
                try {
                    java.io.File f = file();
                    if (!f.isFile() || f.length() <= 0 || f.length() > LiveSourceLedger.MAX_BLOB_BYTES) return "";
                    byte[] buf = new byte[(int) f.length()];
                    int off = 0;
                    try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                        while (off < buf.length) {
                            int n = in.read(buf, off, buf.length - off);
                            if (n < 0) break;
                            off += n;
                        }
                    }
                    return new String(buf, 0, off, java.nio.charset.StandardCharsets.UTF_8);
                } catch (java.io.IOException | RuntimeException ignored) {
                    return "";
                }
            }
        }

        @Override public void write(String blob) {
            synchronized (io) {
                java.io.File target = file();
                java.io.File parent = target.getParentFile();
                java.io.File temp = new java.io.File(parent, FILE_NAME + ".tmp");
                try {
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(temp, false)) {
                        out.write((blob == null ? "" : blob)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        out.getFD().sync();
                    }
                    if (!temp.renameTo(target)) throw new java.io.IOException("rename failed");
                } catch (java.io.IOException | RuntimeException err) {
                    //noinspection ResultOfMethodCallIgnored
                    temp.delete();
                    throw new IllegalStateException("LIVE_LEDGER_WRITE", err);
                }
            }
        }
    }
}

package io.github.watchlink.xposed;

import io.github.watchlink.setup.HealthPurificationConfig;
import java.util.Map;
import java.util.Set;

/** Pure, exact-match policy. Never matches arbitrary services, packages or WorkManager workers. */
final class HealthPurificationPolicy {
    static final String PACKAGE = "com.huawei.health";
    static final String REMOTE_SERVICE = "androidx.work.multiprocess.RemoteWorkManagerService";
    static final String REMOTE_SESSION = "androidx.work.multiprocess.RemoteWorkManagerClient$Session";
    static final String CLOUD_MANAGER = "com.huawei.hihealthservice.manager.SyncCloudInitWorkManager";
    static final String CLOUD_WORKER = CLOUD_MANAGER + "$OneHourSyncWorker";
    static final String STEP_MANAGER = "com.huawei.health.manager.backwork.StepInitWorkManager";
    static final String STEP_WORKER = STEP_MANAGER + "$StepInitChargeWorker";
    static final String LOG_WORKER = "com.huawei.hwdevice.phoneprocess.util.LogUploadWorker";
    static final String TOKEN_MANAGER = "com.huawei.login.huaweilogin.ThirdPartyLoginManager";
    static final String TRACK_ACTIVITY = "com.huawei.healthcloud.plugintrack.ui.activity.TrackMainMapActivity";
    static final long IDLE_MILLIS = 120_000L;
    static final String XIAOMI_WIDGET = "com.huawei.health.ui.widget.XiaomiWidgetProvider";
    static final String WIDGET_PROCESS = PACKAGE + ":widgetProvider";
    static final Map<String, String> WIDGETS = Map.of(
            "com.huawei.health.ui.notification.utils.XiaomiWidgetWorkManager$XiaomiWidgetRefreshWorker", "com.huawei.health.ui.widget.XiaomiWidgetProvider",
            "com.huawei.health.ui.notification.utils.MenstrualWidgetWorkManager$MenstrualWidgetRefreshWorker", "com.huawei.health.ui.widget.MenstrualCycleWidgetProvider",
            "com.huawei.health.ui.notification.utils.DietRecordWidgetWorkManager$DietRecordWidgetRefreshWorker", "com.huawei.health.ui.widget.DietRecordWidgetProvider",
            "com.huawei.health.util.DrinkWaterWidgetWorkManager$DrinkWaterWidgetRefreshWorker", "com.huawei.health.ui.widget.DrinkWaterWidgetProvider");

    static boolean waiveBinding(String pkg, String service, String connectionClass, boolean definingLoaderMatches) {
        return PACKAGE.equals(pkg) && REMOTE_SERVICE.equals(service) && REMOTE_SESSION.equals(connectionClass)
                && definingLoaderMatches;
    }

    static boolean skipWorker(String worker, HealthPurificationConfig config, Set<String> unusedWidgets) {
        if (LOG_WORKER.equals(worker)) return config.disableTelemetry();
        if (!config.throttlePeriodic()) return false;
        if (STEP_WORKER.equals(worker)) return true;
        // An unknown widget state must allow work, including while the initial query is pending.
        return worker != null && WIDGETS.containsKey(worker) && unusedWidgets.contains(WIDGETS.get(worker));
    }

    static boolean needsWidgetSnapshot(HealthPurificationConfig config, boolean restoringSchedule) {
        // The daemon still needs the list when undoing previously owned widget schedules.
        return config.throttlePeriodic() || restoringSchedule;
    }

    static long tokenDeadline(long nativeDeadline, long now, HealthPurificationConfig config) {
        // Preserve an explicitly immediate refresh. No throttling of refresh-on-expiry or login calls.
        if (!config.throttlePeriodic() || nativeDeadline <= now) return nativeDeadline;
        return saturatedAdd(now, config.tokenIntervalMillis());
    }

    static long saturatedAdd(long now, long delta) {
        return delta > 0 && now > Long.MAX_VALUE - delta ? Long.MAX_VALUE : now + delta;
    }

    static boolean mayTrim(boolean enabled, boolean main, boolean foreground, boolean recording,
                           boolean servicesBusy, long idleMillis) {
        return enabled && main && !foreground && !recording && !servicesBusy && idleMillis >= IDLE_MILLIS;
    }

    static boolean mayReleaseWidget(boolean enabled, String process, int activeReceivers,
                                    boolean unchanged, int activities,
                                    boolean cached, boolean servicesBusy) {
        return enabled && WIDGET_PROCESS.equals(process) && activeReceivers == 0 && unchanged
                && activities == 0 && cached && !servicesBusy;
    }

    private HealthPurificationPolicy() {}
}

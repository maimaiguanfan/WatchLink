package io.github.watchlink.xposed;

import io.github.watchlink.setup.HealthPurificationConfig;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class HealthPurificationPolicyTest {
    @Test public void widgetExitHasNoTimeGateButRequiresExactEmptyCachedProcess() {
        String widget = HealthPurificationPolicy.WIDGET_PROCESS;
        assertTrue(HealthPurificationPolicy.mayReleaseWidget(true, widget, 0, true, 0, true, false));
        for (String process : new String[]{null, HealthPurificationPolicy.PACKAGE,
                HealthPurificationPolicy.PACKAGE + ":PhoneService", HealthPurificationPolicy.PACKAGE + ":DaemonService"})
            assertFalse(HealthPurificationPolicy.mayReleaseWidget(true, process, 0, true, 0, true, false));
        assertFalse(HealthPurificationPolicy.mayReleaseWidget(false, widget, 0, true, 0, true, false));
        assertFalse(HealthPurificationPolicy.mayReleaseWidget(true, widget, 1, true, 0, true, false));
        assertFalse(HealthPurificationPolicy.mayReleaseWidget(true, widget, 0, false, 0, true, false));
        assertFalse(HealthPurificationPolicy.mayReleaseWidget(true, widget, 0, true, 1, true, false));
        assertFalse(HealthPurificationPolicy.mayReleaseWidget(true, widget, 0, true, 0, false, false));
        assertFalse(HealthPurificationPolicy.mayReleaseWidget(true, widget, 0, true, 0, true, true));
    }
    private static HealthPurificationConfig all() {
        return new HealthPurificationConfig(true, true, true, true, true, false, 6, 3);
    }

    @Test public void unknownHostVersionsFailClosed() {
        assertTrue(HealthPurificationPolicy.supported("17.0.10.330", 1700010330));
        assertFalse(HealthPurificationPolicy.supported("17.0.10.331", 1700010330));
        assertFalse(HealthPurificationPolicy.supported("17.0.10.330", 1700010331));
        assertFalse(HealthPurificationPolicy.supported(null, 1700010330));
    }

    @Test public void bindingChangesRequireExactComponentSessionAndDefiningLoader() {
        String pkg = HealthPurificationPolicy.PACKAGE;
        String svc = HealthPurificationPolicy.REMOTE_SERVICE;
        String conn = HealthPurificationPolicy.REMOTE_SESSION;
        assertTrue(HealthPurificationPolicy.waiveBinding(pkg, svc, conn, true));
        assertFalse(HealthPurificationPolicy.waiveBinding("other.package", svc, conn, true));
        assertFalse(HealthPurificationPolicy.waiveBinding(pkg, "com.huawei.hwservicesmgr.PhoneService", conn, true));
        assertFalse(HealthPurificationPolicy.waiveBinding(pkg, svc, "other.Connection", true));
        assertFalse(HealthPurificationPolicy.waiveBinding(pkg, svc, conn, false));
        assertFalse(HealthPurificationPolicy.waiveBinding(null, null, null, true));
    }

    @Test public void coreWatchJobsAndCloudSyncAreNeverDiscarded() {
        for (String worker : new String[]{HealthPurificationPolicy.CLOUD_WORKER,
                "com.huawei.hwdevice.phoneprocess.mgr.notification.PushListenerWatchdogWorker",
                "com.huawei.health.NewUnknownWorker", "LogUploadWorker", null})
            assertFalse(String.valueOf(worker), HealthPurificationPolicy.skipWorker(worker, all(), Set.of()));
    }

    @Test public void telemetryDoesNotTurnOffPhoneStepsOrConversely() {
        var telemetry = new HealthPurificationConfig(false, false, true, false, false, false, 6, 1);
        var periodic = new HealthPurificationConfig(false, false, false, true, false, false, 6, 1);
        assertTrue(HealthPurificationPolicy.skipWorker(HealthPurificationPolicy.LOG_WORKER, telemetry, Set.of()));
        assertFalse(HealthPurificationPolicy.skipWorker(HealthPurificationPolicy.STEP_WORKER, telemetry, Set.of()));
        assertFalse(HealthPurificationPolicy.skipWorker(HealthPurificationPolicy.LOG_WORKER, periodic, Set.of()));
        assertTrue(HealthPurificationPolicy.skipWorker(HealthPurificationPolicy.STEP_WORKER, periodic, Set.of()));
    }

    @Test public void widgetsArePreservedUnlessConfirmedUnused() {
        for (var e : HealthPurificationPolicy.WIDGETS.entrySet()) {
            assertFalse(HealthPurificationPolicy.skipWorker(e.getKey(), all(), Set.of()));
            assertTrue(HealthPurificationPolicy.skipWorker(e.getKey(), all(), Set.of(e.getValue())));
            assertFalse(HealthPurificationPolicy.skipWorker(e.getKey(), HealthPurificationConfig.DEFAULT, Set.of(e.getValue())));
        }
    }

    @Test public void tokenSchedulingPreservesImmediateCallsAndDisabledBehavior() {
        long now = 1_000_000_000L;
        assertEquals(now - 1, HealthPurificationPolicy.tokenDeadline(now - 1, now, all()));
        assertEquals(now, HealthPurificationPolicy.tokenDeadline(now, now, all()));
        assertEquals(now + 10_800_000L, HealthPurificationPolicy.tokenDeadline(now + 2_000, now, all()));
        assertEquals(now + 2_000, HealthPurificationPolicy.tokenDeadline(now + 2_000, now, HealthPurificationConfig.DEFAULT));
        assertEquals(Long.MAX_VALUE, HealthPurificationPolicy.tokenDeadline(Long.MAX_VALUE, Long.MAX_VALUE - 1, all()));
    }

    @Test public void releaseDefersForAnyForegroundRecordingServiceOrInsufficientIdleTime() {
        assertTrue(HealthPurificationPolicy.mayTrim(true, true, false, false, false, 120_000));
        assertFalse(HealthPurificationPolicy.mayTrim(false, true, false, false, false, 120_000));
        assertFalse(HealthPurificationPolicy.mayTrim(true, false, false, false, false, 120_000));
        assertFalse(HealthPurificationPolicy.mayTrim(true, true, true, false, false, 120_000));
        assertFalse(HealthPurificationPolicy.mayTrim(true, true, false, true, false, 120_000));
        assertFalse(HealthPurificationPolicy.mayTrim(true, true, false, false, true, 120_000));
        assertFalse(HealthPurificationPolicy.mayTrim(true, true, false, false, false, 119_999));
    }
}

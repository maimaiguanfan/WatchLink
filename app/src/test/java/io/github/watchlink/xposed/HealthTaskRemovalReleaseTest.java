package io.github.watchlink.xposed;

import org.junit.Test;
import static org.junit.Assert.*;

public class HealthTaskRemovalReleaseTest {
    private static boolean target(String name, int uid, int pid) {
        return HealthTaskRemovalRelease.isTarget(name, uid, pid, 10453, 100);
    }

    @Test public void mainAndEveryAuxiliarySuffixAreTargetsWithoutTaskStateConditions() {
        assertTrue(target("com.huawei.health", 10453, 200));
        assertTrue(target("com.huawei.health:widgetProvider", 10453, 201));
        assertTrue(target("com.huawei.health:pushservice", 10453, 202));
        assertTrue(target("com.huawei.health:futureAuxiliary", 10453, 203));
    }

    @Test public void bothCoreProcessesAndCoordinatorAreAlwaysExcluded() {
        assertFalse(target("com.huawei.health:PhoneService", 10453, 200));
        assertFalse(target("com.huawei.health:DaemonService", 10453, 201));
        assertFalse(target("com.huawei.health", 10453, 100));
    }

    @Test public void otherAppsUsersIsolatedUidsAndInvalidIdentitiesAreNeverTargets() {
        assertFalse(target("com.huawei.health.other", 10453, 200));
        assertFalse(target("com.huawei.health", 110453, 200));
        assertFalse(target("com.huawei.health:widgetProvider", 99001, 200));
        assertFalse(target("com.google.android.webview:sandboxed_process0", 99001, 201));
        assertFalse(target("com.other.app", 10453, 200));
        assertFalse(target(null, 10453, 200));
        assertFalse(target("com.huawei.health", 10453, 0));
        assertFalse(target("com.huawei.health", 10453, -1));
        assertFalse(HealthTaskRemovalRelease.isTarget("com.huawei.health", 0, 200, 0, 100));
    }
}

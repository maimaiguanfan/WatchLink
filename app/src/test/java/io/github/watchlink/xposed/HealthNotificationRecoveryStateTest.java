package io.github.watchlink.xposed;

import org.junit.Test;
import static org.junit.Assert.*;

public class HealthNotificationRecoveryStateTest {
    @Test public void disableInvalidatesRetryAndReenablePreservesALiveConnection() {
        var state = new HealthNotificationRecoveryState();
        var listener = new Object();
        state.created(listener);
        long retry = state.begin(1);
        assertTrue(state.claim(retry));
        state.stop();
        assertFalse(state.claim(retry));
        assertTrue(state.begin(2) > retry);
        assertTrue(state.connected(listener));
        state.stop();
        assertEquals(-1L, state.begin(3));
    }

    @Test public void requestsAreBoundedAndRepeatedSignalsDoNotRestartBudget() {
        var s = new HealthNotificationRecoveryState();
        long token = s.begin(0);
        assertTrue(token >= 0);
        for (int i = 0; i < 4; i++) {
            assertTrue(s.claim(token));
            assertEquals(-1, s.begin(i * 10_000));
        }
        assertFalse(s.claim(token));
        assertTrue(s.exhausted(token, 40_000));
        assertEquals(-1, s.begin(99_999));
        assertTrue(s.begin(100_000) >= 0);
    }
    @Test public void connectionConfirmsAndInvalidatesPendingRetries() {
        var s = new HealthNotificationRecoveryState();
        Object service = new Object();
        s.created(service);
        long token = s.begin(0);
        assertTrue(s.claim(token));
        assertTrue(s.connected(service));
        assertFalse(s.current(token));
        assertFalse(s.claim(token));
        assertEquals(-1, s.begin(1_000_000));
    }
    @Test public void realDisconnectCanStartANewRecoveryEpisode() {
        var s = new HealthNotificationRecoveryState();
        Object service = new Object();
        s.created(service); s.connected(service);
        assertTrue(s.disconnected(service, false));
        long token = s.begin(5);
        assertTrue(s.claim(token));
        assertEquals(1, s.attempts());
    }
    @Test public void obsoleteLifecycleCallbacksCannotBreakReplacementService() {
        var s = new HealthNotificationRecoveryState();
        Object old = new Object(), next = new Object();
        s.created(old); s.connected(old);
        s.created(next); s.connected(next);
        assertFalse(s.disconnected(old, false));
        assertFalse(s.disconnected(old, true));
        assertFalse(s.connected(old));
        assertEquals(-1, s.begin(50));
    }
    @Test public void destroyDoesTriggerRecoveryButLateConnectFromDestroyedInstanceCannotConfirm() {
        var s = new HealthNotificationRecoveryState();
        Object service = new Object();
        s.created(service); s.connected(service);
        assertTrue(s.disconnected(service, true));
        long token = s.begin(0);
        assertTrue(s.claim(token));
        assertFalse(s.connected(service));
        assertFalse(s.disconnected(service, false));
        assertTrue(s.current(token));
    }
    @Test public void permissionRevocationOrDisableInvalidatesQueuedAttempts() {
        var s = new HealthNotificationRecoveryState();
        long token = s.begin(0);
        s.unauthorized();
        assertFalse(s.claim(token));
        long granted = s.begin(10);
        assertTrue(s.claim(granted));
        s.stop();
        assertFalse(s.current(granted));
    }
    @Test public void serviceRecreationWithoutConnectedCannotResetRetryCount() {
        var s = new HealthNotificationRecoveryState();
        long token = s.begin(0);
        for (int i = 0; i < 4; i++) {
            s.created(new Object());
            assertEquals(-1, s.begin(10));
            assertTrue(s.claim(token));
        }
        assertFalse(s.claim(token));
    }
    @Test public void regrantAfterRevocationIsNotBlockedByAnOldFailureCooldown() {
        var s = new HealthNotificationRecoveryState();
        long token = s.begin(0);
        for (int i = 0; i < 4; i++) s.claim(token);
        s.exhausted(token, 40_000);
        assertEquals(-1, s.begin(40_001));
        s.unauthorized();
        assertTrue(s.begin(40_002) >= 0);
    }
    @Test public void bindingResetRequiresRepeatedAbsenceAndIsLimitedToThirdAttemptOnce() {
        var s = new HealthNotificationRecoveryState();
        long token = s.begin(0);
        s.claim(token);
        assertFalse(s.claimReset(token, true));
        s.claim(token);
        assertFalse(s.claimReset(token, true));
        s.claim(token);
        assertFalse(s.claimReset(token, false));
        assertTrue(s.claimReset(token, true));
        assertFalse(s.claimReset(token, true));
        s.claim(token);
        assertFalse(s.claimReset(token, true));
    }
    @Test public void aConfirmedConnectionInvalidatesBindingReset() {
        var s = new HealthNotificationRecoveryState();
        long token = s.begin(0);
        s.claim(token); s.claim(token); s.claim(token);
        s.connected(new Object());
        assertFalse(s.claimReset(token, true));
    }
    @Test public void retrySpacingIncludesFinalConfirmationWindow() {
        var s = new HealthNotificationRecoveryState();
        long token = s.begin(0);
        long[] delay = {2_000, 8_000, 20_000, 10_000};
        for (long expected : delay) { assertTrue(s.claim(token)); assertEquals(expected, s.nextDelay()); }
    }
}

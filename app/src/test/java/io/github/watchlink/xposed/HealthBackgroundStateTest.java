package io.github.watchlink.xposed;

import org.junit.Test;
import static org.junit.Assert.*;

public class HealthBackgroundStateTest {
    @Test public void missingStartupHistoryCanConvergeAfterFreshCachedEvidence() {
        var s = new HealthBackgroundState();
        assertEquals(-1, s.backgroundToken());
        assertTrue(s.confirmCached(s.revision()));
        assertTrue(s.coldSession()); assertTrue(s.accepts(s.backgroundToken()));
    }
    @Test public void cachedEvidenceClearsHistoricalActivityProtectionWithoutLifecycle() {
        var s = new HealthBackgroundState(); s.classify(true);
        assertTrue(s.foreground()); assertTrue(s.confirmCached(s.revision()));
        assertFalse(s.foreground()); assertTrue(s.coldSession());
    }
    @Test public void activityOpeningAfterIdleSnapshotRevokesIt() {
        var s = new HealthBackgroundState(); long snapshot = s.revision();
        Object a = new Object(); s.created(a);
        assertFalse(s.confirmCached(snapshot)); assertFalse(s.confirmCached(s.revision()));
        assertTrue(s.foreground());
    }
    @Test public void cachedSnapshotCannotBreakExternalReturnOrRotationProtection() {
        var s = new HealthBackgroundState(); Object a = new Object();
        s.created(a); s.started(a); s.external(a); s.stopped(a, false);
        assertFalse(s.confirmCached(s.revision()));
        s.resumed(a); s.stopped(a, true); s.destroyed(a);
        assertFalse(s.confirmCached(s.revision()));
    }
    @Test public void realUiExitKeepsImmediateCleanupInsteadOfColdDrain() {
        var s = new HealthBackgroundState(); Object a = new Object();
        s.classify(false); s.created(a); s.started(a); s.stopped(a, false);
        assertFalse(s.coldSession()); assertTrue(s.accepts(s.backgroundToken()));
    }
    @Test public void idleRecheckDoesNotInvalidateAnInFlightCleanupToken() {
        var s = new HealthBackgroundState(); s.confirmCached(s.revision()); long token = s.backgroundToken();
        assertTrue(s.confirmCached(s.revision())); assertTrue(s.accepts(token));
    }
    @Test public void changingSettingsRevokesAnAlreadyCollectedIdleSnapshot() {
        var s = new HealthBackgroundState(); long revision = s.revision(); s.settingsChanged();
        assertFalse(s.confirmCached(revision));
    }
    @Test public void unknownStartupNeverAuthorizesCleanup() {
        var s = new HealthBackgroundState();
        assertEquals(-1, s.backgroundToken());
        assertFalse(s.accepts(-1));
    }
    @Test public void activityColdStartIsProtectedUntilRealStop() {
        var s = new HealthBackgroundState(); Object a = new Object();
        s.classify(true); assertTrue(s.foreground());
        s.created(a); s.started(a); s.resumed(a); assertEquals(-1, s.backgroundToken());
        s.stopped(a, false); assertTrue(s.backgroundToken() >= 0);
    }
    @Test public void serviceColdStartCanCleanWithoutAnyActivityOrPhoneService() {
        var s = new HealthBackgroundState(); s.classify(false);
        assertTrue(s.accepts(s.backgroundToken()));
    }
    @Test public void stopAfterHotReloadClearsStartupActivityProtection() {
        var s = new HealthBackgroundState(); s.classify(true);
        s.stopped(new Object(), false);
        assertTrue(s.accepts(s.backgroundToken()));
    }
    @Test public void incomingActivityRevokesOldReleaseToken() {
        var s = new HealthBackgroundState(); s.classify(false); long old = s.backgroundToken();
        s.created(new Object()); assertFalse(s.accepts(old));
        assertFalse(s.classify(false)); assertTrue(s.foreground());
    }
    @Test public void delayedStartupQueryCannotReopenAnAlreadyStoppedActivity() {
        var s = new HealthBackgroundState(); Object a = new Object();
        s.created(a); s.started(a); s.stopped(a, false);
        long token = s.backgroundToken();
        assertFalse(s.classify(true)); assertTrue(s.accepts(token));
    }
    @Test public void stoppingOneWindowDoesNotCloseOtherWindow() {
        var s = new HealthBackgroundState(); Object a = new Object(), b = new Object();
        s.created(a); s.started(a); s.created(b); s.started(b);
        s.stopped(a, false); s.destroyed(a); assertTrue(s.foreground());
        s.stopped(b, false); assertTrue(s.backgroundToken() >= 0);
    }
    @Test public void rotationDoesNotCreateBackgroundGap() {
        var s = new HealthBackgroundState(); Object a = new Object(), replacement = new Object();
        s.created(a); s.started(a); s.stopped(a, true); s.destroyed(a);
        assertTrue(s.foreground());
        s.created(replacement); s.started(replacement); s.stopped(replacement, false);
        assertTrue(s.backgroundToken() >= 0);
    }
    @Test public void externalAuthorizationSurvivesStopAndClearsOnReturn() {
        var s = new HealthBackgroundState(); Object a = new Object();
        s.created(a); s.started(a); assertTrue(s.external(a));
        s.stopped(a, false); assertTrue(s.foreground());
        s.resumed(a); s.stopped(a, false); assertFalse(s.foreground());
    }
    @Test public void secondWindowStoppingDoesNotEraseFirstWindowsRotationGap() {
        var s = new HealthBackgroundState(); Object a = new Object(), b = new Object(), replacement = new Object();
        s.created(a); s.started(a); s.created(b); s.started(b);
        s.stopped(a, true); s.destroyed(a); s.stopped(b, false); s.destroyed(b);
        assertTrue(s.foreground());
        s.created(replacement); s.started(replacement); s.stopped(replacement, false);
        assertTrue(s.accepts(s.backgroundToken()));
    }
    @Test public void failedExternalLaunchDoesNotLeavePermanentLease() {
        var s = new HealthBackgroundState(); Object a = new Object();
        s.created(a); s.started(a); s.external(a); s.cancelExternal(a);
        s.stopped(a, false); assertTrue(s.backgroundToken() >= 0);
    }
    @Test public void internalNavigationClearsTemporaryExternalClassification() {
        var s = new HealthBackgroundState(); Object a = new Object(), b = new Object();
        s.created(a); s.started(a); s.external(a); s.stopped(a, false);
        s.created(b); s.started(b); s.stopped(b, false); assertFalse(s.foreground());
    }
    @Test public void settingChangeInvalidatesQueuedCleanupAndAllowsNewAttempt() {
        var s = new HealthBackgroundState(); s.classify(false); long old = s.backgroundToken();
        s.settingsChanged(); assertFalse(s.accepts(old)); assertTrue(s.accepts(s.backgroundToken()));
    }
}

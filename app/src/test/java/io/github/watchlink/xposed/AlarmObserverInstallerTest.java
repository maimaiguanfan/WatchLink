package io.github.watchlink.xposed;

import static org.junit.Assert.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class AlarmObserverInstallerTest {
    @Test public void overlappingColdStartAndUnlockBothDeferBeforeCheckingSessions() {
        var installs = new AlarmObserverInstaller.Installations();
        assertTrue(installs.begin());
        assertTrue(installs.begin());
        installs.finish();
        assertTrue(installs.deferReload(() -> {
            fail("Do not freeze the notification queue during installation");
            return false;
        }));
        installs.finish();
        assertTrue(installs.deferReload(() -> true));
        assertTrue(installs.begin());
        installs.finish();
        assertFalse(installs.deferReload(() -> false));
        assertFalse(installs.begin());
    }

    @Test public void pendingUnlockCannotRestartAfterReloadAcceptance() throws Exception {
        var installs = new AlarmObserverInstaller.Installations();
        var checking = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var reload = new FutureTask<>(() -> installs.deferReload(() -> {
            checking.countDown();
            try { assertTrue(proceed.await(3, TimeUnit.SECONDS)); }
            catch (InterruptedException err) { throw new AssertionError(err); }
            return false;
        }));
        new Thread(reload).start();
        assertTrue(checking.await(3, TimeUnit.SECONDS));
        var unlock = new FutureTask<>(installs::begin);
        new Thread(unlock).start();
        proceed.countDown();
        assertFalse(reload.get(3, TimeUnit.SECONDS));
        assertFalse(unlock.get(3, TimeUnit.SECONDS));
    }

    @Test public void failedInstallCannotResumeAfterCleanup() {
        var installs = new AlarmObserverInstaller.Installations();
        assertTrue(installs.begin());
        installs.close();
        installs.finish();
        assertFalse(installs.begin());
        assertFalse(installs.deferReload(() -> false));
    }
}

package io.github.watchlink.xposed;

import org.junit.Test;
import static org.junit.Assert.*;

public class HealthWorkPauseStateTest {
    @Test public void reopenRetainsRestoreIntentUntilReschedulingSucceeds() {
        var paused = HealthWorkPauseState.initial().change(10, 100, true);
        assertTrue(paused.paused()); assertTrue(paused.restore());
        var open = paused.change(10, 200, false);
        assertFalse(open.paused()); assertTrue(open.restore());
        assertFalse(open.restored().restore());
    }
    @Test public void staleCloseAndDuplicateCannotOverrideLaterOpen() {
        var open = HealthWorkPauseState.initial().change(10, 200, false);
        assertSame(open, open.change(10, 100, true));
        assertSame(open, open.change(10, 200, true));
    }
    @Test public void newBootAllowsLowerMonotonicTimestamp() {
        var paused = HealthWorkPauseState.initial().change(10, 99999, true);
        assertFalse(paused.change(11, 1, false).paused());
        assertSame(paused, paused.change(9, 100000, false));
    }
}

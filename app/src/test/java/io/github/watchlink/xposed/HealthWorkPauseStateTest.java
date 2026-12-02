package io.github.watchlink.xposed;

import org.junit.Test;
import static org.junit.Assert.*;

public class HealthWorkPauseStateTest {
    @Test public void reopeningFromNewProcessRevokesPreviousCleanupRound() {
        var old = HealthWorkPauseState.initial().change(1, 100, true);
        var open = old.change(1, 200, false, 123, 800);
        assertFalse(old.samePause(open));
        assertEquals(123, open.ownerPid());
        assertEquals(800, open.restored().ownerStart());
        assertSame(open, open.change(1, 150, true));
        assertEquals(0, open.change(1, 300, true).ownerPid());
    }
    @Test public void matchingRequiresBothBootAndPauseRevision() {
        var a = HealthWorkPauseState.initial().change(1, 100, true);
        assertTrue(a.samePause(a.restored()));
        assertFalse(a.samePause(a.change(2, 100, true)));
        assertFalse(a.samePause(a.change(1, 101, true)));
        assertFalse(a.samePause(null));
    }
    @Test public void oldJournalMigratesWithoutInventingForegroundOwner() throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        var out = new java.io.DataOutputStream(bytes);
        out.writeInt(1); out.writeInt(9); out.writeLong(100); out.writeBoolean(true); out.writeBoolean(true);
        var old = HealthWorkPauseState.read(new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray())));
        assertTrue(old.paused()); assertEquals(0, old.ownerPid());
        var next = old.change(10, 1, false, 42, 900);
        bytes.reset(); next.write(out);
        assertEquals(next, HealthWorkPauseState.read(new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()))));
    }
    @Test(expected = java.io.IOException.class) public void truncatedJournalIsNotAssumedPaused() throws Exception {
        HealthWorkPauseState.read(new java.io.DataInputStream(new java.io.ByteArrayInputStream(new byte[]{0, 0, 0, 2})));
    }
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

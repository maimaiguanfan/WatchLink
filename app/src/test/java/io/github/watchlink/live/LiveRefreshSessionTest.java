package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

public class LiveRefreshSessionTest {
    @Test public void lateSnapshotCannotOverrideUpdateOrRemovalAfterRequest() {
        var s = new LiveRefreshSession("current", 100);
        s.changed("ums:updated"); s.changed("ums:removed");
        assertTrue(s.accepts("current", 200)); assertFalse(s.untouched("ums:removed"));
        assertFalse(s.untouched("ums:updated")); assertTrue(s.untouched("ums:unmodified"));
        assertTrue(s.changedKeys().contains("ums:removed"));
    }
    @Test public void wrongGenerationExpiredOrOverflowedSnapshotIsRejected() {
        var s = new LiveRefreshSession("new", 100);
        assertFalse(s.accepts("old", 200)); assertFalse(s.accepts("new", 99));
        assertFalse(s.accepts("new", 15100));
        for (int i = 0; i < 129; i++) s.changed("ums:" + i);
        assertFalse(s.accepts("new", 200));
    }
}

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
    @Test public void pagesAreCollectedOutOfOrderBeforeAnyRemovalIsAuthorized() {
        var s = new LiveRefreshSession("paged", 0);
        var retained = java.util.Set.of("ums:1");
        var last = new LiveRefreshSession.Snapshot(java.util.List.of(), retained, true, 1, 2);
        assertNull(s.collect(last));
        assertNull(s.collect(last)); // repeated identical page is harmless
        s.changed("ums:1");
        var all = s.collect(new LiveRefreshSession.Snapshot(java.util.List.of(), retained, true, 0, 2));
        assertNotNull(all); assertTrue(all.complete()); assertFalse(s.untouched("ums:1"));
    }
    @Test public void missingOrConflictingPagesNeverAuthorizeRemoval() {
        var s = new LiveRefreshSession("paged", 0);
        assertNull(s.collect(new LiveRefreshSession.Snapshot(java.util.List.of(), java.util.Set.of(), true, 0, 2)));
        assertNull(s.collect(new LiveRefreshSession.Snapshot(java.util.List.of(), java.util.Set.of("ums:other"), true, 1, 2)));
        assertFalse(s.accepts("paged", 1));
    }
    @Test public void fortyCardsSurviveSnapshotPagination() {
        var s = new LiveRefreshSession("paged", 0);
        var cards = new java.util.ArrayList<LiveWindowPayload>();
        for (int i = 0; i < 40; i++) cards.add(new LiveWindowPayload("UMS", "ums:" + i, "example.app",
                "司机已到达", "请上车", "", "", "TAXI", -1, 0));
        assertNull(s.collect(new LiveRefreshSession.Snapshot(cards.subList(0,32), java.util.Set.of(), true, 0, 2)));
        assertEquals(40, s.collect(new LiveRefreshSession.Snapshot(cards.subList(32,40), java.util.Set.of(), true, 1, 2)).payloads().size());
    }
}

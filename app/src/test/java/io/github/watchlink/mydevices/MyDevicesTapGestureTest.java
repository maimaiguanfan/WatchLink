package io.github.watchlink.mydevices;

import org.junit.Test;
import static org.junit.Assert.*;

public class MyDevicesTapGestureTest {
    private static final String ID = "watchlink_watch_test";

    private MyDevicesTapGesture down() {
        MyDevicesTapGesture gesture = new MyDevicesTapGesture(8);
        gesture.down(1000, 20, 20, ID);
        return gesture;
    }

    private boolean up(MyDevicesTapGesture gesture, long time, float x, float y) {
        return gesture.up(1000, time, time, x, y, 1, ID, 500);
    }

    @Test public void shortStationaryTapIsAcceptedOnlyOnce() {
        MyDevicesTapGesture gesture = down();
        assertTrue(up(gesture, 1100, 20, 20));
        assertFalse(up(gesture, 1100, 20, 20));
    }

    @Test public void longPressReleaseDoesNotAlsoOpenPanel() {
        assertTrue(up(down(), 1499, 20, 20));
        assertFalse(up(down(), 1500, 20, 20));
        assertFalse(up(down(), 2000, 20, 20));
        // A queued UP must not become a tap after the UI has already timed out.
        assertFalse(down().up(1000, 1100, 1600, 20, 20, 1, ID, 500));
    }

    @Test public void draggingAwayAndBackNeverBecomesATap() {
        MyDevicesTapGesture gesture = down();
        gesture.move(40, 20, 1);
        gesture.move(20, 20, 1);
        assertFalse(up(gesture, 1100, 20, 20));
        // Also check the final position when no MOVE was delivered.
        assertFalse(up(down(), 1100, 40, 20));
    }

    @Test public void cancelledAndMultiTouchGesturesStayNative() {
        MyDevicesTapGesture gesture = down();
        gesture.cancel();
        assertFalse(up(gesture, 1100, 20, 20));
        gesture = down();
        gesture.move(20, 20, 2);
        assertFalse(up(gesture, 1100, 20, 20));
    }

    @Test public void recycledCardOrUnmatchedUpCannotLaunchWrongDevice() {
        assertFalse(down().up(1000, 1100, 1100, 20, 20, 1, "another-watch", 500));
        assertFalse(down().up(999, 1100, 1100, 20, 20, 1, ID, 500));
        assertFalse(up(new MyDevicesTapGesture(8), 1100, 20, 20));
    }

    @Test public void cardsHaveIndependentMovementAndDebounceState() {
        MyDevicesTapGesture first = down();
        MyDevicesTapGesture second = down();
        first.move(40, 20, 1);
        first.launched(1050);
        assertFalse(up(first, 1100, 20, 20));
        assertFalse(first.canLaunch(1100));
        assertTrue(up(second, 1100, 20, 20));
        assertTrue(second.canLaunch(1100));
        assertTrue(first.canLaunch(1651));
    }
}

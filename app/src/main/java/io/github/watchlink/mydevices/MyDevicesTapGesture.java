package io.github.watchlink.mydevices;

/** One card's single-pointer tap candidate. Times use MotionEvent's uptime clock. */
public final class MyDevicesTapGesture {
    private final int slop;
    private boolean tracking;
    private float downX, downY;
    private long downTime;
    private String deviceId;
    private long lastLaunch = -1;

    public MyDevicesTapGesture(int slop) { this.slop = slop; }

    public void down(long time, float x, float y, String id) {
        downTime = time;
        downX = x;
        downY = y;
        deviceId = id;
        tracking = id != null;
    }

    public void move(float x, float y, int pointers) {
        if (pointers != 1 || Math.hypot(x - downX, y - downY) > slop) cancel();
    }

    public void cancel() { tracking = false; }

    public boolean up(long sequenceStart, long eventTime, long now, float x, float y,
                      int pointers, String id, int longPressTimeout) {
        move(x, y, pointers);
        boolean tap = tracking && downTime == sequenceStart && deviceId.equals(id)
                && eventTime >= downTime && now >= eventTime
                && now - downTime < longPressTimeout;
        cancel();
        return tap;
    }

    public boolean canLaunch(long now) { return lastLaunch < 0 || now - lastLaunch > 600L; }
    public void launched(long now) { lastLaunch = now; }
}

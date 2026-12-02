package io.github.watchlink.xposed;

/** One service lifetime. Any unproven/active run keeps the native timeout for this lifetime. */
final class HealthPlanIdleState {
    private int pending;
    private int startId;
    private long generation;
    private boolean unsafe;
    private boolean destroyed;

    synchronized void started(int id) { startId = id; generation++; }
    synchronized void queued() { pending++; generation++; }
    synchronized void completed(boolean confirmedEmpty) {
        if (pending <= 0) unsafe = true; // Includes work queued before a hot reload.
        else pending--;
        unsafe |= !confirmedEmpty;
    }
    synchronized void destroy() { destroyed = true; generation++; }
    synchronized long generation() { return generation; }
    synchronized int stoppableStartId(long expectedGeneration, int nativePending) {
        return !destroyed && !unsafe && pending == 0 && nativePending == 0
                && generation == expectedGeneration && startId > 0 ? startId : 0;
    }
}

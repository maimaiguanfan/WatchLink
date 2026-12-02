package io.github.watchlink.xposed;

/** Worker-confined lifecycle and retry budget. Service identity protects replacement instances. */
final class HealthNotificationRecoveryState {
    static final int MAX_ATTEMPTS = 4;
    static final long CONFIRM_MILLIS = 10_000;
    static final long COOLDOWN_MILLIS = 60_000;
    private java.lang.ref.WeakReference<Object> listener = new java.lang.ref.WeakReference<>(null);
    private boolean destroyed;
    private boolean connected;
    private boolean running;
    private int attempts;
    private boolean resetUsed;
    private long generation;
    private long notBefore;

    void created(Object instance) {
        if (listener.get() == instance) return;
        listener = new java.lang.ref.WeakReference<>(instance);
        connected = false;
        destroyed = false;
        // Creating the Service is not proof of connection and must not reset a retry budget.
    }
    boolean connected(Object instance) {
        if (listener.get() != null && listener.get() != instance || this.destroyed && listener.get() == instance) return false;
        listener = new java.lang.ref.WeakReference<>(instance);
        destroyed = false;
        connected = true;
        notBefore = 0;
        stop();
        return true;
    }
    boolean disconnected(Object instance, boolean destroyed) {
        if (listener.get() != null && listener.get() != instance || this.destroyed && listener.get() == instance) return false;
        listener = new java.lang.ref.WeakReference<>(instance);
        this.destroyed = destroyed;
        if (connected) { notBefore = 0; stop(); }
        connected = false;
        return true;
    }
    long begin(long now) {
        if (connected || running || now < notBefore) return -1;
        running = true;
        attempts = 0;
        resetUsed = false;
        return ++generation;
    }
    boolean current(long token) { return running && !connected && generation == token; }
    boolean claim(long token) {
        if (!current(token) || attempts >= MAX_ATTEMPTS) return false;
        attempts++;
        return true;
    }
    long nextDelay() {
        return switch (attempts) {
            case 1 -> 2_000;
            case 2 -> 8_000;
            case 3 -> 20_000;
            default -> CONFIRM_MILLIS;
        };
    }
    boolean claimReset(long token, boolean repeatedlyAbsent) {
        if (!current(token) || attempts != 3 || resetUsed || !repeatedlyAbsent) return false;
        resetUsed = true;
        return true;
    }
    int attempts() { return attempts; }
    boolean exhausted(long token, long now) {
        if (!current(token)) return false;
        stop();
        notBefore = now + COOLDOWN_MILLIS;
        return true;
    }
    void stop() { running = false; generation++; }
    void unauthorized() { connected = false; notBefore = 0; stop(); }
}

package io.github.watchlink.xposed;

/** Ordered across processes and reboots; a delayed close cannot overwrite a later user open. */
record HealthWorkPauseState(int boot, long event, boolean paused, boolean restore) {
    static HealthWorkPauseState initial() { return new HealthWorkPauseState(-1, -1, false, false); }
    HealthWorkPauseState change(int newBoot, long newEvent, boolean close) {
        if (newBoot < boot || newBoot == boot && newEvent <= event) return this;
        return new HealthWorkPauseState(newBoot, newEvent, close, restore || close);
    }
    HealthWorkPauseState restored() { return new HealthWorkPauseState(boot, event, paused, false); }
}

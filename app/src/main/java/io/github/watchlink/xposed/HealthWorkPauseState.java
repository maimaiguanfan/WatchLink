package io.github.watchlink.xposed;

/** Ordered across processes and reboots; a delayed close cannot overwrite a later user open. */
record HealthWorkPauseState(int boot, long event, boolean paused, boolean restore,
                            int ownerPid, long ownerStart) {
    HealthWorkPauseState(int boot, long event, boolean paused, boolean restore) {
        this(boot, event, paused, restore, 0, 0);
    }
    static HealthWorkPauseState initial() { return new HealthWorkPauseState(-1, -1, false, false); }
    HealthWorkPauseState change(int newBoot, long newEvent, boolean close) {
        return change(newBoot, newEvent, close, 0, 0);
    }
    HealthWorkPauseState change(int newBoot, long newEvent, boolean close, int pid, long start) {
        if (newBoot < boot || newBoot == boot && newEvent <= event) return this;
        return new HealthWorkPauseState(newBoot, newEvent, close, restore || close,
                close ? 0 : pid, close ? 0 : start);
    }
    boolean samePause(HealthWorkPauseState other) {
        return other != null && paused && other.paused && boot == other.boot && event == other.event;
    }
    HealthWorkPauseState restored() { return new HealthWorkPauseState(boot, event, paused, false, ownerPid, ownerStart); }

    static HealthWorkPauseState read(java.io.DataInput input) throws java.io.IOException {
        int version = input.readInt();
        if (version != 1 && version != 2) throw new java.io.IOException("Unknown journal version");
        int boot = input.readInt(); long event = input.readLong();
        boolean paused = input.readBoolean(), restore = input.readBoolean();
        return new HealthWorkPauseState(boot, event, paused, restore,
                version == 2 ? input.readInt() : 0, version == 2 ? input.readLong() : 0);
    }
    void write(java.io.DataOutput output) throws java.io.IOException {
        output.writeInt(2); output.writeInt(boot); output.writeLong(event);
        output.writeBoolean(paused); output.writeBoolean(restore);
        output.writeInt(ownerPid); output.writeLong(ownerStart);
    }
}

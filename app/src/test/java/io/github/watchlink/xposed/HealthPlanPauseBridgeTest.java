package io.github.watchlink.xposed;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static org.junit.Assert.*;

public class HealthPlanPauseBridgeTest {
    @Test public void clearsSystemServiceRecordBeforeProcessRelease() {
        var calls = new ArrayList<String>();
        HealthPlanPauseBridge.stopThenRelease(() -> true, () -> calls.add("stop"), () -> calls.add("kill"));
        assertEquals(List.of("stop", "kill"), calls);
    }

    @Test public void reopeningBeforeQueuedCleanupPreventsBothOperations() {
        HealthPlanPauseBridge.stopThenRelease(() -> false,
                () -> fail("reopened service must remain available"), () -> fail("reopened main must survive"));
    }

    @Test public void disablingOrReopeningDuringBinderStopRevokesKill() {
        var enabled = new AtomicBoolean(true);
        HealthPlanPauseBridge.stopThenRelease(enabled::get,
                () -> enabled.set(false), () -> fail("release was revoked"));
        assertFalse(enabled.get());
    }

    @Test public void stopFailureDoesNotCreateAnotherKillRestartCycleInFallback() {
        try {
            HealthPlanPauseBridge.stopThenRelease(() -> true,
                    () -> { throw new IllegalStateException("simulated Binder failure"); },
                    () -> fail("must not kill before stopping the record"));
            fail("expected failure");
        } catch (IllegalStateException expected) { }
    }
}

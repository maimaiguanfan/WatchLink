package io.github.watchlink.xposed;

import org.junit.Test;
import static org.junit.Assert.*;

public class HealthPlanIdleStateTest {
    @Test public void onlyCompletedEmptyWorkMayStopLatestStart() {
        var state = new HealthPlanIdleState();
        state.started(3);
        state.queued();
        assertEquals(0, state.stoppableStartId(state.generation(), 0));
        state.completed(true);
        assertEquals(3, state.stoppableStartId(state.generation(), 0));
        assertEquals(0, state.stoppableStartId(state.generation(), 1));
    }

    @Test public void timeoutFailureOrActualPlanKeepsNativeTimeoutForWholeLifetime() {
        var state = new HealthPlanIdleState();
        state.started(1);
        state.queued();
        state.queued();
        state.completed(false);
        state.completed(true);
        assertEquals(0, state.stoppableStartId(state.generation(), 0));
    }

    @Test public void overlappingRunsAndNewStartsInvalidateOldCleanup() {
        var state = new HealthPlanIdleState();
        state.started(1);
        state.queued();
        state.queued();
        state.completed(true);
        assertEquals(0, state.stoppableStartId(state.generation(), 0));
        state.completed(true);
        long old = state.generation();
        state.started(2);
        assertEquals(0, state.stoppableStartId(old, 0));
        state.queued();
        assertEquals(0, state.stoppableStartId(state.generation(), 0));
        state.completed(true);
        assertEquals(2, state.stoppableStartId(state.generation(), 0));
    }

    @Test public void unobservedWorkAndDestroyedServicesCannotBeStopped() {
        var late = new HealthPlanIdleState();
        late.started(1);
        late.completed(true);
        assertEquals(0, late.stoppableStartId(late.generation(), 0));
        var destroyed = new HealthPlanIdleState();
        destroyed.started(1);
        destroyed.queued();
        destroyed.completed(true);
        destroyed.destroy();
        assertEquals(0, destroyed.stoppableStartId(destroyed.generation(), 0));
    }
}

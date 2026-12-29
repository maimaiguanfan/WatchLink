package io.github.watchlink.healthsync;

import java.lang.reflect.Method;
import org.junit.Test;

import static org.junit.Assert.*;

public class OHealthSleepScoreTest {
    private static final SleepScoreInput INPUT = new SleepScoreInput(1_600_000_000_000L, "UTC", new short[]{1,2,3});
    private static final Object USER = new Object(), OSA = new Object();

    public static final class LegacyResult {
        public int sleepScore = 74;
        public int sleepScoreCheck = 30;
    }

    public static LegacyResult legacy(int recovery, long start, long clock, short[] stages, byte[] screen,
                                       int count, Object user, Object osa) {
        assertArrayEquals(new byte[INPUT.stages().length], screen);
        verify(recovery, start, clock, stages, count, user, osa);
        return new LegacyResult();
    }

    public static int scoreOnly(int recovery, long start, long clock, short[] stages, int count, Object user, Object osa) {
        verify(recovery, start, clock, stages, count, user, osa);
        return 82;
    }

    private static void verify(int recovery, long start, long clock, short[] stages, int count, Object user, Object osa) {
        assertEquals(35, recovery);
        assertEquals(INPUT.start(), start);
        assertEquals(231500, clock);
        assertSame(INPUT.stages(), stages);
        assertEquals(stages.length, count);
        assertSame(USER, user);
        assertSame(OSA, osa);
    }

    @Test public void readsOriginalLegacyScore() throws Exception {
        Method legacy = getClass().getMethod("legacy", int.class, long.class, long.class, short[].class,
                byte[].class, int.class, Object.class, Object.class);
        assertEquals(74, OHealthSleepScore.invokeScore(legacy, 35, INPUT, 231500, USER, OSA));
    }

    @Test public void usesScoreOnlyWithoutPhoneHistoryOn613() throws Exception {
        Method direct = getClass().getMethod("scoreOnly", int.class, long.class, long.class, short[].class,
                int.class, Object.class, Object.class);
        assertEquals(82, OHealthSleepScore.invokeScore(direct, 35, INPUT, 231500, USER, OSA));
    }
}

package io.github.watchlink.xposed;

import android.content.Context;
import org.junit.Test;
import static org.junit.Assert.*;

public class ClockEarlyCaptureTest {
    static class Instance {}
    static class Other {}
    static class Known {
        public static void start(Context context, Instance instance, Boolean flag) {}
        public static void unrelated(Context context, Instance instance, Boolean flag) {}
    }
    static class Ambiguous {
        public static void start(Context context, Instance instance, Boolean flag) {}
        public static void start(Context context, Other instance, Boolean flag) {}
    }
    static class Unsupported {
        public static void start(Context context, Instance instance, boolean flag) {}
    }
    @Test public void resolvesOnlyUniqueVerifiedShapeWithoutObfuscatedClassName() throws Exception {
        assertEquals(Known.class.getDeclaredMethod("start", Context.class, Instance.class, Boolean.class),
                ClockEarlyCapture.findStart(Known.class));
        assertNull(ClockEarlyCapture.findStart(Ambiguous.class));
        assertNull(ClockEarlyCapture.findStart(Unsupported.class));
    }
}

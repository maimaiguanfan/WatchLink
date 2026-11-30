package io.github.watchlink.xposed;

import android.content.Context;
import android.content.Intent;
import org.junit.Test;
import static org.junit.Assert.*;

public class HostStartupCaptureTest {
    static class RenamedTimer { public void renamed(Context context, Intent intent) {} }
    static class AmbiguousTimer {
        public void first(Context context, Intent intent) {}
        public void second(Context context, Intent intent) {}
    }
    static class WrongShape { public static void show(Context context, Intent intent) {} }
    @Test public void fallbackRequiresUniqueExactShape() throws Exception {
        assertEquals(RenamedTimer.class.getDeclaredMethod("renamed", Context.class, Intent.class),
                HostStartupCapture.unique(RenamedTimer.class, void.class, false, Context.class, Intent.class));
        assertNull(HostStartupCapture.unique(AmbiguousTimer.class, void.class, false, Context.class, Intent.class));
        assertNull(HostStartupCapture.unique(WrongShape.class, void.class, false, Context.class, Intent.class));
    }
}

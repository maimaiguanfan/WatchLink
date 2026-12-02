package io.github.watchlink.notify;

import org.junit.Test;
import static org.junit.Assert.*;

public class NotificationDeleteFrameTest {
    private byte[] frame() { return new byte[]{1, 1, 3, 2, 1, 65, 3, 1, 66, 4, 4, 0, 0, 0, 1}; }
    @Test public void acceptsCompleteNativeIdentity() { assertTrue(NotificationDeleteFrame.hasIdentity(frame(), 3)); }
    @Test public void rejectsTypeOnlyAndPartialIdentity() {
        assertFalse(NotificationDeleteFrame.hasIdentity(new byte[]{1, 1, 3}, 3));
        assertFalse(NotificationDeleteFrame.hasIdentity(new byte[]{1, 1, 3, 2, 1, 65, 3, 1, 66}, 3));
        assertFalse(NotificationDeleteFrame.hasIdentity(new byte[]{1, 1, 3, 2, 0, 3, 1, 66, 4, 1, 1}, 3));
    }
    @Test public void rejectsTruncatedOrDuplicateOrWrongType() {
        assertFalse(NotificationDeleteFrame.hasIdentity(new byte[]{1, 1, 3, 2, (byte) 128}, 3));
        assertFalse(NotificationDeleteFrame.hasIdentity(new byte[]{1, 1, 3, 2, 127}, 3));
        byte[] duplicate = java.util.Arrays.copyOf(frame(), frame().length + 3);
        duplicate[duplicate.length - 3] = 1; duplicate[duplicate.length - 2] = 1; duplicate[duplicate.length - 1] = 3;
        assertFalse(NotificationDeleteFrame.hasIdentity(duplicate, 3));
        assertFalse(NotificationDeleteFrame.hasIdentity(frame(), 127));
        assertFalse(NotificationDeleteFrame.hasIdentity(null, 3));
    }
    @Test public void acceptsNativeMultiByteKeyLength() {
        byte[] bytes = new byte[143];
        byte[] prefix = {1, 1, 3, 2, 1, 65, 3, (byte) 129, 0};
        System.arraycopy(prefix, 0, bytes, 0, prefix.length);
        java.util.Arrays.fill(bytes, 9, 137, (byte) 65);
        byte[] suffix = {4, 4, 0, 0, 0, 1};
        System.arraycopy(suffix, 0, bytes, 137, suffix.length);
        assertTrue(NotificationDeleteFrame.hasIdentity(bytes, 3));
    }
}

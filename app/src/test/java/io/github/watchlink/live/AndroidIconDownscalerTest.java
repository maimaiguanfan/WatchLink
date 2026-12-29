package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

public class AndroidIconDownscalerTest {
    private final AndroidIconDownscaler downscaler = new AndroidIconDownscaler();

    @Test public void boundsRejectDecompressionBombsAndInvalidDimensions() {
        assertTrue(AndroidIconDownscaler.acceptableBounds(96, 96));
        assertTrue(AndroidIconDownscaler.acceptableBounds(4096, 4096));
        assertTrue(AndroidIconDownscaler.acceptableBounds(4096, 1));
        assertTrue(AndroidIconDownscaler.acceptableBounds(1, 4096));

        assertFalse(AndroidIconDownscaler.acceptableBounds(0, 96));
        assertFalse(AndroidIconDownscaler.acceptableBounds(96, 0));
        assertFalse(AndroidIconDownscaler.acceptableBounds(-64, 64));
        assertFalse(AndroidIconDownscaler.acceptableBounds(4097, 16));
        assertFalse(AndroidIconDownscaler.acceptableBounds(16, 4097));
        // 4096 x 4097 exceeds the dimension and pixel caps; 3000 x 6000 stays under dimension cap
        // but exceeds the 16M pixel cap.
        assertFalse(AndroidIconDownscaler.acceptableBounds(3000, 6000));
    }

    @Test public void sampleSizeIsPowerOfTwoAndBoundsDecodedEdge() {
        assertEquals(1, AndroidIconDownscaler.sampleSizeFor(96, 96));
        assertEquals(1, AndroidIconDownscaler.sampleSizeFor(128, 128));
        assertEquals(2, AndroidIconDownscaler.sampleSizeFor(256, 128));
        assertEquals(8, AndroidIconDownscaler.sampleSizeFor(1024, 1024));
        assertEquals(32, AndroidIconDownscaler.sampleSizeFor(4096, 4096));

        for (int edge : new int[]{128, 129, 256, 300, 512, 1024, 2048, 4096}) {
            int sample = AndroidIconDownscaler.sampleSizeFor(edge, edge);
            assertTrue("power of two for " + edge, Integer.bitCount(sample) == 1);
            int decoded = edge / sample;
            assertTrue("decoded edge " + decoded + " for " + edge,
                    decoded >= AndroidIconDownscaler.MIN_DECODE_EDGE
                            && decoded < AndroidIconDownscaler.MIN_DECODE_EDGE * 2);
        }
    }

    @Test public void invalidArgumentsReturnNullBeforeDecoding() {
        assertNull(downscaler.scale(null, 100));
        assertNull(downscaler.scale(new byte[0], 100));
        assertNull(downscaler.scale(new byte[]{1, 2, 3}, 0));
        assertNull(downscaler.scale(new byte[]{1, 2, 3}, -1));
    }
}

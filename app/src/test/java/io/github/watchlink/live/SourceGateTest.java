package io.github.watchlink.live;

import org.junit.Test;
import static org.junit.Assert.*;

public class SourceGateTest {
    @Test public void parsesKnownValuesCaseAndWhitespaceInsensitively() {
        assertEquals(SourceGate.OFF, SourceGate.parse("off"));
        assertEquals(SourceGate.OFF, SourceGate.parse(" OFF "));
        assertEquals(SourceGate.ON, SourceGate.parse("on"));
        assertEquals(SourceGate.ON, SourceGate.parse("\tOn\n"));
    }

    @Test public void unknownNullOrEmptyValuesFallBackToUnset() {
        assertSame(SourceGate.UNSET, SourceGate.parse(null));
        assertSame(SourceGate.UNSET, SourceGate.parse(""));
        assertSame(SourceGate.UNSET, SourceGate.parse("   "));
        assertSame(SourceGate.UNSET, SourceGate.parse("true"));
        assertSame(SourceGate.UNSET, SourceGate.parse("1"));
        assertSame(SourceGate.UNSET, SourceGate.parse("garbage"));
    }

    @Test public void encodeRoundTrips() {
        for (SourceGate gate : SourceGate.values()) {
            assertEquals(gate, SourceGate.parse(gate.encode()));
        }
        assertEquals("off", SourceGate.OFF.encode());
        assertEquals("on", SourceGate.ON.encode());
        assertEquals("", SourceGate.UNSET.encode());
    }
}

package io.github.watchlink.xposed;

import org.junit.Test;
import static org.junit.Assert.*;

public final class HealthCooperativeReadinessTest {
    private record Main(String id, String bits) {}

    private static HealthCooperativeReadiness.LiveDeviceSnapshot route(Main... devices) throws Exception {
        return HealthCooperativeReadiness.liveSnapshot(java.util.Arrays.asList(devices),
                Main.class.getDeclaredMethod("id"), Main.class.getDeclaredMethod("bits"));
    }

    @Test public void smartEdgeChecksTheSameFirstMainDeviceThatReceivesTheCard() throws Exception {
        var watch = new Main("fixture-watch", "00".repeat(10) + "10" + "00".repeat(16) + "08");
        var second = new Main("fixture-band", "00".repeat(28));
        var selected = route(watch, second);
        assertTrue(selected.connected());
        assertEquals(Boolean.TRUE, selected.bit84());
        assertEquals(Boolean.TRUE, selected.bit219());
        assertEquals(io.github.watchlink.alarm.probe.DeviceToken.of(watch.id()), selected.deviceToken());
        assertFalse(selected.toString().contains(selected.deviceToken()));
        assertFalse(selected.toString().contains(watch.id()));
        assertEquals(Boolean.FALSE, route(second, watch).bit84());
        assertNotEquals(selected.deviceToken(), route(second, watch).deviceToken());
    }

    @Test public void missingLiveTargetCannotBorrowAnotherDevicesIdentity() throws Exception {
        var other = new Main("fixture-other", "ff".repeat(28));
        assertFalse(route().connected());
        assertFalse(route(null, other).connected());
        assertNull(route(new Main(" ", other.bits()), other).deviceToken());
        assertNull(route(new Main("fixture", null), other).bit84());
    }

    @Test public void decodesOnlyCapability200InTheNativeOrder() {
        assertEquals(Boolean.TRUE, HealthCooperativeReadiness.capability200("FE ".repeat(25) + "a1"));
        assertEquals(Boolean.FALSE, HealthCooperativeReadiness.capability200("ff".repeat(25) + "fE" + "01"));
        assertEquals(Boolean.FALSE, HealthCooperativeReadiness.capability200("ff".repeat(25)));
        assertNull(HealthCooperativeReadiness.capability200(null));
        assertNull(HealthCooperativeReadiness.capability200(" "));
        assertNull(HealthCooperativeReadiness.capability200("fff"));
        assertNull(HealthCooperativeReadiness.capability200("Z0".repeat(25) + "01"));
    }

    @Test public void onlyExplicitBooleanRowsDescribeTheSwitch() {
        assertEquals("READY_SUPPORTED_ON", HealthCooperativeReadiness.switchState("true"));
        assertEquals("READY_SUPPORTED_OFF", HealthCooperativeReadiness.switchState("false"));
        assertEquals("READY_UNKNOWN", HealthCooperativeReadiness.switchState(null));
        assertEquals("READY_UNKNOWN", HealthCooperativeReadiness.switchState("1"));
        assertEquals("READY_SUPPORTED_ON", new HealthCooperativeReadiness.Result("READY_SUPPORTED_ON", "private").toString());
    }
}

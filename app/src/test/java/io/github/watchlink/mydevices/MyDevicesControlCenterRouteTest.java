package io.github.watchlink.mydevices;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class MyDevicesControlCenterRouteTest {
    public static class WrongReturn {
        public Object getType() { return "activity"; }
    }
    public static class WrongStatic {
        public static String getType() { return "activity"; }
    }

    @Test public void changedEventAbiIsRejectedBeforeAnyRedirect() {
        assertThrows(NoSuchMethodException.class, () -> new MyDevicesControlCenterRoute(WrongReturn.class));
        assertThrows(NoSuchMethodException.class, () -> new MyDevicesControlCenterRoute(WrongStatic.class));
        assertThrows(NoSuchMethodException.class, () -> new MyDevicesControlCenterRoute(Object.class));
    }

    private static final String MODULE = "io.github.maimaiguanfan.watchlink";
    private static final String ID = MyDevicesCardCodec.syntheticDeviceId("AA:BB:CC:DD:EE:01", null);

    // Reflective fixture follows the APK-confirmed ClickEvent constructor/getter/copy ABI.
    public record Event(String type, String packageName, String action, int flags,
                        String dataUri, String uri, String method, List<?> params) {
        public String getType() { return type; }
        public String getPackageName() { return packageName; }
        public int getFlags() { return flags; }
        public String getDataUri() { return dataUri; }
        public String getUri() { return uri; }
        public String getMethod() { return method; }
        public List<?> getParams() { return params; }
        public Event copy(String t, String p, String a, int f, String d, String u, String m, List<?> ps) {
            return new Event(t, p, a, f, d, u, m, ps);
        }
    }

    private static Event activity(String pkg) {
        return new Event("activity", pkg, "com.oplus.mydevices.ACTION_DEVICE_DETAILED_PAGE",
                0x30008000, "", "", "", List.of("device_id=" + ID, "device_title=Watch"));
    }

    @Test public void controlCenterOpensNativePanelPreservingDeviceAndFlags() throws Exception {
        var adapter = new MyDevicesControlCenterRoute(Event.class);
        Event original = activity(MODULE);
        Event stats = new Event("provider", MyDevicesControlCenterRoute.HOST_PACKAGE, "", 0,
                "", "content://com.oplus.mydevices.authority.launcher_cards",
                "com.oplus.mydevices.clickBindCard", List.of("deviceId=" + ID));
        var events = List.of(original, stats);
        var result = adapter.redirect(ID, MODULE, MODULE, events);
        Event destination = (Event) result.get(0);
        assertEquals(MyDevicesControlCenterRoute.HOST_PACKAGE, destination.packageName());
        assertEquals(MyDevicesControlCenterRoute.PANEL_ACTION, destination.action());
        assertEquals(original.flags(), destination.flags());
        assertSame(original.params(), destination.params());
        assertSame(stats, result.get(1));
        assertEquals(MODULE, original.packageName());
        // :cards can adopt this ID on cold launch without any ticket or cache.
        assertEquals(ID, MyDevicesPanelIdentity.resolve(ID, null, null));
    }

    @Test public void otherDevicesAndIncompleteIdentityKeepOriginalEvents() throws Exception {
        var adapter = new MyDevicesControlCenterRoute(Event.class);
        var events = List.of(activity(MODULE));
        assertSame(events, adapter.redirect("native-watch", MODULE, MODULE, events));
        assertSame(events, adapter.redirect(ID, "com.heytap.health", MODULE, events));
        assertSame(events, adapter.redirect(MyDevicesCardCodec.DEVICE_ID_PREFIX, MODULE, MODULE, events));
        assertSame(events, adapter.redirect(null, MODULE, MODULE, events));
    }

    @Test public void alreadyNativeDestinationAndEmptyEventsAreUnchanged() throws Exception {
        var adapter = new MyDevicesControlCenterRoute(Event.class);
        var events = List.of(activity(MyDevicesControlCenterRoute.HOST_PACKAGE));
        assertSame(events, adapter.redirect(ID, MODULE, MODULE, events));
        var empty = List.of();
        assertSame(empty, adapter.redirect(ID, MODULE, MODULE, empty));
    }
}

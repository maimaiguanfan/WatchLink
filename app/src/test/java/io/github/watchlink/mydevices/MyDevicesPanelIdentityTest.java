package io.github.watchlink.mydevices;

import org.junit.Test;
import static org.junit.Assert.*;

public class MyDevicesPanelIdentityTest {
    private static MyDevicesCardCodec.CardSnapshot watch(String mac) {
        return new MyDevicesCardCodec.CardSnapshot(MyDevicesCardCodec.syntheticDeviceId(mac, null),
                "HUAWEI WATCH FIT 5", mac, true, 50, false, 1);
    }

    @Test public void nativeActivityCanAdoptVirtualIdWithoutLaunchTicketOrCache() {
        String id = watch("AA:BB:CC:DD:EE:01").deviceId();
        assertEquals(id, MyDevicesPanelIdentity.resolve(id, null, null));
    }

    @Test public void nativeBluetoothRouteUsesOnlyTheExactHealthWatchAddress() {
        var current = watch("AA:BB:CC:DD:EE:01");
        assertEquals(current.deviceId(), MyDevicesPanelIdentity.resolve("native-device", "aa:bb:cc:dd:ee:01", current));
        assertNull(MyDevicesPanelIdentity.resolve("native-device", "AA:BB:CC:DD:EE:02", current));
        assertNull(MyDevicesPanelIdentity.resolve("HUAWEI WATCH FIT 5", "", current));
        assertNull(MyDevicesPanelIdentity.resolve(null, "AA:BB:CC:DD:EE:01", null));
    }

    @Test public void missingOrMalformedAddressesNeverMatchEachOther() {
        assertNull(MyDevicesPanelIdentity.resolve("native-device", "", watch("")));
        assertNull(MyDevicesPanelIdentity.resolve("native-device", "unknown", watch("unknown")));
        assertNull(MyDevicesPanelIdentity.resolve(MyDevicesCardCodec.DEVICE_ID_PREFIX, null, null));
    }

    @Test public void switchingWatchesDoesNotReuseEvenAnIdenticalImageHash() {
        String first = watch("AA:BB:CC:DD:EE:01").deviceId();
        String second = watch("AA:BB:CC:DD:EE:02").deviceId();
        String firstFile = MyDevicesIconCache.fileName(first, "12345678", true);
        String secondFile = MyDevicesIconCache.fileName(second, "12345678", true);
        assertNotEquals(firstFile, secondFile);
        assertTrue(MyDevicesIconCache.belongsTo(first, firstFile));
        assertFalse(MyDevicesIconCache.belongsTo(second, firstFile));
        assertTrue(MyDevicesIconCache.belongsTo(second, secondFile));
        assertFalse(MyDevicesIconCache.belongsTo(first, "watchlink_watch_icon_12345678.webp"));
    }

    @Test public void cacheNamesRejectPathsAndInvalidIds() {
        assertNull(MyDevicesIconCache.fileName("../watch", "12345678", true));
        String id = watch("AA:BB:CC:DD:EE:01").deviceId();
        assertNull(MyDevicesIconCache.fileName(id, "../1234", true));
        assertFalse(MyDevicesIconCache.belongsTo(id, "../image.png"));
    }
}

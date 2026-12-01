package io.github.watchlink.mydevices;

/** Routes only our virtual card or the exact watch previously identified by Health. */
public final class MyDevicesPanelIdentity {
    public static String resolve(String deviceId, String mac, MyDevicesCardCodec.CardSnapshot known) {
        if (deviceId != null && deviceId.startsWith(MyDevicesCardCodec.DEVICE_ID_PREFIX)
                && deviceId.length() > MyDevicesCardCodec.DEVICE_ID_PREFIX.length()
                && deviceId.length() <= 128) return deviceId;
        if (known == null || !known.valid()) return null;
        String address = normalizeMac(mac);
        if (!address.isEmpty() && address.equals(normalizeMac(known.macAddress()))) return known.deviceId();
        return null;
    }

    private static String normalizeMac(String value) {
        if (value == null) return "";
        String address = value.trim().toUpperCase(java.util.Locale.ROOT);
        return address.matches("[0-9A-F]{2}(:[0-9A-F]{2}){5}") ? address : "";
    }

    private MyDevicesPanelIdentity() {}
}

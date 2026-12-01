package io.github.watchlink.mydevices;

/** Device-scoped names for our private MyDevices icon cache; no raw MAC in filenames. */
public final class MyDevicesIconCache {
    private static String prefix(String id) {
        if (id == null || !id.startsWith(MyDevicesCardCodec.DEVICE_ID_PREFIX)) return null;
        String suffix = id.substring(MyDevicesCardCodec.DEVICE_ID_PREFIX.length());
        return suffix.matches("[A-Za-z0-9-]{1,64}") ? "watchlink_watch_icon_" + suffix + "_" : null;
    }

    public static String fileName(String id, String hash, boolean webp) {
        String prefix = prefix(id);
        return prefix == null || hash == null || !hash.matches("[A-Za-z0-9_-]{4,32}")
                ? null : prefix + hash + (webp ? ".webp" : ".png");
    }

    public static boolean belongsTo(String id, String fileName) {
        String prefix = prefix(id);
        return prefix != null && fileName != null && fileName.startsWith(prefix)
                && fileName.substring(prefix.length()).matches("[A-Za-z0-9_-]{4,32}\\.(webp|png)");
    }

    private MyDevicesIconCache() {}
}

package io.github.watchlink.notify;

/** Validate native deletion output before submission; never send a type-only fallback. */
public final class NotificationDeleteFrame {
    private NotificationDeleteFrame() {}
    public static boolean hasIdentity(byte[] tlv, int messageType) {
        if (tlv == null || tlv.length > 8192) return false;
        int seen = 0;
        for (int pos = 0; pos < tlv.length;) {
            int tag = tlv[pos++] & 255;
            int length = 0, bytes = 0, b;
            do {
                if (pos >= tlv.length || ++bytes > 3) return false;
                b = tlv[pos++] & 255;
                length = (length << 7) | (b & 127);
            } while ((b & 128) != 0);
            if (length > tlv.length - pos) return false;
            if (tag >= 1 && tag <= 4) {
                if ((seen & (1 << tag)) != 0 || length == 0) return false;
                if (tag == 1 && (length != 1 || (tlv[pos] & 255) != messageType)) return false;
                seen |= 1 << tag;
            }
            pos += length;
        }
        return seen == 30; // message type, package, key and ID, all present and nonempty
    }
}

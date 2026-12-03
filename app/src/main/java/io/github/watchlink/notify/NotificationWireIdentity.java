package io.github.watchlink.notify;

import java.util.Arrays;

/** Only identity TLVs are retained; message bodies and complete wire payloads are never retained. */
public final class NotificationWireIdentity {
    private final byte[][] fields;
    private NotificationWireIdentity(byte[][] fields) { this.fields = fields; }

    // Health 17.0.10.330 ocp.c(Bundle,int,DeviceCommand): key/id/channel/category.
    public static NotificationWireIdentity posted(byte[] tlv) { return parse(tlv, new int[]{25, 26, 27, 18}); }
    // ocp.b(Bundle,DeviceCommand): the corresponding DELETE fields have different tags.
    public static NotificationWireIdentity deleted(byte[] tlv) { return parse(tlv, new int[]{3, 4, 5, 6}); }

    private static NotificationWireIdentity parse(byte[] tlv, int[] tags) {
        if (tlv == null || tlv.length > 8192) return null;
        byte[][] fields = new byte[tags.length][];
        for (int pos = 0; pos < tlv.length;) {
            int tag = tlv[pos++] & 255, len = 0, bytes = 0, b;
            do {
                if (pos >= tlv.length || ++bytes > 3) return null;
                b = tlv[pos++] & 255;
                len = (len << 7) | (b & 127);
            } while ((b & 128) != 0);
            if (len > tlv.length - pos) return null;
            for (int i = 0; i < tags.length; i++) if (tag == tags[i]) {
                if (fields[i] != null) return null;
                fields[i] = Arrays.copyOfRange(tlv, pos, pos + len);
            }
            pos += len;
        }
        return new NotificationWireIdentity(fields);
    }

    public String comparison(NotificationWireIdentity deletion) {
        if (deletion == null) return "MALFORMED";
        for (int i = 0; i < 2; i++) {
            if (fields[i] == null || fields[i].length == 0 || deletion.fields[i] == null || deletion.fields[i].length == 0)
                return "MISSING_ID";
        }
        for (int i = 0; i < fields.length; i++) {
            // Missing optional fields are significant too; report separately from key/ID mismatch.
            if (!Arrays.equals(fields[i], deletion.fields[i])) return i < 2 ? "IDENTITY_MISMATCH" : "OPTIONAL_MISMATCH";
        }
        return "IDENTITY_MATCH";
    }

    @Override public String toString() { return "NotificationWireIdentity"; }
}

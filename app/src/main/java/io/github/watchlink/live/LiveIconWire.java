package io.github.watchlink.live;

import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Wire format for the on-demand official card icon channel between the WatchLink UI and the
 * UMS process. Both ends share one RemotePreferences group:
 *
 * <ul>
 *   <li>request  ({@code live_icon_request_v1}): {@code {"req":"<nonce>","sid":"<serviceId>"}}</li>
 *   <li>response ({@code live_icon_response_v1}):
 *       {@code {"req":"...","sid":"...","mime":"image/webp","data":"<base64>"}} or
 *       {@code {"req":"...","sid":"...","error":"NOT_FOUND"}}</li>
 * </ul>
 *
 * Everything is length- and charset-bounded: inbound values may come from a shared preference
 * written by another process, so every field is validated before use. A response carries at most
 * {@link #MAX_BASE64_CHARS} base64 characters (binary {@link #MAX_BINARY_BYTES}); the snapshot
 * never carries binary icon data.
 */
public final class LiveIconWire {
    public static final int MAX_SID_CHARS = 160;
    public static final int MAX_REQUEST_ID_CHARS = 64;
    public static final int MAX_REQUEST_CHARS = 512;
    public static final int MAX_RESPONSE_CHARS = 12 * 1024;
    /** Cap on the base64 payload itself, per the planned 8 KB icon limit. */
    public static final int MAX_BASE64_CHARS = 8 * 1024;
    /** Decoded binary cap: 6 KB raw => at most 8192 base64 characters. */
    public static final int MAX_BINARY_BYTES = 6 * 1024;

    public static final String MIME_PNG = "image/png";
    public static final String MIME_WEBP = "image/webp";
    public static final String MIME_JPEG = "image/jpeg";

    public static final String ERROR_BAD_REQUEST = "BAD_REQUEST";
    public static final String ERROR_NOT_FOUND = "NOT_FOUND";
    public static final String ERROR_UNSUPPORTED = "UNSUPPORTED";
    public static final String ERROR_TOO_LARGE = "TOO_LARGE";
    public static final String ERROR_READ_FAILED = "READ_FAILED";
    public static final String ERROR_INVALID_RESPONSE = "INVALID_RESPONSE";
    private static final Set<String> ERRORS = Set.of(
            ERROR_BAD_REQUEST, ERROR_NOT_FOUND, ERROR_UNSUPPORTED, ERROR_TOO_LARGE,
            ERROR_READ_FAILED, ERROR_INVALID_RESPONSE);

    public record Request(String req, String sid) {}

    /** {@code ok} responses carry mime + base64 data; failures carry a bounded error code. */
    public record Response(boolean ok, String req, String sid, String mime, String data, String error) {}

    private LiveIconWire() {}

    // ------------------------------------------------------------------ validation

    public static boolean validSid(String sid) {
        if (sid == null || sid.isEmpty() || sid.length() > MAX_SID_CHARS) return false;
        for (int i = 0; i < sid.length(); i++) {
            char c = sid.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == ':' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    public static boolean validRequestId(String req) {
        if (req == null || req.isEmpty() || req.length() > MAX_REQUEST_ID_CHARS) return false;
        for (int i = 0; i < req.length(); i++) {
            char c = req.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    public static boolean allowedMime(String mime) {
        return MIME_PNG.equals(mime) || MIME_WEBP.equals(mime) || MIME_JPEG.equals(mime);
    }

    public static boolean isBase64(String text) {
        if (text == null || text.isEmpty() || text.length() > MAX_BASE64_CHARS || text.length() % 4 != 0) {
            return false;
        }
        int padding = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '=') {
                padding++;
                if (i < text.length() - 2) return false;
                continue;
            }
            if (padding > 0) return false;
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '+' || c == '/';
            if (!ok) return false;
        }
        return padding <= 2;
    }

    /** Recognizes only raster formats the UI can decode; SVG and unknown bytes return "". */
    public static String sniffMime(byte[] data) {
        if (data == null) return "";
        if (data.length >= 8
                && (data[0] & 0xFF) == 0x89 && data[1] == 0x50 && data[2] == 0x4E && data[3] == 0x47
                && data[4] == 0x0D && data[5] == 0x0A && data[6] == 0x1A && data[7] == 0x0A) {
            return MIME_PNG;
        }
        if (data.length >= 3 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8
                && (data[2] & 0xFF) == 0xFF) {
            return MIME_JPEG;
        }
        if (data.length >= 12
                && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return MIME_WEBP;
        }
        return "";
    }

    // ------------------------------------------------------------------ request

    public static String encodeRequest(String req, String sid) {
        if (!validRequestId(req) || !validSid(sid)) return null;
        StringBuilder out = new StringBuilder(64);
        out.append("{\"req\":");
        SimpleJson.appendQuoted(out, req);
        out.append(",\"sid\":");
        SimpleJson.appendQuoted(out, sid);
        out.append('}');
        return out.length() <= MAX_REQUEST_CHARS ? out.toString() : null;
    }

    public static Request decodeRequest(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_REQUEST_CHARS) return null;
        Map<String, Object> root;
        try {
            root = SimpleJson.parseObject(raw, MAX_REQUEST_CHARS, 8);
        } catch (RuntimeException malformed) {
            return null;
        }
        if (root == null) return null;
        String req = root.get("req") instanceof String s ? s : null;
        String sid = root.get("sid") instanceof String s ? s : null;
        if (!validRequestId(req) || !validSid(sid)) return null;
        return new Request(req, sid);
    }

    // ------------------------------------------------------------------ response

    public static String encodeSuccess(String req, String sid, String mime, String base64) {
        if (!validRequestId(req) || !validSid(sid) || !allowedMime(mime) || !isBase64(base64)) return null;
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        if (decoded.length == 0 || decoded.length > MAX_BINARY_BYTES) return null;
        if (!mime.equals(sniffMime(decoded))) return null;
        StringBuilder out = new StringBuilder(base64.length() + 96);
        out.append("{\"req\":");
        SimpleJson.appendQuoted(out, req);
        out.append(",\"sid\":");
        SimpleJson.appendQuoted(out, sid);
        out.append(",\"mime\":");
        SimpleJson.appendQuoted(out, mime);
        out.append(",\"data\":");
        SimpleJson.appendQuoted(out, base64);
        out.append('}');
        return out.length() <= MAX_RESPONSE_CHARS ? out.toString() : null;
    }

    public static String encodeError(String req, String sid, String error) {
        String code = normalizeError(error);
        if (!(req == null || req.isEmpty() || validRequestId(req))) return null;
        if (!(sid == null || sid.isEmpty() || validSid(sid))) return null;
        StringBuilder out = new StringBuilder(96);
        out.append("{\"req\":");
        SimpleJson.appendQuoted(out, req == null ? "" : req);
        out.append(",\"sid\":");
        SimpleJson.appendQuoted(out, sid == null ? "" : sid);
        out.append(",\"error\":");
        SimpleJson.appendQuoted(out, code);
        out.append('}');
        return out.toString();
    }

    /**
     * Decodes a response written to the shared preference. Returns null only when the frame
     * itself is untrustworthy (malformed JSON or invalid request/source ids); otherwise a
     * well-formed error or invalid payload is reported as an unsuccessful response.
     */
    public static Response decodeResponse(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_RESPONSE_CHARS) return null;
        Map<String, Object> root;
        try {
            root = SimpleJson.parseObject(raw, MAX_RESPONSE_CHARS, 8);
        } catch (RuntimeException malformed) {
            return null;
        }
        if (root == null) return null;
        String req = root.get("req") instanceof String s ? s : null;
        String sid = root.get("sid") instanceof String s ? s : null;
        if (!validRequestId(req) || !validSid(sid)) return null;
        Object rawError = root.get("error");
        if (rawError instanceof String text) {
            return new Response(false, req, sid, "", "", normalizeError(text));
        }
        String mime = root.get("mime") instanceof String s ? s : "";
        String data = root.get("data") instanceof String s ? s : "";
        if (!allowedMime(mime) || !isBase64(data)) {
            return new Response(false, req, sid, "", "", ERROR_INVALID_RESPONSE);
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(data);
        } catch (IllegalArgumentException invalid) {
            return new Response(false, req, sid, "", "", ERROR_INVALID_RESPONSE);
        }
        if (decoded.length == 0 || decoded.length > MAX_BINARY_BYTES || !mime.equals(sniffMime(decoded))) {
            return new Response(false, req, sid, "", "", ERROR_INVALID_RESPONSE);
        }
        return new Response(true, req, sid, mime, data, "");
    }

    private static String normalizeError(String error) {
        String code = error == null ? "" : error.trim().toUpperCase(Locale.ROOT);
        return ERRORS.contains(code) ? code : ERROR_BAD_REQUEST;
    }
}

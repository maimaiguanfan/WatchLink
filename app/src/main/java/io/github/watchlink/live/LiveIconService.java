package io.github.watchlink.live;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * UMS-side handler for one on-demand official-icon request. Runs on the bridge worker thread:
 * looks up the scanned card's icon reference, re-opens that same {@code store/*.upk} package,
 * reads the single referenced entry through an allow-listed path, and replies with a bounded
 * base64 payload (at most {@link LiveIconWire#MAX_BINARY_BYTES} bytes, 8 KB base64).
 *
 * <p>No root, no arbitrary paths: only the package file named by the scan and an entry under
 * {@code assets/images/} produced by {@link UpkArchive} are ever opened. Raster icons larger
 * than the limit go through a {@link Downscaler} (Android bitmap downscaling in production).
 * Vector-only or unrecognised entries answer {@link LiveIconWire#ERROR_UNSUPPORTED} so the UI
 * falls back to its local vector icon.</p>
 */
public final class LiveIconService {
    public static final int MAX_SOURCE_BYTES = 256 * 1024;
    private static final int MAX_UPK_BYTES = 8 * 1024 * 1024;
    private static final Pattern UPK_NAME = Pattern.compile("[A-Za-z0-9._-]{1,128}\\.upk");

    /** Converts an oversized raster icon into a bounded raster payload. */
    public interface Downscaler {
        Scaled scale(byte[] source, int maxBytes);
    }

    /** A resized icon and its sniffed MIME type. */
    public record Scaled(byte[] bytes, String mime) {}

    /** Pure-logic entry point: returns the response frame, or null when the request is unusable. */
    public String handle(String requestJson, UpkScanner.Catalog catalog, File storeDir, Downscaler downscaler) {
        LiveIconWire.Request request = LiveIconWire.decodeRequest(requestJson);
        if (request == null) return LiveIconWire.encodeError("", "", LiveIconWire.ERROR_BAD_REQUEST);
        UpkArchive.IconRef ref = catalog == null ? null : catalog.icons().get(request.sid());
        if (ref == null) return error(request, LiveIconWire.ERROR_NOT_FOUND);
        byte[] entry = readEntry(storeDir, ref);
        if (entry == null) return error(request, LiveIconWire.ERROR_READ_FAILED);
        String sourceMime = LiveIconWire.sniffMime(entry);
        if (sourceMime.isEmpty()) return error(request, LiveIconWire.ERROR_UNSUPPORTED);
        byte[] payload = entry;
        String mime = sourceMime;
        if (payload.length > LiveIconWire.MAX_BINARY_BYTES) {
            if (downscaler == null) return error(request, LiveIconWire.ERROR_TOO_LARGE);
            Scaled scaled;
            try {
                scaled = downscaler.scale(entry, LiveIconWire.MAX_BINARY_BYTES);
            } catch (RuntimeException | OutOfMemoryError failure) {
                return error(request, LiveIconWire.ERROR_TOO_LARGE);
            }
            if (scaled == null || scaled.bytes() == null || scaled.bytes().length == 0
                    || scaled.bytes().length > LiveIconWire.MAX_BINARY_BYTES) {
                return error(request, LiveIconWire.ERROR_TOO_LARGE);
            }
            String scaledMime = LiveIconWire.sniffMime(scaled.bytes());
            if (scaledMime.isEmpty() || !scaledMime.equals(scaled.mime())) {
                return error(request, LiveIconWire.ERROR_TOO_LARGE);
            }
            payload = scaled.bytes();
            mime = scaledMime;
        }
        String base64 = Base64.getEncoder().encodeToString(payload);
        if (base64.length() > LiveIconWire.MAX_BASE64_CHARS) return error(request, LiveIconWire.ERROR_TOO_LARGE);
        String response = LiveIconWire.encodeSuccess(request.req(), request.sid(), mime, base64);
        return response != null ? response : error(request, LiveIconWire.ERROR_TOO_LARGE);
    }

    private static String error(LiveIconWire.Request request, String code) {
        return LiveIconWire.encodeError(request.req(), request.sid(), code);
    }

    /**
     * Reads the referenced image entry from the named package in {@code storeDir}. Every path
     * component is validated independently of the scan so a corrupt catalog cannot escape the
     * store or read other files.
     */
    static byte[] readEntry(File storeDir, UpkArchive.IconRef ref) {
        if (storeDir == null || ref == null) return null;
        String upkName = ref.upkName();
        String entryName = ref.entryName();
        if (upkName == null || !UPK_NAME.matcher(upkName).matches() || upkName.contains("..")) return null;
        if (entryName == null || entryName.isEmpty() || entryName.length() > 256
                || entryName.startsWith("/") || entryName.contains("\\") || entryName.contains("..")
                || !entryName.startsWith("assets/images/")) {
            return null;
        }
        File file = new File(storeDir, upkName);
        if (!file.isFile() || file.length() <= 0 || file.length() > MAX_UPK_BYTES) return null;
        try (ZipFile zip = new ZipFile(file)) {
            ZipEntry entry = zip.getEntry(entryName);
            if (entry == null || entry.isDirectory()) return null;
            try (InputStream in = zip.getInputStream(entry)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(Math.max(entry.getSize(), 0), 8192));
                byte[] buffer = new byte[8192];
                int total = 0;
                int n;
                while ((n = in.read(buffer)) > 0) {
                    total += n;
                    if (total > MAX_SOURCE_BYTES) return null;
                    out.write(buffer, 0, n);
                }
                return out.toByteArray();
            }
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }
}

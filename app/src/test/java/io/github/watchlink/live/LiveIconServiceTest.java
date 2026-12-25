package io.github.watchlink.live;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class LiveIconServiceTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final LiveIconService service = new LiveIconService();

    private static byte[] png(int payload) {
        byte[] out = new byte[8 + payload];
        out[0] = (byte) 0x89; out[1] = 'P'; out[2] = 'N'; out[3] = 'G';
        out[4] = 0x0D; out[5] = 0x0A; out[6] = 0x1A; out[7] = 0x0A;
        for (int i = 0; i < payload; i++) out[8 + i] = (byte) (i * 31 + 7);
        return out;
    }

    private static byte[] webp(int payload) {
        byte[] out = new byte[12 + payload];
        out[0] = 'R'; out[1] = 'I'; out[2] = 'F'; out[3] = 'F';
        out[4] = 1; out[5] = 2; out[6] = 3; out[7] = 4;
        out[8] = 'W'; out[9] = 'E'; out[10] = 'B'; out[11] = 'P';
        for (int i = 0; i < payload; i++) out[12 + i] = (byte) (i * 17 + 3);
        return out;
    }

    private static UpkScanner.Catalog catalog(String sid, String upkName, String entry) {
        return new UpkScanner.Catalog(Map.of(), Map.of(),
                Map.of(sid, new UpkArchive.IconRef(upkName, entry)));
    }

    private static void writeUpk(File store, String name, String serviceId, String entryName, byte[] entry)
            throws Exception {
        if (!store.isDirectory() && !store.mkdirs()) throw new IllegalStateException("store dir");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("config.json"));
            zip.write(("{\"identifier\":{\"id\":\"" + serviceId + "\",\"name\":\"演示卡\"},"
                    + "\"intent\":{\"domain\":\"takeout\"}}").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            if (entryName != null) {
                zip.putNextEntry(new ZipEntry(entryName));
                zip.write(entry);
                zip.closeEntry();
            }
        }
        Files.write(new File(store, name).toPath(), bytes.toByteArray());
    }

    private static LiveIconService.Downscaler unused() {
        return (source, maxBytes) -> {
            throw new AssertionError("downscaler must not run for a bounded raster");
        };
    }

    @Test public void servesSmallRasterIconDirectlyWithBase64() throws Exception {
        File store = temp.newFolder("store-small");
        byte[] icon = png(200);
        writeUpk(store, "card.upk", "100", "assets/images/logo.png", icon);
        String response = service.handle(LiveIconWire.encodeRequest("r1", "100"),
                catalog("100", "card.upk", "assets/images/logo.png"), store, unused());
        LiveIconWire.Response decoded = LiveIconWire.decodeResponse(response);
        assertNotNull(decoded);
        assertTrue(decoded.ok());
        assertEquals("r1", decoded.req());
        assertEquals(LiveIconWire.MIME_PNG, decoded.mime());
        assertArrayEquals(icon, Base64.getDecoder().decode(decoded.data()));
    }

    @Test public void oversizedIconIsDownscaledIntoABoundedWebp() throws Exception {
        File store = temp.newFolder("store-scaled");
        byte[] big = png(7_000);
        assertTrue(big.length > LiveIconWire.MAX_BINARY_BYTES);
        byte[] scaled = webp(1_200);
        int[] seen = {0, 0};
        LiveIconService.Downscaler downscaler = (source, maxBytes) -> {
            seen[0] = source.length;
            seen[1] = maxBytes;
            return new LiveIconService.Scaled(scaled, LiveIconWire.MIME_WEBP);
        };
        writeUpk(store, "big.upk", "200", "assets/images/app_icon.png", big);
        String response = service.handle(LiveIconWire.encodeRequest("r2", "200"),
                catalog("200", "big.upk", "assets/images/app_icon.png"), store, downscaler);
        LiveIconWire.Response decoded = LiveIconWire.decodeResponse(response);
        assertEquals(big.length, seen[0]);
        assertEquals(LiveIconWire.MAX_BINARY_BYTES, seen[1]);
        assertTrue(decoded.ok());
        assertEquals(LiveIconWire.MIME_WEBP, decoded.mime());
        assertArrayEquals(scaled, Base64.getDecoder().decode(decoded.data()));
    }

    @Test public void failedOrInvalidDownscaleAnswersTooLarge() throws Exception {
        File store = temp.newFolder("store-bad-scale");
        byte[] big = png(6_300);
        writeUpk(store, "big.upk", "300", "assets/images/logo.png", big);
        UpkScanner.Catalog catalog = catalog("300", "big.upk", "assets/images/logo.png");
        String request = LiveIconWire.encodeRequest("r3", "300");
        List<LiveIconService.Downscaler> scalers = Arrays.asList(
                null,
                (source, max) -> {
                    throw new IllegalStateException("decoder failure");
                },
                (source, max) -> null,
                (source, max) -> new LiveIconService.Scaled(null, LiveIconWire.MIME_WEBP),
                (source, max) -> new LiveIconService.Scaled(new byte[0], LiveIconWire.MIME_WEBP),
                (source, max) -> new LiveIconService.Scaled(png(7_000), LiveIconWire.MIME_PNG),
                (source, max) -> new LiveIconService.Scaled(webp(100), LiveIconWire.MIME_PNG),
                (source, max) -> new LiveIconService.Scaled(webp(100), "image/svg+xml"));
        for (LiveIconService.Downscaler scaler : scalers) {
            LiveIconWire.Response decoded = LiveIconWire.decodeResponse(
                    service.handle(request, catalog, store, scaler));
            assertNotNull(decoded);
            assertFalse("expected failure", decoded.ok());
            assertEquals(LiveIconWire.ERROR_TOO_LARGE, decoded.error());
        }
        // Valid scaler output is accepted (kept as a control for the loop above).
        LiveIconWire.Response ok = LiveIconWire.decodeResponse(service.handle(request, catalog, store,
                (source, max) -> new LiveIconService.Scaled(webp(100), LiveIconWire.MIME_WEBP)));
        assertTrue(ok.ok());
        assertEquals(LiveIconWire.MIME_WEBP, ok.mime());
    }

    @Test public void missingOrUnsupportedInputsMapToStableErrors() throws Exception {
        File store = temp.newFolder("store-errors");
        writeUpk(store, "svg.upk", "400", "assets/images/logo.svg",
                "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".getBytes(StandardCharsets.UTF_8));
        writeUpk(store, "no-entry.upk", "401", null, null);
        writeUpk(store, "huge.upk", "402", "assets/images/huge.png", png(LiveIconService.MAX_SOURCE_BYTES + 16));

        assertError(LiveIconWire.ERROR_UNSUPPORTED, service.handle(
                LiveIconWire.encodeRequest("r", "400"),
                catalog("400", "svg.upk", "assets/images/logo.svg"), store, unused()));
        assertError(LiveIconWire.ERROR_NOT_FOUND, service.handle(
                LiveIconWire.encodeRequest("r", "999"),
                catalog("400", "svg.upk", "assets/images/logo.svg"), store, unused()));
        assertError(LiveIconWire.ERROR_READ_FAILED, service.handle(
                LiveIconWire.encodeRequest("r", "401"),
                catalog("401", "no-entry.upk", "assets/images/missing.png"), store, unused()));
        assertError(LiveIconWire.ERROR_READ_FAILED, service.handle(
                LiveIconWire.encodeRequest("r", "402"),
                catalog("402", "huge.upk", "assets/images/huge.png"), store, unused()));
        assertError(LiveIconWire.ERROR_READ_FAILED, service.handle(
                LiveIconWire.encodeRequest("r", "403"),
                catalog("403", "missing.upk", "assets/images/logo.png"), store, unused()));
        assertError(LiveIconWire.ERROR_READ_FAILED, service.handle(
                LiveIconWire.encodeRequest("r", "404"),
                catalog("404", "../outside.upk", "assets/images/logo.png"), store, unused()));
        assertError(LiveIconWire.ERROR_READ_FAILED, service.handle(
                LiveIconWire.encodeRequest("r", "405"),
                catalog("405", "svg.upk", "assets/images/../../config.json"), store, unused()));
        assertError(LiveIconWire.ERROR_READ_FAILED, service.handle(
                LiveIconWire.encodeRequest("r", "406"),
                catalog("406", "svg.upk", "pages/index.json"), store, unused()));

        // Requests with an unusable frame yield a bounded BAD_REQUEST error frame.
        String bad = service.handle("{not json", catalog("400", "svg.upk", "assets/images/logo.svg"),
                store, unused());
        assertNotNull(bad);
        assertTrue(bad.contains("\"error\":\"BAD_REQUEST\""));
        assertTrue(bad.length() <= LiveIconWire.MAX_RESPONSE_CHARS);
    }

    @Test public void readEntryRejectsUnsafePathsBeforeOpeningFiles() throws Exception {
        File store = temp.newFolder("store-paths");
        writeUpk(store, "ok.upk", "500", "assets/images/logo.png", png(20));
        assertNull(LiveIconService.readEntry(store, null));
        assertNull(LiveIconService.readEntry(null, new UpkArchive.IconRef("ok.upk", "assets/images/logo.png")));
        assertNull(LiveIconService.readEntry(store, new UpkArchive.IconRef("ok.txt", "assets/images/logo.png")));
        assertNull(LiveIconService.readEntry(store, new UpkArchive.IconRef("sub/ok.upk", "assets/images/logo.png")));
        assertNull(LiveIconService.readEntry(store, new UpkArchive.IconRef("ok.upk", "/assets/images/logo.png")));
        assertNull(LiveIconService.readEntry(store, new UpkArchive.IconRef("ok.upk", "assets\\images\\logo.png")));
        assertNull(LiveIconService.readEntry(store, new UpkArchive.IconRef("ok.upk", "assets/images/../logo.png")));
        assertNotNull(LiveIconService.readEntry(store, new UpkArchive.IconRef("ok.upk", "assets/images/logo.png")));
    }

    private static void assertError(String expected, String raw) {
        assertNotNull(raw);
        LiveIconWire.Response decoded = LiveIconWire.decodeResponse(raw);
        assertNotNull(decoded);
        assertFalse(decoded.ok());
        assertEquals(expected, decoded.error());
        assertTrue(raw.length() <= LiveIconWire.MAX_RESPONSE_CHARS);
    }
}

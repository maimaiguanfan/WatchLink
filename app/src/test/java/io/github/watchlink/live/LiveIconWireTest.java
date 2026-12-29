package io.github.watchlink.live;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.Test;
import static org.junit.Assert.*;

public class LiveIconWireTest {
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

    private static byte[] jpeg(int payload) {
        byte[] out = new byte[3 + payload];
        out[0] = (byte) 0xFF; out[1] = (byte) 0xD8; out[2] = (byte) 0xFF;
        for (int i = 0; i < payload; i++) out[3 + i] = (byte) (i * 13 + 5);
        return out;
    }

    private static String b64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    @Test public void requestRoundTripAndValidation() {
        String raw = LiveIconWire.encodeRequest("req-1", "536878737");
        assertNotNull(raw);
        LiveIconWire.Request request = LiveIconWire.decodeRequest(raw);
        assertEquals(new LiveIconWire.Request("req-1", "536878737"), request);

        // Sid characters include '.', '_', ':' and '-' (ums keys), but whitespace/control are rejected.
        assertNotNull(LiveIconWire.encodeRequest("r-2_3", "card.sid:demo-1"));
        assertNull(LiveIconWire.encodeRequest("", "536878737"));
        assertNull(LiveIconWire.encodeRequest("bad req", "536878737"));
        assertNull(LiveIconWire.encodeRequest("req", "bad sid"));
        assertNull(LiveIconWire.encodeRequest("req", "x".repeat(LiveIconWire.MAX_SID_CHARS + 1)));
        assertNull(LiveIconWire.encodeRequest("r".repeat(LiveIconWire.MAX_REQUEST_ID_CHARS + 1), "sid"));

        assertNull(LiveIconWire.decodeRequest(null));
        assertNull(LiveIconWire.decodeRequest(""));
        assertNull(LiveIconWire.decodeRequest("{not json"));
        assertNull(LiveIconWire.decodeRequest("{\"req\":\"req-1\"}"));
        assertNull(LiveIconWire.decodeRequest("{\"req\":\"req 1\",\"sid\":\"1\"}"));
        assertNull(LiveIconWire.decodeRequest("{\"req\":\"r1\",\"sid\":\"" + "x".repeat(200) + "\"}"));
        assertNull(LiveIconWire.decodeRequest("x".repeat(LiveIconWire.MAX_REQUEST_CHARS + 1)));
        assertEquals(new LiveIconWire.Request("r1", "a"), LiveIconWire.decodeRequest("{\"req\":\"r1\",\"sid\":\"a\"}"));
    }

    @Test public void successRoundTripAndSizeBounds() {
        String raw = LiveIconWire.encodeSuccess("r1", "sid", LiveIconWire.MIME_PNG, b64(png(100)));
        LiveIconWire.Response response = LiveIconWire.decodeResponse(raw);
        assertNotNull(response);
        assertTrue(response.ok());
        assertEquals("r1", response.req());
        assertEquals("sid", response.sid());
        assertEquals(LiveIconWire.MIME_PNG, response.mime());
        assertArrayEquals(png(100), Base64.getDecoder().decode(response.data()));
        assertEquals("", response.error());

        assertEquals(8 * 1024, LiveIconWire.MAX_BASE64_CHARS);
        assertEquals(6 * 1024, LiveIconWire.MAX_BINARY_BYTES);
        // Exactly at the binary cap: 6144 bytes -> 8192 base64 characters, accepted.
        byte[] max = png(LiveIconWire.MAX_BINARY_BYTES - 8);
        assertEquals(LiveIconWire.MAX_BINARY_BYTES, max.length);
        String maxBase64 = b64(max);
        assertEquals(LiveIconWire.MAX_BASE64_CHARS, maxBase64.length());
        String maxRaw = LiveIconWire.encodeSuccess("r1", "sid", LiveIconWire.MIME_PNG, maxBase64);
        assertNotNull(maxRaw);
        assertTrue(maxRaw.length() <= LiveIconWire.MAX_RESPONSE_CHARS);
        assertTrue(LiveIconWire.decodeResponse(maxRaw).ok());

        // One byte over the cap is rejected, as are a MIME mismatch, unknown mime and bad base64.
        byte[] over = png(LiveIconWire.MAX_BINARY_BYTES - 7);
        String overBase64 = b64(over);
        assertTrue(overBase64.length() > LiveIconWire.MAX_BASE64_CHARS);
        assertNull(LiveIconWire.encodeSuccess("r1", "sid", LiveIconWire.MIME_PNG, overBase64));
        assertNull(LiveIconWire.encodeSuccess("r1", "sid", LiveIconWire.MIME_WEBP, b64(png(100))));
        assertNull(LiveIconWire.encodeSuccess("r1", "sid", "image/svg+xml", b64(png(100))));
        assertNull(LiveIconWire.encodeSuccess("r1", "sid", LiveIconWire.MIME_PNG, "not base64!!"));
        assertNull(LiveIconWire.encodeSuccess("", "sid", LiveIconWire.MIME_PNG, b64(png(100))));
        assertNull(LiveIconWire.encodeSuccess("r1", "sid", LiveIconWire.MIME_PNG, b64(webp(100))));
    }

    @Test public void sniffsOnlySupportedRasterFormats() {
        assertEquals(LiveIconWire.MIME_PNG, LiveIconWire.sniffMime(png(4)));
        assertEquals(LiveIconWire.MIME_WEBP, LiveIconWire.sniffMime(webp(4)));
        assertEquals(LiveIconWire.MIME_JPEG, LiveIconWire.sniffMime(jpeg(4)));
        assertEquals("", LiveIconWire.sniffMime("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8)));
        assertEquals("", LiveIconWire.sniffMime(new byte[]{1, 2, 3}));
        assertEquals("", LiveIconWire.sniffMime(new byte[0]));
        assertEquals("", LiveIconWire.sniffMime(null));
    }

    @Test public void errorFramesRoundTripAndMalformedResponsesAreRejected() {
        String raw = LiveIconWire.encodeError("r1", "sid", LiveIconWire.ERROR_NOT_FOUND);
        LiveIconWire.Response response = LiveIconWire.decodeResponse(raw);
        assertNotNull(response);
        assertFalse(response.ok());
        assertEquals("r1", response.req());
        assertEquals("sid", response.sid());
        assertEquals(LiveIconWire.ERROR_NOT_FOUND, response.error());
        assertEquals("", response.data());
        // Unknown error codes never leak into the UI as arbitrary text.
        String unknown = "{\"req\":\"r1\",\"sid\":\"sid\",\"error\":\"<script>\"}";
        assertEquals(LiveIconWire.ERROR_BAD_REQUEST, LiveIconWire.decodeResponse(unknown).error());
        assertNull(LiveIconWire.encodeError("bad req", "sid", LiveIconWire.ERROR_NOT_FOUND));
        assertNull(LiveIconWire.encodeError("r1", "bad sid", LiveIconWire.ERROR_NOT_FOUND));

        // Structurally invalid frames yield null so the UI ignores them rather than marking failure.
        assertNull(LiveIconWire.decodeResponse(null));
        assertNull(LiveIconWire.decodeResponse(""));
        assertNull(LiveIconWire.decodeResponse("{"));
        assertNull(LiveIconWire.decodeResponse("{\"req\":\"bad req\",\"sid\":\"sid\",\"error\":\"NOT_FOUND\"}"));
        assertNull(LiveIconWire.decodeResponse("x".repeat(LiveIconWire.MAX_RESPONSE_CHARS + 1)));

        // A well-addressed response with a bogus payload is reported as an unsuccessful response.
        String wrongMagic = "{\"req\":\"r1\",\"sid\":\"sid\",\"mime\":\"image/png\",\"data\":\""
                + b64("hello".getBytes(StandardCharsets.UTF_8)) + "\"}";
        LiveIconWire.Response invalid = LiveIconWire.decodeResponse(wrongMagic);
        assertNotNull(invalid);
        assertFalse(invalid.ok());
        assertEquals(LiveIconWire.ERROR_INVALID_RESPONSE, invalid.error());

        String badBase64 = "{\"req\":\"r1\",\"sid\":\"sid\",\"mime\":\"image/png\",\"data\":\"???\"}";
        assertEquals(LiveIconWire.ERROR_INVALID_RESPONSE, LiveIconWire.decodeResponse(badBase64).error());

        String oversized = "{\"req\":\"r1\",\"sid\":\"sid\",\"mime\":\"image/png\",\"data\":\""
                + b64(png(LiveIconWire.MAX_BINARY_BYTES)) + "\"}";
        assertEquals(LiveIconWire.ERROR_INVALID_RESPONSE, LiveIconWire.decodeResponse(oversized).error());
    }

    @Test public void base64ValidationRejectsNonCanonicalText() {
        assertTrue(LiveIconWire.isBase64("QUJD"));
        assertTrue(LiveIconWire.isBase64("QQ=="));
        assertFalse(LiveIconWire.isBase64(""));
        assertFalse(LiveIconWire.isBase64(null));
        assertFalse(LiveIconWire.isBase64("QQ="));
        assertFalse(LiveIconWire.isBase64("Q==="));
        assertFalse(LiveIconWire.isBase64("=ABC"));
        assertFalse(LiveIconWire.isBase64("QU JD"));
        assertFalse(LiveIconWire.isBase64("QUJD\n"));
        assertFalse(LiveIconWire.isBase64("x".repeat(LiveIconWire.MAX_BASE64_CHARS + 4)));
    }
}

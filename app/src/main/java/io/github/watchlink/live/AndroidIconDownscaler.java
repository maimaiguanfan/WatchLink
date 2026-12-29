package io.github.watchlink.live;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import java.io.ByteArrayOutputStream;

/**
 * Android bitmap downscaler for the UMS process: decodes an oversized raster icon, tries
 * progressively smaller sizes and WebP qualities until the payload fits the byte budget.
 * Only touches Android's in-process bitmap APIs; no Context, files or framework hooks.
 *
 * <p>Decoding is bounded in two passes: bounds are inspected first and implausible or
 * decompression-bomb dimensions are rejected, then the bitmap is decoded with a power-of-two
 * {@code inSampleSize} so the in-memory bitmap stays small before the resize loop runs.</p>
 */
public final class AndroidIconDownscaler implements LiveIconService.Downscaler {
    private static final int[] SIZES = {96, 80, 64, 56, 48, 40, 32, 24};
    private static final int[] QUALITIES = {85, 72, 60};
    static final int MAX_SOURCE_DIMENSION = 4096;
    static final long MAX_SOURCE_PIXELS = 16L * 1024 * 1024;
    /** Decoded longest edge is kept in [MIN_DECODE_EDGE, 2 * MIN_DECODE_EDGE) before scaling. */
    static final int MIN_DECODE_EDGE = 128;

    static boolean acceptableBounds(int width, int height) {
        return width > 0 && height > 0
                && width <= MAX_SOURCE_DIMENSION && height <= MAX_SOURCE_DIMENSION
                && (long) width * height <= MAX_SOURCE_PIXELS;
    }

    /** Largest power-of-two sample that keeps the decoded edge at least {@link #MIN_DECODE_EDGE}. */
    static int sampleSizeFor(int width, int height) {
        int maxEdge = Math.max(width, height);
        int sample = 1;
        while (maxEdge / (sample * 2) >= MIN_DECODE_EDGE) sample *= 2;
        return sample;
    }

    /** Even a small compressed icon may expand into a very large bitmap in the settings UI. */
    public static Bitmap decodeBounded(byte[] source) {
        if (source == null || source.length == 0 || source.length > LiveIconService.MAX_SOURCE_BYTES) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(source, 0, source.length, bounds);
            if (!acceptableBounds(bounds.outWidth, bounds.outHeight)) return null;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight);
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeByteArray(source, 0, source.length, options);
        } catch (RuntimeException | OutOfMemoryError failure) {
            return null;
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public LiveIconService.Scaled scale(byte[] source, int maxBytes) {
        if (maxBytes <= 0) return null;
        Bitmap decoded = decodeBounded(source);
        if (decoded == null) return null;
        try {
            int width = decoded.getWidth();
            int height = decoded.getHeight();
            if (width <= 0 || height <= 0) return null;
            for (int size : SIZES) {
                float factor = Math.min(1f, (float) size / Math.max(width, height));
                int targetW = Math.max(1, Math.round(width * factor));
                int targetH = Math.max(1, Math.round(height * factor));
                Bitmap scaled = targetW == width && targetH == height
                        ? decoded : Bitmap.createScaledBitmap(decoded, targetW, targetH, true);
                try {
                    for (int quality : QUALITIES) {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        boolean compressed;
                        try {
                            compressed = Build.VERSION.SDK_INT >= 30
                                    ? scaled.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, out)
                                    : scaled.compress(Bitmap.CompressFormat.WEBP, quality, out);
                        } catch (RuntimeException | OutOfMemoryError failure) {
                            compressed = false;
                        }
                        if (compressed && out.size() > 0 && out.size() <= maxBytes) {
                            return new LiveIconService.Scaled(out.toByteArray(), LiveIconWire.MIME_WEBP);
                        }
                    }
                } finally {
                    if (scaled != decoded) scaled.recycle();
                }
            }
            return null;
        } finally {
            decoded.recycle();
        }
    }
}

package io.github.watchlink.live;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import java.io.ByteArrayOutputStream;

/**
 * Android bitmap downscaler for the UMS process: decodes an oversized raster icon, tries
 * progressively smaller sizes and WebP qualities until the payload fits the byte budget.
 * Only touches Android's in-process bitmap APIs; no Context, files or framework hooks.
 */
public final class AndroidIconDownscaler implements LiveIconService.Downscaler {
    private static final int[] SIZES = {96, 80, 64, 56, 48, 40, 32, 24};
    private static final int[] QUALITIES = {85, 72, 60};

    @Override
    @SuppressWarnings("deprecation")
    public LiveIconService.Scaled scale(byte[] source, int maxBytes) {
        if (source == null || source.length == 0 || maxBytes <= 0) return null;
        Bitmap decoded;
        try {
            decoded = BitmapFactory.decodeByteArray(source, 0, source.length);
        } catch (RuntimeException | OutOfMemoryError failure) {
            return null;
        }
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

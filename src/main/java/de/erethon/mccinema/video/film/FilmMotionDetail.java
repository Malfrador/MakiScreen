package de.erethon.mccinema.video.film;

/** Candidate for a 4x4 motion block with a shared offset and 3-bit pixel corrections. */
final class FilmMotionDetail {
    private FilmMotionDetail() {}

    // Bits 0..7: signed DC plus 128; 8..9: correction scale; 10..57: 16 corrections.
    static long fit(int[] current, int[] previous, int stride, int height,
                    int x, int y, int dx, int dy, int tolerance) {
        if (x + dx < 0 || x + dx + 4 > stride || y + dy < 0 || y + dy + 4 > height) return -1;
        int minRed = 255, maxRed = 0, minGreen = 255, maxGreen = 0, minBlue = 255, maxBlue = 0;
        int sum = 0;
        for (int iy = 0; iy < 4; iy++) {
            for (int ix = 0; ix < 4; ix++) {
                int a = current[(y + iy) * stride + x + ix];
                int b = previous[(y + iy + dy) * stride + x + ix + dx];
                int red = a >>> 16 & 255, green = a >>> 8 & 255, blue = a & 255;
                minRed = Math.min(minRed, red);
                maxRed = Math.max(maxRed, red);
                minGreen = Math.min(minGreen, green);
                maxGreen = Math.max(maxGreen, green);
                minBlue = Math.min(minBlue, blue);
                maxBlue = Math.max(maxBlue, blue);
                sum += red - (b >>> 16 & 255) + green - (b >>> 8 & 255) + blue - (b & 255);
            }
        }
        int range = Math.max(maxRed - minRed, Math.max(maxGreen - minGreen, maxBlue - minBlue));
        int allowed = range <= 20 ? Math.min(tolerance, 4)
            : range <= 40 ? Math.min(tolerance, 8) : tolerance;
        int dc = Math.max(-128, Math.min(127, Math.round(sum / 48.0f)));
        if (dc < -32 || dc > 31) return -1;
        for (int scaleIndex = 0; scaleIndex < 4; scaleIndex++) {
            int scale = 1 << scaleIndex;
            long packed = (dc + 128L) | ((long) scaleIndex << 8);
            boolean fits = true;
            for (int iy = 0; iy < 4 && fits; iy++) {
                for (int ix = 0; ix < 4; ix++) {
                    int a = current[(y + iy) * stride + x + ix];
                    int b = previous[(y + iy + dy) * stride + x + ix + dx];
                    int difference = (a >>> 16 & 255) - (b >>> 16 & 255)
                        + (a >>> 8 & 255) - (b >>> 8 & 255) + (a & 255) - (b & 255);
                    int correction = Math.max(-4, Math.min(3,
                        Math.round((difference / 3.0f - dc) / scale)));
                    int residual = dc + correction * scale;
                    if (residual < -128 || residual > 127) {
                        fits = false;
                        break;
                    }
                    int red = Math.max(0, Math.min(255, (b >>> 16 & 255) + residual));
                    int green = Math.max(0, Math.min(255, (b >>> 8 & 255) + residual));
                    int blue = Math.max(0, Math.min(255, (b & 255) + residual));
                    if (Math.abs((a >>> 16 & 255) - red) > allowed
                        || Math.abs((a >>> 8 & 255) - green) > allowed
                        || Math.abs((a & 255) - blue) > allowed) {
                        fits = false;
                        break;
                    }
                    packed |= (long) (correction + 4) << (10 + (iy * 4 + ix) * 3);
                }
            }
            if (fits) return packed;
        }
        return -1;
    }

    static int dc(long packed) { return ((int) packed & 255) - 128; }
    static int scale(long packed) { return 1 << (int) (packed >>> 8 & 3); }
    static int correction(long packed, int pixel) {
        return (int) (packed >>> (10 + pixel * 3) & 7) - 4;
    }
}

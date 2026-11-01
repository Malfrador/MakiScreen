package de.erethon.mccinema.video.film;

/** Mirrors the color arithmetic in the fullscreen post-effect shader. */
final class FilmPixelMath {
    private FilmPixelMath() {}

    static int applyResidual(int color, int residual) {
        int red = clamp(((color >>> 16) & 255) + residual);
        int green = clamp(((color >>> 8) & 255) + residual);
        int blue = clamp((color & 255) + residual);
        return red << 16 | green << 8 | blue;
    }

    static int quantizeSpatialRed(int color) {
        int red = (color >>> 16) & 255;
        int sevenBits = Math.round(red * 127.0f / 255.0f);
        int decoded = Math.round(sevenBits * 255.0f / 127.0f);
        return decoded << 16 | (color & 0x00ffff);
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }
}

package de.erethon.mccinema.video.film;

import java.awt.Rectangle;
import java.util.Arrays;

/** Removes low-amplitude texture only inside nearly uniform 4x4 regions. */
final class FilmFlatPrefilter {
    private FilmFlatPrefilter() {}

    static void apply(int[] pixels, int width, int height, int channelRange, int colorStep) {
        apply(pixels, width, height, channelRange, colorStep, null);
    }

    static void apply(int[] pixels, int width, int height, int channelRange, int colorStep,
                      Rectangle protectedArea) {
        if (channelRange <= 0 || colorStep <= 1) return;
        for (int y = 0; y + 4 <= height; y += 4) {
            for (int x = 0; x + 4 <= width; x += 4) {
                if (protectedArea != null && protectedArea.intersects(x, y, 4, 4)) continue;
                int red = 0, green = 0, blue = 0;
                int minRed = 255, minGreen = 255, minBlue = 255;
                int maxRed = 0, maxGreen = 0, maxBlue = 0;
                for (int row = 0; row < 4; row++) {
                    for (int col = 0; col < 4; col++) {
                        int color = pixels[(y + row) * width + x + col];
                        int r = color >>> 16 & 255;
                        int g = color >>> 8 & 255;
                        int b = color & 255;
                        red += r;
                        green += g;
                        blue += b;
                        minRed = Math.min(minRed, r);
                        maxRed = Math.max(maxRed, r);
                        minGreen = Math.min(minGreen, g);
                        maxGreen = Math.max(maxGreen, g);
                        minBlue = Math.min(minBlue, b);
                        maxBlue = Math.max(maxBlue, b);
                    }
                }
                if (maxRed - minRed > channelRange
                    || maxGreen - minGreen > channelRange
                    || maxBlue - minBlue > channelRange) continue;
                int color = quantize(red, colorStep) << 16
                    | quantize(green, colorStep) << 8 | quantize(blue, colorStep);
                for (int row = 0; row < 4; row++) {
                    Arrays.fill(pixels, (y + row) * width + x,
                        (y + row) * width + x + 4, color);
                }
            }
        }
    }

    private static int quantize(int sum, int step) {
        return Math.min(255, ((sum + 8 * step) / (16 * step)) * step);
    }
}

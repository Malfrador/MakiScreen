package de.erethon.mccinema.video.film;

final class FilmLocalMotion {
    private static final int[] SAMPLE = {1, 7, 13};
    private static final int MIN_TEXTURE_RANGE = 24;

    private FilmLocalMotion() {}

    static int[] estimateTile(int[] current, int[] reference, int stride, int height,
                              int originX, int originY, int globalX, int globalY,
                              boolean[] skip) {
        int[] vectors = new int[64];
        for (int my = 0; my < 8; my++) {
            for (int mx = 0; mx < 8; mx++) {
                if (skip != null && skip[my * 8 + mx]) continue;
                int x = originX + mx * 16, y = originY + my * 16;
                if (!textured(current, stride, x, y)) continue;
                int still = error(current, reference, stride, height, x, y, 0, 0, Integer.MAX_VALUE);
                if (still < 9 * 12) continue;
                int best = still, bestX = 0, bestY = 0;
                for (int center = 0; center < 2; center++) {
                    if (center == 1 && globalX == 0 && globalY == 0) break;
                    int cx = center == 0 ? 0 : globalX;
                    int cy = center == 0 ? 0 : globalY;
                    int radius = center == 0 ? 8 : 4;
                    for (int dy = cy - radius; dy <= cy + radius; dy += 2) {
                        for (int dx = cx - radius; dx <= cx + radius; dx += 2) {
                            if (dx == 0 && dy == 0) continue;
                            int candidate = error(current, reference, stride, height,
                                x, y, dx, dy, best);
                            if (candidate < best) {
                                best = candidate;
                                bestX = dx;
                                bestY = dy;
                            }
                        }
                    }
                }
                if (bestX == 0 && bestY == 0) continue;
                int coarseX = bestX, coarseY = bestY;
                for (int dy = coarseY - 1; dy <= coarseY + 1; dy++) {
                    for (int dx = coarseX - 1; dx <= coarseX + 1; dx++) {
                        int candidate = error(current, reference, stride, height,
                            x, y, dx, dy, best);
                        if (candidate < best) {
                            best = candidate;
                            bestX = dx;
                            bestY = dy;
                        }
                    }
                }
                if ((long) best * 4 < (long) still * 3
                    && bestX >= -64 && bestX <= 63 && bestY >= -64 && bestY <= 63) {
                    vectors[my * 8 + mx] = (bestX + 64) << 8 | (bestY + 64);
                }
            }
        }
        return vectors;
    }

    private static boolean textured(int[] pixels, int stride, int x, int y) {
        int minR = 255, minG = 255, minB = 255;
        int maxR = 0, maxG = 0, maxB = 0;
        for (int sy : SAMPLE) {
            for (int sx : SAMPLE) {
                int color = pixels[(y + sy) * stride + x + sx];
                int r = color >>> 16 & 255, g = color >>> 8 & 255, b = color & 255;
                minR = Math.min(minR, r);
                minG = Math.min(minG, g);
                minB = Math.min(minB, b);
                maxR = Math.max(maxR, r);
                maxG = Math.max(maxG, g);
                maxB = Math.max(maxB, b);
            }
        }
        return Math.max(maxR - minR, Math.max(maxG - minG, maxB - minB)) >= MIN_TEXTURE_RANGE;
    }

    private static int error(int[] current, int[] reference, int stride, int height,
                             int x, int y, int dx, int dy, int bound) {
        if (dx < -64 || dx > 63 || dy < -64 || dy > 63
            || x + dx + 1 < 0 || x + dx + 13 >= stride
            || y + dy + 1 < 0 || y + dy + 13 >= height) return Integer.MAX_VALUE;
        int error = 0;
        for (int sy : SAMPLE) {
            for (int sx : SAMPLE) {
                int a = current[(y + sy) * stride + x + sx];
                int b = reference[(y + sy + dy) * stride + x + sx + dx];
                error += Math.abs((a >>> 16 & 255) - (b >>> 16 & 255));
                error += Math.abs((a >>> 8 & 255) - (b >>> 8 & 255));
                error += Math.abs((a & 255) - (b & 255));
                if (error >= bound) return error;
            }
        }
        return error;
    }
}

package de.erethon.mccinema.video.film;

/** Whole-frame translation between the current picture and the retained reference. */
final class FilmGlobalMotion {
    private FilmGlobalMotion() {}

    static int[] estimate(int[] current, int[] previous, int width, int height) {
        int stepX = Math.max(8, width / 24), stepY = Math.max(8, height / 14);
        long best = Long.MAX_VALUE;
        long still = sampledMotionError(current, previous, width, height, stepX, stepY, 0, 0);
        int samplesX = Math.max(0, (width - 64 + stepX - 1) / stepX);
        int samplesY = Math.max(0, (height - 64 + stepY - 1) / stepY);
        // Small per-channel changes are handled by stationary residuals. Avoid
        // searching 1,089 translations for essentially still pictures.
        if (still <= (long) samplesX * samplesY * 24) return new int[]{0, 0};
        int bestX = 0, bestY = 0;
        for (int dy = -32; dy <= 32; dy += 2) {
            for (int dx = -32; dx <= 32; dx += 2) {
                long error = sampledMotionError(current, previous, width, height, stepX, stepY, dx, dy);
                if (error < best) {
                    best = error;
                    bestX = dx;
                    bestY = dy;
                }
            }
        }
        int coarseX = bestX, coarseY = bestY;
        for (int dy = Math.max(-32, coarseY - 1); dy <= Math.min(32, coarseY + 1); dy++) {
            for (int dx = Math.max(-32, coarseX - 1); dx <= Math.min(32, coarseX + 1); dx++) {
                long error = sampledMotionError(current, previous, width, height, stepX, stepY, dx, dy);
                if (error < best) {
                    best = error;
                    bestX = dx;
                    bestY = dy;
                }
            }
        }
        // Grain and resampling make exact temporal matches rare
        return best * 4 < still * 3 ? new int[]{bestX, bestY} : new int[]{0, 0};
    }

    private static long sampledMotionError(int[] current, int[] reference, int width, int height,
                                           int stepX, int stepY, int dx, int dy) {
        long error = 0;
        for (int y = 32; y < height - 32; y += stepY) {
            for (int x = 32; x < width - 32; x += stepX) {
                int a = current[y * width + x];
                int b = reference[(y + dy) * width + x + dx];
                error += Math.abs((a & 255) - (b & 255));
                error += Math.abs(((a >>> 8) & 255) - ((b >>> 8) & 255));
                error += Math.abs(((a >>> 16) & 255) - ((b >>> 16) & 255));
            }
        }
        return error;
    }
}

package de.erethon.mccinema.video.film;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.Arrays;

/** 16x16 carrier regions with spatial planes or a shared four-color palette.
 * Each region contains sixteen 4x4 image blocks.
 * Flat/gradient blocks zero their unused selector cells so packet compression removes them.
 *
 * <p>The encoder works on a fixed-position working layout (109-bit records in planes, see
 * {@link #planeBit}). Clients receive the byte-aligned wire layout from {@link #toWire}:
 * the high seven bits of every 8-bit endpoint/chroma field occupy a whole symbol, so equal
 * values in neighbouring blocks become repeated bytes that packet compression can remove.
 */
public final class FilmCodec {
    public static final int TILE_SIZE = 128;
    public static final int HEADER_SIZE = 16;
    public static final int RECORD_BITS = 109;
    public static final int MACRO_SIZE = 16;
    public static final int MACRO_DATA_SYMBOLS = 255;
    public static final int PAYLOAD_END = TILE_SIZE * TILE_SIZE;
    public static final int FRAME_ID_MASK = (1 << 21) - 1;
    private static final int SKIPPED_REFERENCE_TOLERANCE = 8;
    public static final int SPATIAL_VERSION = 6;
    public static final int FULLSCREEN_VERSION = 12;
    private static final int[] MAGIC = {77, 67, 67, 70, 73, 76, 77, SPATIAL_VERSION, 26, 2, 4, 4, 8, 8, 4, 96};
    /** Wire layout, in bits within one 16x16 region; symbols 0..63 hold the aligned fields. */
    static final int WIRE_LOW_BITS = 64 * 7;
    static final int WIRE_CONTROLS = WIRE_LOW_BITS + 64;
    static final int WIRE_SLOPES = WIRE_CONTROLS + 48;
    static final int WIRE_SELECTORS = WIRE_SLOPES + 192;
    private static final int PALETTE_FLAG_BIT = 1784;
    private static final byte[] SHADOW_SELECTOR = createShadowSelectors();
    private static final float[] CHROMA_FRACTION = {0.625f, 0.875f, 0.125f, 0.375f};
    private static final int[] LOCAL_MOTION_X = {0, 1, -1, 0, 0};
    private static final int[] LOCAL_MOTION_Y = {0, 0, 0, 1, -1};
    private static final ThreadLocal<DecodeScratch> DECODE_SCRATCH = ThreadLocal.withInitial(DecodeScratch::new);

    private static final class DecodeScratch {
        private static final int BLOCKS = 32 * 32;
        final int[] mode = new int[BLOCKS], low = new int[BLOCKS], high = new int[BLOCKS];
        final int[] cb = new int[BLOCKS], cr = new int[BLOCKS], detail = new int[BLOCKS];
        final int[] cbX = new int[BLOCKS], cbY = new int[BLOCKS];
        final int[] crX = new int[BLOCKS], crY = new int[BLOCKS];
        final int[] motionX = new int[BLOCKS], motionY = new int[BLOCKS];
        final int[] residual = new int[BLOCKS];
        final int[] motionDetailScale = new int[BLOCKS];
        final int[] paletteColor = new int[BLOCKS];
        final int[] corner00 = new int[BLOCKS], corner03 = new int[BLOCKS];
        final int[] corner30 = new int[BLOCKS], corner33 = new int[BLOCKS];
    }

    private FilmCodec() {}

    public static BufferedImage fit(BufferedImage source, int width, int height,
                                    double zoom, double focusX, double focusY) {
        return FilmImageFitter.fit(source, width, height, zoom, focusX, focusY);
    }

    public static int[] fitInto(BufferedImage source, BufferedImage fitted,
                                double zoom, double focusX, double focusY) {
        return FilmImageFitter.fitInto(source, fitted, zoom, focusX, focusY);
    }
    public static byte[] encodeTile(int[] rgb, int stride, int originX, int originY) {
        return encodeTile(rgb, stride, originX, originY, null);
    }

    public static byte[] encodeTile(int[] rgb, int stride, int originX, int originY, byte[] previous) {
        return encodeTile(rgb, stride, originX, originY, previous, null, null, 0, 0, 0, 0, false,
            null, 0, null, false);
    }

    private static byte[] encodeTile(int[] rgb, int stride, int originX, int originY,
                                     byte[] previous, int[] anchorPixels, int[] olderPixels, int height,
                                     int motionX, int motionY, int temporalTolerance, boolean paletteEnabled,
                                     int[] motionBlockCounts, int tileIndex, Rectangle refreshArea,
                                     boolean preciseSpatial) {
        if (isEncoded(previous) || isFullscreenEncoded(previous)) previous = toWorking(previous);
        boolean reusePrevious = isEncoded(previous);
        boolean reuseFullscreen = anchorPixels != null && isFullscreenEncoded(previous);
        byte[] result = reuseFullscreen ? previous.clone() : new byte[TILE_SIZE * TILE_SIZE];
        if (!reuseFullscreen) Arrays.fill(result, (byte) 4);
        int[] luma = new int[16];
        int[] shadowSelectors = new int[16];
        double[] cbValues = new double[16];
        double[] crValues = new double[16];
        boolean[] paletteRegions = paletteEnabled ? new boolean[64] : null;
        boolean[] previousPalette = paletteEnabled ? new boolean[64] : null;
        int[] spatialRegions = paletteEnabled ? new int[64] : null;
        if (paletteEnabled && reuseFullscreen) {
            for (int my = 0; my < 8; my++) {
                for (int mx = 0; mx < 8; mx++) {
                    int region = my * 8 + mx;
                    if (!FilmRegionPalette.isPalette(previous, mx, my)) continue;
                    previousPalette[region] = true;
                    if (refreshArea != null && refreshArea.intersects(
                        originX + mx * 16, originY + my * 16, 16, 16)) {
                        FilmRegionPalette.clear(result, mx, my);
                        continue;
                    }
                    int[] palette = FilmRegionPalette.find(rgb, stride, originX, originY, mx, my);
                    if (palette != null) {
                        FilmRegionPalette.write(result, mx, my, palette);
                        paletteRegions[region] = true;
                    } else {
                        FilmRegionPalette.clear(result, mx, my);
                    }
                }
            }
        }
        int[] localVectors = anchorPixels == null ? null : FilmLocalMotion.estimateTile(
            rgb, anchorPixels, stride, height, originX, originY, motionX, motionY, paletteRegions);
        for (int by = 0; by < 32; by++) {
            for (int bx = 0; bx < 32; bx++) {
                int macroX = bx / 4, macroY = by / 4;
                int region = macroY * 8 + macroX;
                if (paletteEnabled && paletteRegions[region]) continue;
                boolean priorPalette = paletteEnabled && previousPalette[region];
                int recordBit = ((by & 3) * 4 + (bx & 3)) * RECORD_BITS;
                boolean refreshBlock = refreshArea != null && refreshArea.intersects(
                    originX + bx * 4, originY + by * 4, 4, 4);
                if (!refreshBlock && anchorPixels != null
                    && writeMotionBlock(result, previous, reuseFullscreen && !priorPalette,
                    rgb, anchorPixels, olderPixels, stride, height, originX, originY, bx, by,
                    motionX, motionY, localVectors[macroY * 8 + macroX], temporalTolerance)) {
                    // The predictor has already checked every output channel of
                    // all 16 pixels against the quality limit. A motion record
                    // changes only its vector, residual and mode symbols; doing
                    // a full spatial encode to compare it is the hot path.
                    if (motionBlockCounts != null) motionBlockCounts[tileIndex]++;
                    continue;
                }
                int min = 255, max = 0;
                double cb = 0, cr = 0;
                int lumaSum = 0;
                for (int y = 0; y < 4; y++) {
                    for (int x = 0; x < 4; x++) {
                        int color = rgb[(originY + by * 4 + y) * stride + originX + bx * 4 + x];
                        int r = (color >>> 16) & 255, g = (color >>> 8) & 255, b = color & 255;
                        double brightness = 0.299 * r + 0.587 * g + 0.114 * b;
                        int value = clamp((int) Math.round(brightness));
                        int pixel = y * 4 + x;
                        luma[pixel] = value;
                        lumaSum += value;
                        min = Math.min(min, value);
                        max = Math.max(max, value);
                        cbValues[pixel] = (b - brightness) / 1.772;
                        crValues[pixel] = (r - brightness) / 1.402;
                        cb += cbValues[pixel];
                        cr += crValues[pixel];
                    }
                }
                double averageCb = cb / 16;
                double averageCr = cr / 16;
                int cbByte = clamp((int) Math.round(128 + averageCb));
                int crByte = clamp((int) Math.round(128 + averageCr));
                boolean shadowCurve = selectLumaCurve(luma, shadowSelectors, min, max, lumaSum);
                writeBlock(result, macroX, macroY, recordBit, min, max, cbByte, crByte);
                encodeDetail(result, macroX, macroY, recordBit, cbValues, crValues,
                    averageCb, averageCr, shadowCurve);
                // A prior motion or palette block has no spatial record to reuse.
                boolean previousSpatial = reusePrevious
                    || (reuseFullscreen && !priorPalette
                        && mode(previous, macroX, macroY, recordBit) != 3);
                selectBlockMode(result, macroX, macroY, recordBit, min, max, shadowCurve, luma);
                // Reuse only earlier spatial records. Fullscreen motion records
                // refer to the retained anchor and cannot stand in for a fresh
                // spatial block. Anchors themselves always encode afresh.
                if (!refreshBlock && !preciseSpatial && previousSpatial
                    && !sameBlock(result, previous, macroX, macroY, recordBit)
                    && visuallyEquivalent(result, previous, macroX, macroY, recordBit)) {
                    copyRecord(previous, result, macroX, macroY, recordBit);
                }
                if (!refreshBlock && !preciseSpatial && anchorPixels != null) {
                    writeResidualBlock(result, rgb, anchorPixels, olderPixels, stride, height,
                        originX, originY, bx, by, motionX, motionY, temporalTolerance);
                }
                if (paletteEnabled) spatialRegions[region]++;
            }
        }
        if (paletteEnabled) {
            for (int my = 0; my < 8; my++) {
                for (int mx = 0; mx < 8; mx++) {
                    int region = my * 8 + mx;
                    if (paletteRegions[region]) continue;
                    FilmRegionPalette.clearFlag(result, mx, my);
                    if (refreshArea != null && refreshArea.intersects(
                        originX + mx * 16, originY + my * 16, 16, 16)) continue;
                    if (spatialRegions[region] < 8) continue;
                    if (anchorPixels != null && reuseFullscreen
                        && FilmRegionPalette.changedSymbols(result, previous, mx, my) < 40) continue;
                    int[] palette = FilmRegionPalette.find(rgb, stride, originX, originY, mx, my);
                    if (palette != null) FilmRegionPalette.write(result, mx, my, palette);
                }
            }
        }
        for (int i = 0; i < MAGIC.length; i++) {
            setSymbol(result, i % 8, i / 8, 255, MAGIC[i]);
        }
        return toWire(result);
    }

    /** Version 11 adds region palettes to the rolling-reference motion codec. */
    public static byte[] encodeFullscreenTile(int[] rgb, int[] referencePixels, int stride, int height,
                                               int tileX, int tileY, int tilesWide, int tilesHigh,
                                               byte[] previousTile, int motionX, int motionY,
                                               boolean keyframe, int temporalTolerance,
                                               int frameId, int referenceId) {
        return encodeFullscreenTile(rgb, referencePixels, stride, height, tileX, tileY,
            tilesWide, tilesHigh, previousTile, motionX, motionY, keyframe,
            temporalTolerance, frameId, referenceId, null, 0);
    }

    public static byte[] encodeFullscreenTile(int[] rgb, int[] referencePixels, int stride, int height,
                                               int tileX, int tileY, int tilesWide, int tilesHigh,
                                               byte[] previousTile, int motionX, int motionY,
                                               boolean keyframe, int temporalTolerance,
                                               int frameId, int referenceId,
                                               int[] motionBlockCounts, int tileIndex) {
        return encodeFullscreenTile(rgb, referencePixels, null, stride, height,
            tileX, tileY, tilesWide, tilesHigh, previousTile, motionX, motionY,
            keyframe, temporalTolerance, frameId, referenceId, motionBlockCounts, tileIndex);
    }

    /** Spatially encode blocks whose prediction would be wrong after one missed render. */
    public static byte[] encodeFullscreenTile(int[] rgb, int[] referencePixels, int[] olderPixels,
                                               int stride, int height,
                                               int tileX, int tileY, int tilesWide, int tilesHigh,
                                               byte[] previousTile, int motionX, int motionY,
                                               boolean keyframe, int temporalTolerance,
                                               int frameId, int referenceId,
                                               int[] motionBlockCounts, int tileIndex) {
        return encodeFullscreenTile(rgb, referencePixels, olderPixels, stride, height,
            tileX, tileY, tilesWide, tilesHigh, previousTile, motionX, motionY,
            keyframe, temporalTolerance, frameId, referenceId,
            motionBlockCounts, tileIndex, null);
    }

    public static byte[] encodeFullscreenTile(int[] rgb, int[] referencePixels, int[] olderPixels,
                                               int stride, int height,
                                               int tileX, int tileY, int tilesWide, int tilesHigh,
                                               byte[] previousTile, int motionX, int motionY,
                                               boolean keyframe, int temporalTolerance,
                                               int frameId, int referenceId,
                                               int[] motionBlockCounts, int tileIndex,
                                               Rectangle refreshArea) {
        return encodeFullscreenTile(rgb, referencePixels, olderPixels, stride, height,
            tileX, tileY, tilesWide, tilesHigh, previousTile, motionX, motionY,
            keyframe, temporalTolerance, frameId, referenceId,
            motionBlockCounts, tileIndex, refreshArea, false);
    }

    public static byte[] encodeFullscreenTile(int[] rgb, int[] referencePixels, int[] olderPixels,
                                               int stride, int height,
                                               int tileX, int tileY, int tilesWide, int tilesHigh,
                                               byte[] previousTile, int motionX, int motionY,
                                               boolean keyframe, int temporalTolerance,
                                               int frameId, int referenceId,
                                               int[] motionBlockCounts, int tileIndex,
                                               Rectangle refreshArea, boolean preciseSpatial) {
        int originX = tileX * TILE_SIZE, originY = tileY * TILE_SIZE;
        byte[] data = encodeTile(rgb, stride, originX, originY, previousTile,
            keyframe ? null : referencePixels, olderPixels, height, motionX, motionY,
            temporalTolerance, true, motionBlockCounts, tileIndex, refreshArea, preciseSpatial);
        int[] header = {77, 67, 67, 70, 73, 76, 77, FULLSCREEN_VERSION,
            tileX, tileY, tilesWide, tilesHigh, 26, 3, FULLSCREEN_VERSION, keyframe ? 100 : 99};
        for (int i = 0; i < header.length; i++) setSymbol(data, i % 8, i / 8, 255, header[i]);
        // Residual blocks predict from the previous picture at the frame's global vector.
        setSymbol(data, 6, 2, 255, (keyframe ? 0 : motionX) + 64);
        setSymbol(data, 7, 2, 255, (keyframe ? 0 : motionY) + 64);
        if (tileX == 0 && tileY == 0) {
            for (int i = 0; i < 3; i++) {
                setSymbol(data, i, 2, 255, (frameId >>> (7 * i)) & 127);
                setSymbol(data, i + 3, 2, 255, (referenceId >>> (7 * i)) & 127);
            }
        }
        return data;
    }

    private static boolean writeMotionBlock(byte[] data, byte[] previous, boolean reusePrevious,
                                            int[] rgb, int[] anchorPixels, int[] olderPixels,
                                            int stride, int height,
                                            int originX, int originY, int bx, int by,
                                            int motionX, int motionY, int localVector, int tolerance) {
        int x = originX + bx * 4, y = originY + by * 4;
        int residual = motionResidual(rgb, anchorPixels, stride, height, x, y, 0, 0, tolerance);
        long detailed = -1;
        boolean stationary = residual != Integer.MIN_VALUE;
        int dx = stationary ? 0 : motionX, dy = stationary ? 0 : motionY;
        int mx = bx / 4, my = by / 4;
        int base = ((by & 3) * 4 + (bx & 3)) * RECORD_BITS;
        if (!stationary) {
            int movingTolerance = Math.max(2, tolerance / 2);
            residual = (dx != 0 || dy != 0)
                ? motionResidual(rgb, anchorPixels, stride, height, x, y, dx, dy, movingTolerance)
                : Integer.MIN_VALUE;
            boolean matched = residual != Integer.MIN_VALUE;
            if (!matched && reusePrevious && isMotionRecord(previous, mx, my, base)) {
                int priorX = get(previous, mx, my, base, 8) - 64;
                int priorY = (get(previous, mx, my, base + 8, 8) & 127) - 64;
                for (int i = 0; i < LOCAL_MOTION_X.length; i++) {
                    int candidateX = priorX + LOCAL_MOTION_X[i], candidateY = priorY + LOCAL_MOTION_Y[i];
                    if (candidateX < -64 || candidateX > 63 || candidateY < -64 || candidateY > 63
                        || (candidateX == 0 && candidateY == 0)
                        || (candidateX == motionX && candidateY == motionY)
                        || !motionInBounds(stride, height, x, y, candidateX, candidateY)) continue;
                    int candidateResidual = motionResidual(rgb, anchorPixels, stride, height, x, y,
                        candidateX, candidateY, movingTolerance);
                    if (candidateResidual != Integer.MIN_VALUE) {
                        dx = candidateX;
                        dy = candidateY;
                        residual = candidateResidual;
                        matched = true;
                        break;
                    }
                }
            }
            // A moving edge may not have had its own motion vector last frame.
            // Borrow one from an already encoded or prior adjacent block, then
            // accept it only after checking all 16 current pixels against the anchor.
            for (int neighbor = 0; !matched && neighbor < 4; neighbor++) {
                if (neighbor >= 2 && !reusePrevious) break;
                int nx = bx - ((neighbor & 1) == 0 ? 1 : 0);
                int ny = by - ((neighbor & 1) == 1 ? 1 : 0);
                if (nx < 0 || ny < 0) continue;
                byte[] carrier = neighbor < 2 ? data : previous;
                int neighborMx = nx / 4, neighborMy = ny / 4;
                if (FilmRegionPalette.isPalette(carrier, neighborMx, neighborMy)) continue;
                int neighborBase = ((ny & 3) * 4 + (nx & 3)) * RECORD_BITS;
                if (!isMotionRecord(carrier, neighborMx, neighborMy, neighborBase)) continue;
                int candidateX = get(carrier, neighborMx, neighborMy, neighborBase, 8) - 64;
                int candidateY = (get(carrier, neighborMx, neighborMy, neighborBase + 8, 8) & 127) - 64;
                if ((candidateX == 0 && candidateY == 0)
                    || (candidateX == motionX && candidateY == motionY)
                    || !motionInBounds(stride, height, x, y, candidateX, candidateY)) continue;
                int candidateResidual = motionResidual(rgb, anchorPixels, stride, height, x, y,
                    candidateX, candidateY, movingTolerance);
                if (candidateResidual != Integer.MIN_VALUE) {
                    dx = candidateX;
                    dy = candidateY;
                    residual = candidateResidual;
                    matched = true;
                }
            }
            if (!matched && localVector != 0) {
                int localX = (localVector >>> 8) - 64;
                int localY = (localVector & 255) - 64;
                if ((localX != motionX || localY != motionY)
                    && motionInBounds(stride, height, x, y, localX, localY)) {
                    int candidateResidual = motionResidual(rgb, anchorPixels, stride, height,
                        x, y, localX, localY, movingTolerance);
                    if (candidateResidual != Integer.MIN_VALUE) {
                        dx = localX;
                        dy = localY;
                        residual = candidateResidual;
                        matched = true;
                    }
                }
            }
            if (!matched) {
                detailed = FilmMotionDetail.fit(rgb, anchorPixels, stride, height,
                    x, y, 0, 0, tolerance);
                if (detailed >= 0) {
                    dx = 0;
                    dy = 0;
                } else if (motionX != 0 || motionY != 0) {
                    detailed = FilmMotionDetail.fit(rgb, anchorPixels, stride, height,
                        x, y, motionX, motionY, movingTolerance);
                    dx = motionX;
                    dy = motionY;
                }
                if (detailed < 0) return false;
                residual = FilmMotionDetail.dc(detailed);
            }
        }
        if (olderPixels != null && !safeAfterSkippedFrame(anchorPixels, olderPixels,
            stride, x, y, dx, dy)) return false;
        // Fullscreen interframes start as a copy of the prior carrier, so the
        // unused fields remain stable without copying 109 bits for each block.
        if (!reusePrevious || !isMotionRecord(previous, mx, my, base)
            || ((get(previous, mx, my, base + 8, 8) & 128) != 0) != (detailed >= 0)) {
            // Spatial selectors left in motion blocks are high-entropy padding
            // inside rectangular map patches. Canonicalize them once so packet
            // compression can represent repeated motion regions cheaply.
            FilmCarrierMasks.clearMotionPadding(data, mx, my, base / RECORD_BITS);
        }
        put(data, mx, my, base, 8, dx + 64);
        put(data, mx, my, base + 8, 8, dy + 64 | (detailed >= 0 ? 128 : 0));
        int residualByte = detailed >= 0
            ? residual + 32 | (Long.numberOfTrailingZeros(FilmMotionDetail.scale(detailed)) << 6)
            : residual + 128;
        put(data, mx, my, base + 16, 8, residualByte);
        if (detailed >= 0) {
            for (int pixel = 0; pixel < 16; pixel++) {
                put(data, mx, my, base + 32 + pixel * 3, 3,
                    FilmMotionDetail.correction(detailed, pixel) + 4);
            }
        }
        putRaw(data, mx, my, 1736 + (base / RECORD_BITS) * 3 + 1, 2, 3);
        return true;
    }

    /** A plain motion record. Residual records share mode 3 but set the shadow bit. */
    private static boolean isMotionRecord(byte[] data, int mx, int my, int base) {
        return mode(data, mx, my, base) == 3 && !isResidualRecord(data, mx, my, base);
    }

    private static boolean isResidualRecord(byte[] data, int mx, int my, int base) {
        return get(data, mx, my, base + 108, 1) != 0;
    }

    /*
     * Residual blocks code the difference between the source and the previous picture at
     * the frame's global vector with the spatial record fields: residual luma + 128 as
     * min/max (equal = flat, otherwise sixteen linear selectors), residual Cb/Cr + 128 with
     * optional slopes. The map shader writes the per-pixel RGB residual, limited to +-63,
     * as (192 + dR, 192 + dG, 128 + dB); the post effect adds it to its retained picture.
     * Keep residualRgb identical to mccResidualPixel in mcc_film.glsl.
     */
    private static final int RESIDUAL_LIMIT = 63;

    /** Packed (dR + 64) << 14 | (dG + 64) << 7 | (dB + 64) for one pixel of a residual block. */
    static int residualRgb(int low, int high, int selector, int cbByte, int crByte, int slopes,
                           int localX, int localY) {
        float luma = low == high ? low : low + (high - low) * (selector / 15.0f);
        luma -= 128.0f;
        float lx = localX - 1.5f, ly = localY - 1.5f;
        float cb = cbByte - 128.0f + signedGradient(slopes & 7) * lx + signedGradient((slopes >> 3) & 7) * ly;
        float cr = crByte - 128.0f + signedGradient((slopes >> 6) & 7) * lx + signedGradient((slopes >> 9) & 7) * ly;
        int red = residualChannel(luma + 1.402f * cr);
        int green = residualChannel(luma - 0.344136f * cb - 0.714136f * cr);
        int blue = residualChannel(luma + 1.772f * cb);
        return (red + 64) << 14 | (green + 64) << 7 | (blue + 64);
    }

    private static int residualChannel(float value) {
        return (int) Math.floor(Math.max(-64.0f, Math.min(63.0f, value)) + 0.5f);
    }

    static int applyResidualRgb(int prediction, int residual) {
        int red = clamp(((prediction >>> 16) & 255) + (residual >>> 14 & 127) - 64);
        int green = clamp(((prediction >>> 8) & 255) + (residual >>> 7 & 127) - 64);
        int blue = clamp((prediction & 255) + (residual & 127) - 64);
        return red << 16 | green << 8 | blue;
    }

    /**
     * Replace the spatial record just written for this block with a residual record when the
     * residual reconstructs the source at least as accurately, in total and per pixel, or when
     * it is flat (no selectors, so far cheaper) and meets the per-pixel limit motion blocks use.
     */
    private static void writeResidualBlock(byte[] data, int[] rgb, int[] reference, int[] older,
                                           int stride, int height, int originX, int originY,
                                           int bx, int by, int globalX, int globalY, int tolerance) {
        int x = originX + bx * 4, y = originY + by * 4;
        if (!motionInBounds(stride, height, x, y, globalX, globalY)) return;
        // A client that missed the previous update predicts from the frame before it.
        if (older != null && !safeAfterSkippedFrame(reference, older, stride, x, y, globalX, globalY)) return;
        int mx = bx / 4, my = by / 4, base = ((by & 3) * 4 + (bx & 3)) * RECORD_BITS;
        if (mode(data, mx, my, base) == 3) return;
        int spatialMin = get(data, mx, my, base, 8), spatialMax = get(data, mx, my, base + 8, 8);
        double spatialCb = get(data, mx, my, base + 16, 8) - 128.0, spatialCr = get(data, mx, my, base + 24, 8) - 128.0;
        int spatialDetail = get(data, mx, my, base + 96, 13);
        int[] source = new int[16], prediction = new int[16], residualLuma = new int[16];
        double[] residualCb = new double[16], residualCr = new double[16];
        double cbSum = 0, crSum = 0;
        long spatialError = 0;
        int spatialPeak = 0;
        int low = 255, high = 0;
        for (int pixel = 0; pixel < 16; pixel++) {
            int px = pixel & 3, py = pixel >> 2;
            int s = rgb[(y + py) * stride + x + px], p = reference[(y + py + globalY) * stride + x + px + globalX];
            source[pixel] = s;
            prediction[pixel] = p;
            int dr = ((s >>> 16) & 255) - ((p >>> 16) & 255);
            int dg = ((s >>> 8) & 255) - ((p >>> 8) & 255);
            int db = (s & 255) - (p & 255);
            double dy = 0.299 * dr + 0.587 * dg + 0.114 * db;
            int lumaByte = (int) Math.round(dy) + 128;
            if (lumaByte < 0 || lumaByte > 255) return;
            residualLuma[pixel] = lumaByte;
            low = Math.min(low, lumaByte);
            high = Math.max(high, lumaByte);
            residualCb[pixel] = (db - dy) / 1.772;
            residualCr[pixel] = (dr - dy) / 1.402;
            cbSum += residualCb[pixel];
            crSum += residualCr[pixel];
            double luma = decodeLuma(data, mx, my, base, pixel, spatialMin, spatialMax, spatialDetail);
            double cb = decodeChroma(spatialCb, spatialDetail, px, py, 0);
            double cr = decodeChroma(spatialCr, spatialDetail, px, py, 6);
            int decoded = FilmPixelMath.quantizeSpatialRed(clamp((int) Math.round(luma + 1.402 * cr)) << 16
                | clamp((int) Math.round(luma - 0.344136 * cb - 0.714136 * cr)) << 8
                | clamp((int) Math.round(luma + 1.772 * cb)));
            spatialError += squaredError(s, decoded);
            spatialPeak = Math.max(spatialPeak, peakError(s, decoded));
        }
        double averageCb = cbSum / 16, averageCr = crSum / 16;
        int cbByte = (int) Math.round(128 + averageCb), crByte = (int) Math.round(128 + averageCr);
        if (cbByte < 64 || cbByte > 192 || crByte < 64 || crByte > 192) return;
        int range = high - low;
        if (range <= 2) low = high = (low + high + 1) / 2;
        int[] selectors = new int[16];
        if (low != high) {
            for (int pixel = 0; pixel < 16; pixel++) {
                selectors[pixel] = ((residualLuma[pixel] - low) * 15 + range / 2) / range;
            }
        }
        int cbX = quantizeSlope(slope(residualCb, true)), cbY = quantizeSlope(slope(residualCb, false));
        int crX = quantizeSlope(slope(residualCr, true)), crY = quantizeSlope(slope(residualCr, false));
        boolean useful = error(residualCb, averageCb, cbX, cbY) + error(residualCr, averageCr, crX, crY) + 4
            < (error(residualCb, averageCb, 0, 0) + error(residualCr, averageCr, 0, 0)) * 0.9;
        int slopes = useful ? (cbX & 7) | ((cbY & 7) << 3) | ((crX & 7) << 6) | ((crY & 7) << 9) : 0;
        long residualError = 0;
        int residualPeak = 0;
        for (int pixel = 0; pixel < 16; pixel++) {
            int decoded = applyResidualRgb(prediction[pixel], residualRgb(low, high, selectors[pixel],
                cbByte, crByte, slopes, pixel & 3, pixel >> 2));
            residualError += squaredError(source[pixel], decoded);
            residualPeak = Math.max(residualPeak, peakError(source[pixel], decoded));
        }
        boolean moreAccurate = residualError <= spatialError && residualPeak <= spatialPeak;
        int limit = allowedError(source, globalX == 0 && globalY == 0 ? tolerance : Math.max(2, tolerance / 2));
        if (!moreAccurate && !(low == high && residualPeak <= limit)) return;
        writeBlock(data, mx, my, base, low, high, cbByte, crByte);
        put(data, mx, my, base + 96, 13, slopes | 4096);
        for (int pixel = 0; pixel < 16; pixel++) put(data, mx, my, base + 32 + pixel * 4, 4, selectors[pixel]);
        putRaw(data, mx, my, 1736 + (base / RECORD_BITS) * 3 + 1, 2, 3);
    }

    /** The per-pixel limit motionResidual applies to a block with these source pixels. */
    private static int allowedError(int[] source, int tolerance) {
        int minRed = 255, maxRed = 0, minGreen = 255, maxGreen = 0, minBlue = 255, maxBlue = 0;
        for (int color : source) {
            int red = (color >>> 16) & 255, green = (color >>> 8) & 255, blue = color & 255;
            minRed = Math.min(minRed, red);
            maxRed = Math.max(maxRed, red);
            minGreen = Math.min(minGreen, green);
            maxGreen = Math.max(maxGreen, green);
            minBlue = Math.min(minBlue, blue);
            maxBlue = Math.max(maxBlue, blue);
        }
        int range = Math.max(maxRed - minRed, Math.max(maxGreen - minGreen, maxBlue - minBlue));
        return range <= 20 ? Math.min(tolerance, 4) : range <= 40 ? Math.min(tolerance, 8) : tolerance;
    }

    private static int peakError(int a, int b) {
        return Math.max(Math.abs(((a >>> 16) & 255) - ((b >>> 16) & 255)),
            Math.max(Math.abs(((a >>> 8) & 255) - ((b >>> 8) & 255)), Math.abs((a & 255) - (b & 255))));
    }

    private static long squaredError(int a, int b) {
        int dr = ((a >>> 16) & 255) - ((b >>> 16) & 255);
        int dg = ((a >>> 8) & 255) - ((b >>> 8) & 255);
        int db = (a & 255) - (b & 255);
        return (long) dr * dr + (long) dg * dg + (long) db * db;
    }

    /** Reconstruct exactly the quantized picture retained by the fullscreen shader. */
    public static void reconstructFullscreenTile(byte[] data, int[] anchorPixels, int[] reconstructed,
                                                  int stride, int height, int originX, int originY) {
        data = toWorking(data);
        DecodeScratch scratch = DECODE_SCRATCH.get();
        boolean metadataBlock = originX == 0 && originY == 0;
        int globalX = getSymbol(data, 6, 2, 255) - 64, globalY = getSymbol(data, 7, 2, 255) - 64;
        for (int by = 0; by < 32; by++) {
            for (int bx = 0; bx < 32; bx++) {
                int index = by * 32 + bx;
                int mx = bx / 4, my = by / 4;
                int base = ((by & 3) * 4 + (bx & 3)) * RECORD_BITS;
                if (FilmRegionPalette.isPalette(data, mx, my)) {
                    int color = FilmRegionPalette.color(data, mx, my,
                        (by & 3) * 4 + (bx & 3));
                    scratch.mode[index] = 4;
                    scratch.paletteColor[index] = color;
                    int red = color >>> 16 & 255, green = color >>> 8 & 255, blue = color & 255;
                    double luma = 0.299 * red + 0.587 * green + 0.114 * blue;
                    scratch.low[index] = scratch.high[index] = clamp((int) Math.round(luma));
                    scratch.cb[index] = clamp((int) Math.round(128 + (blue - luma) / 1.772)) - 128;
                    scratch.cr[index] = clamp((int) Math.round(128 + (red - luma) / 1.402)) - 128;
                    scratch.cbX[index] = scratch.cbY[index] = 0;
                    scratch.crX[index] = scratch.crY[index] = 0;
                    scratch.detail[index] = 0;
                    continue;
                }
                int mode = mode(data, mx, my, base);
                scratch.mode[index] = mode;
                if (mode == 3 && isResidualRecord(data, mx, my, base)) {
                    scratch.mode[index] = 5;
                    scratch.low[index] = get(data, mx, my, base, 8);
                    scratch.high[index] = get(data, mx, my, base + 8, 8);
                    scratch.cb[index] = get(data, mx, my, base + 16, 8);
                    scratch.cr[index] = get(data, mx, my, base + 24, 8);
                    scratch.detail[index] = get(data, mx, my, base + 96, 12);
                    continue;
                }
                if (mode == 3) {
                    scratch.motionX[index] = get(data, mx, my, base, 8) - 64;
                    int vertical = get(data, mx, my, base + 8, 8);
                    int residualByte = get(data, mx, my, base + 16, 8);
                    scratch.motionY[index] = (vertical & 127) - 64;
                    scratch.motionDetailScale[index] = (vertical & 128) == 0
                        ? 0 : 1 << (residualByte >>> 6);
                    scratch.residual[index] = (vertical & 128) == 0
                        ? residualByte - 128 : (residualByte & 63) - 32;
                    continue;
                }
                scratch.low[index] = get(data, mx, my, base, 8);
                scratch.high[index] = get(data, mx, my, base + 8, 8);
                scratch.cb[index] = get(data, mx, my, base + 16, 8) - 128;
                scratch.cr[index] = get(data, mx, my, base + 24, 8) - 128;
                scratch.detail[index] = get(data, mx, my, base + 96, 13);
                int detail = scratch.detail[index];
                scratch.cbX[index] = signedGradient(detail & 7);
                scratch.cbY[index] = signedGradient((detail >> 3) & 7);
                scratch.crX[index] = signedGradient((detail >> 6) & 7);
                scratch.crY[index] = signedGradient((detail >> 9) & 7);
                if (mode == 2) {
                    scratch.corner00[index] = get(data, mx, my, base + 32, 4);
                    scratch.corner03[index] = get(data, mx, my, base + 36, 4);
                    scratch.corner30[index] = get(data, mx, my, base + 40, 4);
                    scratch.corner33[index] = get(data, mx, my, base + 44, 4);
                }
            }
        }
        for (int by = 0; by < 32; by++) {
            for (int bx = 0; bx < 32; bx++) {
                int index = by * 32 + bx;
                for (int iy = 0; iy < 4; iy++) {
                    int py = by * 4 + iy, y = originY + py;
                    for (int ix = 0; ix < 4; ix++) {
                        int px = bx * 4 + ix, x = originX + px;
                        if (metadataBlock && py < 8
                            && (px < 16 || (px >= 48 && px < 64)
                                || (px >= 96 && px < 112))) {
                            reconstructed[y * stride + x] = 0;
                            continue;
                        }
                        if (scratch.mode[index] == 4) {
                            reconstructed[y * stride + x] = FilmPixelMath.quantizeSpatialRed(
                                scratch.paletteColor[index]);
                        } else if (scratch.mode[index] == 3) {
                            if (anchorPixels == null) throw new IllegalStateException("Temporal block without anchor");
                            int sourceX = clamp(x + scratch.motionX[index], 0, stride - 1);
                            int sourceY = clamp(y + scratch.motionY[index], 0, height - 1);
                            int color = anchorPixels[sourceY * stride + sourceX];
                            int residual = scratch.residual[index];
                            if (scratch.motionDetailScale[index] != 0) {
                                int base = ((by & 3) * 4 + (bx & 3)) * RECORD_BITS;
                                int pixel = iy * 4 + ix;
                                residual += (get(data, bx / 4, by / 4, base + 32 + pixel * 3, 3) - 4)
                                    * scratch.motionDetailScale[index];
                            }
                            reconstructed[y * stride + x] = FilmPixelMath.applyResidual(color, residual);
                        } else if (scratch.mode[index] == 5) {
                            if (anchorPixels == null) throw new IllegalStateException("Residual block without anchor");
                            int sourceX = clamp(x + globalX, 0, stride - 1);
                            int sourceY = clamp(y + globalY, 0, height - 1);
                            int selector = get(data, bx / 4, by / 4,
                                ((by & 3) * 4 + (bx & 3)) * RECORD_BITS + 32 + (iy * 4 + ix) * 4, 4);
                            reconstructed[y * stride + x] = applyResidualRgb(anchorPixels[sourceY * stride + sourceX],
                                residualRgb(scratch.low[index], scratch.high[index], selector,
                                    scratch.cb[index], scratch.cr[index], scratch.detail[index], ix, iy));
                        } else {
                            reconstructed[y * stride + x] = FilmPixelMath.quantizeSpatialRed(
                                decodeFreshPixel(data, scratch, index, bx, by, px, py));
                        }
                    }
                }
            }
        }
    }

    private static int decodeFreshPixel(byte[] data, DecodeScratch s, int index,
                                        int bx, int by, int px, int py) {
        int detail = s.detail[index];
        float low = s.low[index], high = s.high[index];
        float luma;
        if (s.mode[index] == 1) {
            luma = (low + high) * 0.5f;
        } else if (s.mode[index] == 2) {
            float a = selectorLuma(s.corner00[index], low, high, detail);
            float b = selectorLuma(s.corner03[index], low, high, detail);
            float c = selectorLuma(s.corner30[index], low, high, detail);
            float d = selectorLuma(s.corner33[index], low, high, detail);
            float x = (px & 3) / 3.0f, y = (py & 3) / 3.0f;
            luma = (a + (b - a) * x) * (1.0f - y) + (c + (d - c) * x) * y;
        } else {
            int base = ((by & 3) * 4 + (bx & 3)) * RECORD_BITS;
            int selector = get(data, bx / 4, by / 4, base + 32 + ((py & 3) * 4 + (px & 3)) * 4, 4);
            luma = selectorLuma(selector, low, high, detail);
        }

        float cb = 0.0f, cr = 0.0f;
        boolean blended = false;
        if (high > 1.0f) {
            int firstX = bx + ((px & 3) < 2 ? -1 : 0);
            int firstY = by + ((py & 3) < 2 ? -1 : 0);
            float fx = CHROMA_FRACTION[px & 3], fy = CHROMA_FRACTION[py & 3];
            float sumCb = 0.0f, sumCr = 0.0f, total = 0.0f;
            float guide = (low + high) * 0.5f;
            float blendRange = guide < 72.0f || (detail & 4096) != 0 ? 32.0f : 20.0f;
            for (int dy = 0; dy < 2; dy++) {
                for (int dx = 0; dx < 2; dx++) {
                    int neighborX = clamp(firstX + dx, 0, 31);
                    int neighborY = clamp(firstY + dy, 0, 31);
                    int neighbor = neighborY * 32 + neighborX;
                    if (s.mode[neighbor] == 3 || s.mode[neighbor] == 5) continue;
                    float spatial = (dx == 0 ? 1.0f - fx : fx) * (dy == 0 ? 1.0f - fy : fy);
                    float mean = (s.low[neighbor] + s.high[neighbor]) * 0.5f;
                    float difference = Math.abs(mean - guide) / blendRange;
                    float weight = spatial / (1.0f + 4.0f * difference * difference);
                    float localX = Math.max(-2.0f, Math.min(2.0f, px + 0.5f - (neighborX * 4.0f + 2.0f)));
                    float localY = Math.max(-2.0f, Math.min(2.0f, py + 0.5f - (neighborY * 4.0f + 2.0f)));
                    sumCb += (s.cb[neighbor] + s.cbX[neighbor] * localX + s.cbY[neighbor] * localY) * weight;
                    sumCr += (s.cr[neighbor] + s.crX[neighbor] * localX + s.crY[neighbor] * localY) * weight;
                    total += weight;
                }
            }
            if (total >= 0.0001f) {
                cb = sumCb / total;
                cr = sumCr / total;
                blended = true;
            }
        }
        if (!blended) {
            float localX = px + 0.5f - (bx * 4.0f + 2.0f);
            float localY = py + 0.5f - (by * 4.0f + 2.0f);
            cb = s.cb[index] + s.cbX[index] * localX + s.cbY[index] * localY;
            cr = s.cr[index] + s.crX[index] * localX + s.crY[index] * localY;
        }
        int red = clamp(Math.round(luma + 1.402f * cr));
        int green = clamp(Math.round(luma - 0.344136f * cb - 0.714136f * cr));
        int blue = clamp(Math.round(luma + 1.772f * cb));
        return red << 16 | green << 8 | blue;
    }

    private static float selectorLuma(int selector, float low, float high, int detail) {
        float fraction = selector / 15.0f;
        if ((detail & 4096) != 0) fraction *= fraction;
        return low + (high - low) * fraction;
    }

    private static int motionResidual(int[] current, int[] previous, int stride, int height,
                                      int x, int y, int dx, int dy, int tolerance) {
        if (!motionInBounds(stride, height, x, y, dx, dy)) return Integer.MIN_VALUE;
        int minRed = 255, maxRed = 0, minGreen = 255, maxGreen = 0, minBlue = 255, maxBlue = 0;
        int differenceSum = 0, zeroResidualError = 0;
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                int a = current[(y + row) * stride + x + col];
                int b = previous[(y + row + dy) * stride + x + col + dx];
                int red = (a >>> 16) & 255, green = (a >>> 8) & 255, blue = a & 255;
                minRed = Math.min(minRed, red);
                maxRed = Math.max(maxRed, red);
                minGreen = Math.min(minGreen, green);
                maxGreen = Math.max(maxGreen, green);
                minBlue = Math.min(minBlue, blue);
                maxBlue = Math.max(maxBlue, blue);
                int redDelta = red - ((b >>> 16) & 255);
                int greenDelta = green - ((b >>> 8) & 255);
                int blueDelta = blue - (b & 255);
                differenceSum += redDelta + greenDelta + blueDelta;
                zeroResidualError = Math.max(zeroResidualError, Math.max(Math.abs(redDelta),
                    Math.max(Math.abs(greenDelta), Math.abs(blueDelta))));
            }
        }
        int localRange = Math.max(maxRed - minRed,
            Math.max(maxGreen - minGreen, maxBlue - minBlue));
        int allowed = localRange <= 20 ? Math.min(tolerance, 4)
            : localRange <= 40 ? Math.min(tolerance, 8) : tolerance;
        // Stable blocks do not need a new residual symbol on every small fluctuation. If the residual is zero, the shader can reuse the prior block's residual.
        if (zeroResidualError <= allowed) return 0;
        int residual = clamp(Math.round(differenceSum / 48.0f), -128, 127);
        int largestDifference = 0;
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                int a = current[(y + row) * stride + x + col];
                int b = previous[(y + row + dy) * stride + x + col + dx];
                int red = (a >>> 16) & 255, green = (a >>> 8) & 255, blue = a & 255;
                largestDifference = Math.max(largestDifference,
                    Math.max(Math.abs(red - clamp(((b >>> 16) & 255) + residual)),
                        Math.max(Math.abs(green - clamp(((b >>> 8) & 255) + residual)),
                            Math.abs(blue - clamp((b & 255) + residual)))));
                if (largestDifference > allowed) return Integer.MIN_VALUE;
            }
        }
        return residual;
    }

    private static boolean safeAfterSkippedFrame(int[] previous, int[] older,
                                                  int stride, int x, int y, int dx, int dy) {
        for (int row = 0; row < 4; row++) {
            int offset = (y + row + dy) * stride + x + dx;
            for (int col = 0; col < 4; col++) {
                int a = previous[offset + col], b = older[offset + col];
                if (Math.abs((a >>> 16 & 255) - (b >>> 16 & 255)) > SKIPPED_REFERENCE_TOLERANCE
                    || Math.abs((a >>> 8 & 255) - (b >>> 8 & 255)) > SKIPPED_REFERENCE_TOLERANCE
                    || Math.abs((a & 255) - (b & 255)) > SKIPPED_REFERENCE_TOLERANCE) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean motionInBounds(int stride, int height, int x, int y, int dx, int dy) {
        return x + dx >= 0 && x + dx + 4 <= stride && y + dy >= 0 && y + dy + 4 <= height;
    }

    /*
     * Wire layout of one non-palette 16x16 region (bits, seven per symbol, symbol 255 = header).
     * Field f = 0 min/dx, 1 max/dy, 2 Cb/residual, 3 Cr; record r = block within the region.
     *   symbol f*16 + r              field value >> 1
     *   WIRE_LOW_BITS + f*16 + r     field value & 1
     *   WIRE_CONTROLS + r*3          shadow flag, then 2-bit mode
     *   WIRE_SLOPES + r*12           chroma slopes
     *   WIRE_SELECTORS + r*64        selectors, gradient corners or motion corrections
     * Palette regions keep the working layout, including the flag at bit 1784.
     * Keep in sync with mccBits in mcc_film.glsl.
     */
    static byte[] toWire(byte[] working) {
        byte[] wire = new byte[TILE_SIZE * TILE_SIZE];
        Arrays.fill(wire, (byte) 4);
        for (int my = 0; my < 8; my++) {
            for (int mx = 0; mx < 8; mx++) {
                int header = symbolIndex(mx, my, 255);
                wire[header] = working[header];
                if (getRaw(working, mx, my, PALETTE_FLAG_BIT, 1) != 0) {
                    for (int symbol = 0; symbol < MACRO_DATA_SYMBOLS; symbol++) {
                        int index = symbolIndex(mx, my, symbol);
                        wire[index] = working[index];
                    }
                    continue;
                }
                for (int record = 0; record < 16; record++) {
                    int base = record * RECORD_BITS;
                    for (int field = 0; field < 4; field++) {
                        int value = get(working, mx, my, base + field * 8, 8);
                        setSymbol(wire, mx, my, field * 16 + record, value >> 1);
                        putRaw(wire, mx, my, WIRE_LOW_BITS + field * 16 + record, 1, value & 1);
                    }
                    putRaw(wire, mx, my, WIRE_CONTROLS + record * 3, 3,
                        getRaw(working, mx, my, 1736 + record * 3, 3));
                    putRaw(wire, mx, my, WIRE_SLOPES + record * 12, 12, get(working, mx, my, base + 96, 12));
                    for (int bit = 0; bit < 64; bit += 8) {
                        putRaw(wire, mx, my, WIRE_SELECTORS + record * 64 + bit, 8,
                            get(working, mx, my, base + 32 + bit, 8));
                    }
                }
            }
        }
        return wire;
    }

    /** Parse a wire tile into the working layout used by the encoder and decoder. */
    static byte[] toWorking(byte[] wire) {
        byte[] working = new byte[TILE_SIZE * TILE_SIZE];
        Arrays.fill(working, (byte) 4);
        for (int my = 0; my < 8; my++) {
            for (int mx = 0; mx < 8; mx++) {
                int header = symbolIndex(mx, my, 255);
                working[header] = wire[header];
                if (getRaw(wire, mx, my, PALETTE_FLAG_BIT, 1) != 0) {
                    for (int symbol = 0; symbol < MACRO_DATA_SYMBOLS; symbol++) {
                        int index = symbolIndex(mx, my, symbol);
                        working[index] = wire[index];
                    }
                    continue;
                }
                for (int record = 0; record < 16; record++) {
                    int base = record * RECORD_BITS;
                    for (int field = 0; field < 4; field++) {
                        int value = getSymbol(wire, mx, my, field * 16 + record) << 1
                            | getRaw(wire, mx, my, WIRE_LOW_BITS + field * 16 + record, 1);
                        put(working, mx, my, base + field * 8, 8, value);
                    }
                    putRaw(working, mx, my, 1736 + record * 3, 3,
                        getRaw(wire, mx, my, WIRE_CONTROLS + record * 3, 3));
                    put(working, mx, my, base + 96, 12, getRaw(wire, mx, my, WIRE_SLOPES + record * 12, 12));
                    for (int bit = 0; bit < 64; bit += 8) {
                        put(working, mx, my, base + 32 + bit, 8,
                            getRaw(wire, mx, my, WIRE_SELECTORS + record * 64 + bit, 8));
                    }
                }
            }
        }
        return working;
    }

    /** Block mode (0 detailed, 1 flat, 2 gradient, 3 motion, 4 palette) of a wire tile. */
    static int wireMode(byte[] wire, int blockX, int blockY) {
        int mx = blockX / 4, my = blockY / 4;
        if (getRaw(wire, mx, my, PALETTE_FLAG_BIT, 1) != 0) return 4;
        return getRaw(wire, mx, my, WIRE_CONTROLS + ((blockY & 3) * 4 + (blockX & 3)) * 3 + 1, 2);
    }

    /** Whether a wire block is a residual block (mode 3 with the shadow bit). */
    static boolean wireResidual(byte[] wire, int blockX, int blockY) {
        int mx = blockX / 4, my = blockY / 4;
        int record = (blockY & 3) * 4 + (blockX & 3);
        return wireMode(wire, blockX, blockY) == 3
            && getRaw(wire, mx, my, WIRE_CONTROLS + record * 3, 1) != 0;
    }

    /** Whether a wire motion block carries per-pixel corrections (bit 7 of dy). */
    static boolean wireMotionDetail(byte[] wire, int blockX, int blockY) {
        int mx = blockX / 4, my = blockY / 4;
        int record = (blockY & 3) * 4 + (blockX & 3);
        return wireMode(wire, blockX, blockY) == 3 && !wireResidual(wire, blockX, blockY)
            && (getSymbol(wire, mx, my, 16 + record) & 64) != 0;
    }

    public static boolean isFullscreenEncoded(byte[] bytes) {
        if (bytes == null || bytes.length != TILE_SIZE * TILE_SIZE) return false;
        for (int i = 0; i < 7; i++) {
            if (getSymbol(bytes, i % 8, i / 8, 255) != MAGIC[i]) return false;
        }
        return getSymbol(bytes, 7, 0, 255) == FULLSCREEN_VERSION;
    }

    public static boolean isFullscreenAnchor(byte[] bytes) {
        return isFullscreenEncoded(bytes) && getSymbol(bytes, 7, 1, 255) == 100;
    }

    // Keep all endpoint/chroma precision. Compact modes only approximate luma,
    // by at most one level relative to the existing detailed reconstruction.
    private static void selectBlockMode(byte[] data, int mx, int my, int base,
                                         int min, int max, boolean shadow, int[] selectors) {
        int mode = 0;
        if (max - min <= 2) {
            mode = 1;
        } else {
            double a = selectorLuma(selectors[0], min, max, shadow);
            double b = selectorLuma(selectors[3], min, max, shadow);
            double c = selectorLuma(selectors[12], min, max, shadow);
            double d = selectorLuma(selectors[15], min, max, shadow);
            boolean fits = true;
            for (int y = 0; y < 4 && fits; y++) {
                for (int x = 0; x < 4; x++) {
                    double upper = a + (b - a) * x / 3.0;
                    double lower = c + (d - c) * x / 3.0;
                    double reconstructed = upper + (lower - upper) * y / 3.0;
                    if (Math.abs(reconstructed - selectorLuma(selectors[y * 4 + x], min, max, shadow)) > 1) {
                        fits = false;
                        break;
                    }
                }
            }
            if (fits) mode = 2;
        }
        putRaw(data, mx, my, 1736 + (base / RECORD_BITS) * 3 + 1, 2, mode);
        if (mode == 2) {
            put(data, mx, my, base + 32, 4, selectors[0]);
            put(data, mx, my, base + 36, 4, selectors[3]);
            put(data, mx, my, base + 40, 4, selectors[12]);
            put(data, mx, my, base + 44, 4, selectors[15]);
        } else if (mode == 0) {
            for (int i = 0; i < 16; i++) put(data, mx, my, base + 32 + i * 4, 4, selectors[i]);
        }
        // The shader never reads these slots. Stale values from earlier frames are
        // incompressible noise for packet compression; zeros cost almost nothing.
        if (mode != 0) {
            for (int i = mode == 1 ? 0 : 4; i < 16; i++) put(data, mx, my, base + 32 + i * 4, 4, 0);
        }
    }

    private static double selectorLuma(int selector, int min, int max, boolean shadow) {
        double fraction = selector / 15.0;
        if (shadow) fraction *= fraction;
        return min + (max - min) * fraction;
    }

    private static boolean visuallyEquivalent(byte[] current, byte[] previous,
                                               int macroX, int macroY, int recordBit) {
        int currentMin = get(current, macroX, macroY, recordBit, 8);
        int previousMin = get(previous, macroX, macroY, recordBit, 8);
        int currentMax = get(current, macroX, macroY, recordBit + 8, 8);
        int previousMax = get(previous, macroX, macroY, recordBit + 8, 8);
        double currentCb = get(current, macroX, macroY, recordBit + 16, 8) - 128.0;
        double previousCb = get(previous, macroX, macroY, recordBit + 16, 8) - 128.0;
        double currentCr = get(current, macroX, macroY, recordBit + 24, 8) - 128.0;
        double previousCr = get(previous, macroX, macroY, recordBit + 24, 8) - 128.0;
        int currentDetail = get(current, macroX, macroY, recordBit + 96, 13);
        int previousDetail = get(previous, macroX, macroY, recordBit + 96, 13);
        // Protect dark ramps and high-contrast text/edges
        double tolerance = currentMin < 32 || currentMax - currentMin > 64 ? 1.0 : 3.0;
        if (Math.abs(currentMin - previousMin) > 4 || Math.abs(currentMax - previousMax) > 4
            || Math.abs(currentCb - previousCb) > 3 || Math.abs(currentCr - previousCr) > 3) {
            return false;
        }

        for (int pixel = 0; pixel < 16; pixel++) {
            int x = pixel & 3;
            int y = pixel >> 2;
            double currentY = decodeLuma(current, macroX, macroY, recordBit, pixel,
                currentMin, currentMax, currentDetail);
            double previousY = decodeLuma(previous, macroX, macroY, recordBit, pixel,
                previousMin, previousMax, previousDetail);
            double currentPixelCb = decodeChroma(currentCb, currentDetail, x, y, 0);
            double previousPixelCb = decodeChroma(previousCb, previousDetail, x, y, 0);
            double currentPixelCr = decodeChroma(currentCr, currentDetail, x, y, 6);
            double previousPixelCr = decodeChroma(previousCr, previousDetail, x, y, 6);
            if (Math.abs((currentY + 1.402 * currentPixelCr) - (previousY + 1.402 * previousPixelCr)) > tolerance
                || Math.abs((currentY - 0.344136 * currentPixelCb - 0.714136 * currentPixelCr)
                    - (previousY - 0.344136 * previousPixelCb - 0.714136 * previousPixelCr)) > tolerance
                || Math.abs((currentY + 1.772 * currentPixelCb) - (previousY + 1.772 * previousPixelCb)) > tolerance) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameBlock(byte[] current, byte[] previous,
                                     int macroX, int macroY, int recordBit) {
        if (mode(current, macroX, macroY, recordBit) != mode(previous, macroX, macroY, recordBit)) return false;
        for (int bit = 0; bit < RECORD_BITS; bit += 13) {
            int count = Math.min(13, RECORD_BITS - bit);
            if (get(current, macroX, macroY, recordBit + bit, count)
                != get(previous, macroX, macroY, recordBit + bit, count)) return false;
        }
        return true;
    }

    private static void copyRecord(byte[] source, byte[] target,
                                   int macroX, int macroY, int recordBit) {
        putRaw(target, macroX, macroY, 1736 + (recordBit / RECORD_BITS) * 3 + 1, 2,
            mode(source, macroX, macroY, recordBit));
        for (int bit = 0; bit < RECORD_BITS; bit += 13) {
            int count = Math.min(13, RECORD_BITS - bit);
            put(target, macroX, macroY, recordBit + bit, count,
                get(source, macroX, macroY, recordBit + bit, count));
        }
    }

    private static double decodeLuma(byte[] data, int macroX, int macroY, int recordBit, int pixel,
                                     int min, int max, int detail) {
        int mode = mode(data, macroX, macroY, recordBit);
        if (mode == 1) return (min + max) * 0.5;
        if (mode == 2) {
            boolean shadow = (detail & 4096) != 0;
            double a = selectorLuma(get(data, macroX, macroY, recordBit + 32, 4), min, max, shadow);
            double b = selectorLuma(get(data, macroX, macroY, recordBit + 36, 4), min, max, shadow);
            double c = selectorLuma(get(data, macroX, macroY, recordBit + 40, 4), min, max, shadow);
            double d = selectorLuma(get(data, macroX, macroY, recordBit + 44, 4), min, max, shadow);
            double x = (pixel & 3) / 3.0, y = (pixel >> 2) / 3.0;
            return (a + (b - a) * x) * (1 - y) + (c + (d - c) * x) * y;
        }
        double selector = get(data, macroX, macroY, recordBit + 32 + pixel * 4, 4) / 15.0;
        if ((detail & 4096) != 0) selector *= selector;
        return min + (max - min) * selector;
    }

    private static double decodeChroma(double average, int detail, int x, int y, int shift) {
        int slopeX = signedGradient((detail >> shift) & 7);
        int slopeY = signedGradient((detail >> (shift + 3)) & 7);
        return average + slopeX * (x - 1.5) + slopeY * (y - 1.5);
    }

    private static int signedGradient(int value) {
        return value >= 4 ? value - 8 : value;
    }

    private static boolean selectLumaCurve(int[] luma, int[] shadowSelectors,
                                           int min, int max, int lumaSum) {
        int range = max - min;
        if (range == 0) {
            Arrays.fill(luma, 0);
            return false;
        }
        long linearError = 0;
        long shadowError = 0;
        for (int i = 0; i < 16; i++) {
            int delta = luma[i] - min;
            int linear = (delta * 15 + range / 2) / range;
            int shadow = SHADOW_SELECTOR[range << 8 | delta] & 255;
            shadowSelectors[i] = shadow;
            long linearDifference = delta * 15L - range * linear;
            long shadowDifference = delta * 225L - range * shadow * shadow;
            linearError += linearDifference * linearDifference;
            shadowError += shadowDifference * shadowDifference;
            luma[i] = linear;
        }
        boolean useShadow = lumaSum < 16 * 96L
            && shadowError * 100 < linearError * 225L * 98;
        if (useShadow) System.arraycopy(shadowSelectors, 0, luma, 0, 16);
        return useShadow;
    }

    private static byte[] createShadowSelectors() {
        byte[] selectors = new byte[256 * 256];
        for (int range = 1; range < 256; range++) {
            for (int delta = 0; delta <= range; delta++) {
                selectors[range << 8 | delta] = (byte) Math.min(15,
                    Math.round((float) (Math.sqrt((double) delta / range) * 15)));
            }
        }
        return selectors;
    }

    private static void writeBlock(byte[] result, int macroX, int macroY, int recordBit,
                                   int min, int max,
                                   int cb, int cr) {
        put(result, macroX, macroY, recordBit, 8, min);
        put(result, macroX, macroY, recordBit + 8, 8, max);
        put(result, macroX, macroY, recordBit + 16, 8, cb);
        put(result, macroX, macroY, recordBit + 24, 8, cr);
    }

    private static void encodeDetail(byte[] result, int macroX, int macroY, int recordBit,
                                     double[] cb, double[] cr,
                                     double averageCb, double averageCr, boolean shadowCurve) {
        int cbX = quantizeSlope(slope(cb, true));
        int cbY = quantizeSlope(slope(cb, false));
        int crX = quantizeSlope(slope(cr, true));
        int crY = quantizeSlope(slope(cr, false));
        double flatError = error(cb, averageCb, 0, 0) + error(cr, averageCr, 0, 0);
        double gradientError = error(cb, averageCb, cbX, cbY)
            + error(cr, averageCr, crX, crY);
        boolean useful = gradientError + 4 < flatError * 0.9;
        int detail = shadowCurve ? 4096 : 0;
        if (useful) detail |= (cbX & 7) | ((cbY & 7) << 3)
            | ((crX & 7) << 6) | ((crY & 7) << 9);
        put(result, macroX, macroY, recordBit + 96, 13, detail);
    }

    private static double slope(double[] values, boolean horizontal) {
        double sum = 0;
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                sum += values[y * 4 + x] * ((horizontal ? x : y) - 1.5);
            }
        }
        return sum / 20.0;
    }

    private static int quantizeSlope(double slope) {
        return Math.max(-4, Math.min(3, (int) Math.round(slope)));
    }

    private static double error(double[] values, double average, double slopeX, double slopeY) {
        double sum = 0;
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                double difference = values[y * 4 + x]
                    - average - slopeX * (x - 1.5) - slopeY * (y - 1.5);
                sum += difference * difference;
            }
        }
        return sum;
    }

    public static boolean isEncoded(byte[] bytes) {
        if (bytes == null || bytes.length != TILE_SIZE * TILE_SIZE) return false;
        for (int i = 0; i < MAGIC.length; i++) {
            if (getSymbol(bytes, i % 8, i / 8, 255) != MAGIC[i]) return false;
        }
        return true;
    }

    private static void put(byte[] data, int macroX, int macroY, int bit, int count, int value) {
        int record = bit / RECORD_BITS, field = bit % RECORD_BITS;
        int available = field < 16 ? 16 - field : field < 32 ? 32 - field
            : field < 96 ? 96 - field : field < 108 ? 108 - field : 1;
        int first = Math.min(count, available);
        putRaw(data, macroX, macroY, planeBit(record, field), first, value);
        if (first < count) put(data, macroX, macroY, bit + first, count - first, value >>> first);
    }

    private static int get(byte[] data, int macroX, int macroY, int bit, int count) {
        int record = bit / RECORD_BITS, field = bit % RECORD_BITS;
        int available = field < 16 ? 16 - field : field < 32 ? 32 - field
            : field < 96 ? 96 - field : field < 108 ? 108 - field : 1;
        int first = Math.min(count, available);
        int value = getRaw(data, macroX, macroY, planeBit(record, field), first);
        if (first < count) value |= get(data, macroX, macroY, bit + first, count - first) << first;
        return value;
    }

    private static int planeBit(int record, int field) {
        if (field < 16) return record * 16 + field;
        if (field < 32) return 259 + record * 28 + field - 16;
        if (field < 96) return 707 + record * 64 + field - 32;
        if (field < 108) return 259 + record * 28 + 16 + field - 96;
        return 1736 + record * 3;
    }

    private static int mode(byte[] data, int mx, int my, int base) {
        return getRaw(data, mx, my, 1736 + (base / RECORD_BITS) * 3 + 1, 2);
    }

    private static void putRaw(byte[] data, int macroX, int macroY, int bit, int count, int value) {
        int firstSymbol = bit / 7;
        int shift = bit % 7;
        int symbolCount = (shift + count + 6) / 7;
        int packed = 0;
        for (int i = 0; i < symbolCount; i++) {
            packed |= getSymbol(data, macroX, macroY, firstSymbol + i) << (i * 7);
        }
        int valueMask = (1 << count) - 1;
        int mask = valueMask << shift;
        packed = (packed & ~mask) | (value & valueMask) << shift;
        for (int i = 0; i < symbolCount; i++) {
            setSymbol(data, macroX, macroY, firstSymbol + i, (packed >>> (i * 7)) & 127);
        }
    }

    private static int getRaw(byte[] data, int macroX, int macroY, int bit, int count) {
        int firstSymbol = bit / 7;
        int shift = bit % 7;
        int symbolCount = (shift + count + 6) / 7;
        int packed = 0;
        for (int i = 0; i < symbolCount; i++) {
            packed |= getSymbol(data, macroX, macroY, firstSymbol + i) << (i * 7);
        }
        return (packed >>> shift) & ((1 << count) - 1);
    }

    private static void setSymbol(byte[] data, int macroX, int macroY, int symbol, int value) {
        data[symbolIndex(macroX, macroY, symbol)] = (byte) (value + 4);
    }

    private static int getSymbol(byte[] data, int macroX, int macroY, int symbol) {
        return (data[symbolIndex(macroX, macroY, symbol)] & 255) - 4;
    }

    private static int symbolIndex(int macroX, int macroY, int symbol) {
        return (macroY * MACRO_SIZE + symbol / MACRO_SIZE) * TILE_SIZE
            + macroX * MACRO_SIZE + symbol % MACRO_SIZE;
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}

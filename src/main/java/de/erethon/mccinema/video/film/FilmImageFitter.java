package de.erethon.mccinema.video.film;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentSampleModel;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.util.Arrays;

/** Fits source pictures to the map raster before film quantization. */
final class FilmImageFitter {
    private FilmImageFitter() {}
    public static BufferedImage fit(BufferedImage source, int width, int height,
                                    double zoom, double focusX, double focusY) {
        BufferedImage fitted = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        fitInto(source, fitted, zoom, focusX, focusY);
        return fitted;
    }

    public static int[] fitInto(BufferedImage source, BufferedImage fitted,
                                double zoom, double focusX, double focusY) {
        double scale = Math.min((double) fitted.getWidth() / source.getWidth(),
            (double) fitted.getHeight() / source.getHeight()) * zoom;
        return fitScaledInto(source, fitted, scale, focusX, focusY);
    }

    /** The decoder already applied contain scaling and the saved zoom. */
    static int[] fitPrescaledInto(BufferedImage source, BufferedImage fitted,
                                  double remainingScale, double focusX, double focusY) {
        return fitScaledInto(source, fitted, remainingScale, focusX, focusY);
    }

    private static int[] fitScaledInto(BufferedImage source, BufferedImage fitted,
                                       double scale, double focusX, double focusY) {
        if (fitted.getType() != BufferedImage.TYPE_INT_RGB) {
            throw new IllegalArgumentException("Film target must use TYPE_INT_RGB");
        }
        int width = fitted.getWidth(), height = fitted.getHeight();
        int[] pixels = ((DataBufferInt) fitted.getRaster().getDataBuffer()).getData();
        double targetX = width / 2.0 - source.getWidth() * scale * focusX;
        double targetY = height / 2.0 - source.getHeight() * scale * focusY;
        int integerX = (int) Math.round(targetX), integerY = (int) Math.round(targetY);
        if (Math.abs(scale - 1.0) < 0.000001) {
            copyClipped(source, pixels, width, height, integerX, integerY);
            return pixels;
        }
        Arrays.fill(pixels, 0);
        Graphics2D graphics = fitted.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            AffineTransform placement = new AffineTransform();
            placement.translate(targetX, targetY);
            placement.scale(scale, scale);
            graphics.drawImage(source, placement, null);
        } finally {
            graphics.dispose();
        }
        return pixels;
    }

    private static void copyClipped(BufferedImage source, int[] pixels,
                                    int width, int height, int left, int top) {
        int sourceX = Math.max(0, -left), sourceY = Math.max(0, -top);
        int targetX = Math.max(0, left), targetY = Math.max(0, top);
        int copyWidth = Math.min(source.getWidth() - sourceX, width - targetX);
        int copyHeight = Math.min(source.getHeight() - sourceY, height - targetY);
        if (copyWidth <= 0 || copyHeight <= 0) {
            Arrays.fill(pixels, 0);
            return;
        }
        if (copyWidth < width || copyHeight < height) Arrays.fill(pixels, 0);
        if (!copyUnscaledPixels(source, pixels, width, sourceX, sourceY,
            targetX, targetY, copyWidth, copyHeight)) {
            source.getRGB(sourceX, sourceY, copyWidth, copyHeight,
                pixels, targetY * width + targetX, width);
        }
    }

    private static boolean copyUnscaledPixels(BufferedImage source, int[] target,
                                              int targetWidth, int sourceX, int sourceY,
                                              int targetX, int targetY, int copyWidth, int copyHeight) {
        int sourceWidth = source.getWidth(), sourceHeight = source.getHeight();
        var raster = source.getRaster();
        if (raster.getSampleModelTranslateX() != 0 || raster.getSampleModelTranslateY() != 0) return false;
        if (source.getType() == BufferedImage.TYPE_INT_RGB
            && raster.getDataBuffer() instanceof DataBufferInt buffer
            && raster.getSampleModel() instanceof SinglePixelPackedSampleModel sampleModel
            && sampleModel.getScanlineStride() == sourceWidth
            && buffer.getOffset() == 0 && buffer.getData().length == sourceWidth * sourceHeight) {
            int[] data = buffer.getData();
            for (int y = 0; y < copyHeight; y++) {
                System.arraycopy(data, (sourceY + y) * sourceWidth + sourceX, target,
                    (targetY + y) * targetWidth + targetX, copyWidth);
            }
            return true;
        }
        if (source.getType() == BufferedImage.TYPE_3BYTE_BGR
            && raster.getDataBuffer() instanceof DataBufferByte buffer
            && raster.getSampleModel() instanceof ComponentSampleModel sampleModel
            && sampleModel.getPixelStride() == 3
            && sampleModel.getScanlineStride() >= sourceWidth * 3
            && Arrays.equals(sampleModel.getBandOffsets(), new int[]{2, 1, 0})
            && buffer.getOffset() >= 0 && buffer.getData().length >= buffer.getOffset()
                + (sourceHeight - 1) * sampleModel.getScanlineStride() + sourceWidth * 3) {
            byte[] data = buffer.getData();
            for (int y = 0; y < copyHeight; y++) {
                int sourceOffset = buffer.getOffset() + (sourceY + y) * sampleModel.getScanlineStride()
                    + sourceX * 3;
                int targetOffset = (targetY + y) * targetWidth + targetX;
                for (int x = 0; x < copyWidth; x++) {
                    int blue = data[sourceOffset++] & 255;
                    int green = data[sourceOffset++] & 255;
                    int red = data[sourceOffset++] & 255;
                    target[targetOffset + x] = red << 16 | green << 8 | blue;
                }
            }
            return true;
        }
        return false;
    }

}

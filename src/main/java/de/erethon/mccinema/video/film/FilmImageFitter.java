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
        if (fitted.getType() != BufferedImage.TYPE_INT_RGB) {
            throw new IllegalArgumentException("Film target must use TYPE_INT_RGB");
        }
        int width = fitted.getWidth(), height = fitted.getHeight();
        int[] pixels = ((DataBufferInt) fitted.getRaster().getDataBuffer()).getData();
        double scale = Math.min((double) width / source.getWidth(), (double) height / source.getHeight()) * zoom;
        double targetX = width / 2.0 - source.getWidth() * scale * focusX;
        double targetY = height / 2.0 - source.getHeight() * scale * focusY;
        int integerX = (int) Math.round(targetX), integerY = (int) Math.round(targetY);
        boolean centered = Math.abs(focusX - 0.5) < 0.000001 && Math.abs(focusY - 0.5) < 0.000001;
        if (Math.abs(scale - 1.0) < 0.000001
            && (centered || (Math.abs(targetX - integerX) < 0.000001 && Math.abs(targetY - integerY) < 0.000001))
            && integerX >= 0 && integerY >= 0
            && integerX + source.getWidth() <= width && integerY + source.getHeight() <= height) {
            clearOutside(pixels, width, height, integerX, integerY,
                source.getWidth(), source.getHeight());
            if (!copyUnscaledPixels(source, pixels, width, integerX, integerY)) {
                source.getRGB(0, 0, source.getWidth(), source.getHeight(), pixels,
                    integerY * width + integerX, width);
            }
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

    private static void clearOutside(int[] pixels, int width, int height,
                                     int left, int top, int imageWidth, int imageHeight) {
        Arrays.fill(pixels, 0, top * width, 0);
        Arrays.fill(pixels, (top + imageHeight) * width, height * width, 0);
        int right = left + imageWidth;
        if (left == 0 && right == width) return;
        for (int y = top; y < top + imageHeight; y++) {
            int row = y * width;
            Arrays.fill(pixels, row, row + left, 0);
            Arrays.fill(pixels, row + right, row + width, 0);
        }
    }

    private static boolean copyUnscaledPixels(BufferedImage source, int[] target,
                                              int targetWidth, int offsetX, int offsetY) {
        int sourceWidth = source.getWidth(), sourceHeight = source.getHeight();
        var raster = source.getRaster();
        if (raster.getSampleModelTranslateX() != 0 || raster.getSampleModelTranslateY() != 0) return false;
        if (source.getType() == BufferedImage.TYPE_INT_RGB
            && raster.getDataBuffer() instanceof DataBufferInt buffer
            && raster.getSampleModel() instanceof SinglePixelPackedSampleModel sampleModel
            && sampleModel.getScanlineStride() == sourceWidth
            && buffer.getOffset() == 0 && buffer.getData().length == sourceWidth * sourceHeight) {
            int[] data = buffer.getData();
            for (int y = 0; y < sourceHeight; y++) {
                System.arraycopy(data, y * sourceWidth, target,
                    (offsetY + y) * targetWidth + offsetX, sourceWidth);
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
            for (int y = 0; y < sourceHeight; y++) {
                int sourceOffset = buffer.getOffset() + y * sampleModel.getScanlineStride();
                int targetOffset = (offsetY + y) * targetWidth + offsetX;
                for (int x = 0; x < sourceWidth; x++) {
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

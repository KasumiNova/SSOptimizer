package github.kasuminova.ssoptimizer.common.render.atlas;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.Objects;

/**
 * 顶向下（top-down）紧密排列的 RGBA 原始像素图像，每像素占 4 字节（R、G、B、A）。
 */
public record RawRgbaImage(int width, int height, byte[] rgba) {

    public RawRgbaImage {
        if (width <= 0) {
            throw new IllegalArgumentException("width must be positive: " + width);
        }
        if (height <= 0) {
            throw new IllegalArgumentException("height must be positive: " + height);
        }
        Objects.requireNonNull(rgba, "rgba");
        final int expectedLength = Math.multiplyExact(Math.multiplyExact(width, height), Integer.BYTES);
        if (rgba.length != expectedLength) {
            throw new IllegalArgumentException(
                    "RGBA byte length mismatch: expected=" + expectedLength + ", actual=" + rgba.length);
        }
    }

    /**
     * 将 ARGB 整数数组（0xAARRGGBB）直接转换为 RGBA 字节图像，并将完全透明像素（alpha == 0）归零。
     */
    public static RawRgbaImage fromArgb(final int width, final int height, final int[] argbPixels) {
        if (width <= 0) {
            throw new IllegalArgumentException("width must be positive: " + width);
        }
        if (height <= 0) {
            throw new IllegalArgumentException("height must be positive: " + height);
        }
        Objects.requireNonNull(argbPixels, "argbPixels");
        final int pixelCount = Math.multiplyExact(width, height);
        if (argbPixels.length != pixelCount) {
            throw new IllegalArgumentException(
                    "ARGB pixel count mismatch: expected=" + pixelCount + ", actual=" + argbPixels.length);
        }
        final byte[] rgba = new byte[Math.multiplyExact(pixelCount, Integer.BYTES)];
        for (int i = 0, out = 0; i < pixelCount; i++, out += Integer.BYTES) {
            final int pixel = argbPixels[i];
            final int alpha = pixel >>> 24;
            if (alpha != 0) {
                rgba[out] = (byte) (pixel >>> 16);
                rgba[out + 1] = (byte) (pixel >>> 8);
                rgba[out + 2] = (byte) pixel;
                rgba[out + 3] = (byte) alpha;
            }
        }
        return new RawRgbaImage(width, height, rgba);
    }

    /**
     * 从 {@link BufferedImage} 提取非预乘 RGBA 像素，并将完全透明像素归零。
     */
    public static RawRgbaImage fromBufferedImage(final BufferedImage image) {
        Objects.requireNonNull(image, "image");
        final int width = image.getWidth();
        final int height = image.getHeight();
        final int pixelCount = Math.multiplyExact(width, height);
        if (image.getType() == BufferedImage.TYPE_INT_ARGB
                && image.getRaster().getDataBuffer() instanceof DataBufferInt dataBuffer
                && dataBuffer.getOffset() == 0
                && dataBuffer.getData().length == pixelCount) {
            return fromArgb(width, height, dataBuffer.getData());
        }
        final int[] argb = image.getRGB(0, 0, width, height, null, 0, width);
        return fromArgb(width, height, argb);
    }

}

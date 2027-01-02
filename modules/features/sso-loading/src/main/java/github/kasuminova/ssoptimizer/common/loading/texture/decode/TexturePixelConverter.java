package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.AlphaKind;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureDimensionSupport;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentSampleModel;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.awt.image.SinglePixelPackedSampleModel;
import java.awt.image.WritableRaster;
import java.nio.ByteBuffer;

public final class TexturePixelConverter {

    private static final Color WHITE = Color.white;

    private TexturePixelConverter() {
    }

    public static TexturePixelConversionResult convert(final BufferedImage image) {
        return convertUncached(image);
    }

    private static TexturePixelConversionResult convertUncached(final BufferedImage image) {
        final int width = image.getWidth();
        final int height = image.getHeight();
        final int textureWidth = TextureDimensionSupport.textureDimension(width);
        final int textureHeight = TextureDimensionSupport.textureDimension(height);
        final boolean hasAlpha = image.getColorModel().hasAlpha();
        final int channels = hasAlpha ? 4 : 3;

        final ByteBuffer buffer = DirectBufferPool.allocateGcManaged(textureWidth * textureHeight * channels);
        final int type = image.getType();
        final WritableRaster raster = image.getRaster();

        if ((type == BufferedImage.TYPE_INT_ARGB || type == BufferedImage.TYPE_INT_RGB)
                && raster.getDataBuffer() instanceof DataBufferInt dataBuffer
                && raster.getSampleModel() instanceof SinglePixelPackedSampleModel sampleModel) {
            final int scanlineStride = sampleModel.getScanlineStride();
            final int baseOffset = dataBuffer.getOffset()
                    - raster.getSampleModelTranslateY() * scanlineStride
                    - raster.getSampleModelTranslateX();
            final int[] data = dataBuffer.getData();
            if (scanlineStride >= width && baseOffset >= 0
                    && baseOffset + (long) (height - 1) * scanlineStride + width <= data.length) {
                return convertFromIntArray(data, baseOffset, scanlineStride,
                        width, height, textureWidth, textureHeight, hasAlpha, buffer);
            }
        }

        if ((type == BufferedImage.TYPE_3BYTE_BGR || type == BufferedImage.TYPE_4BYTE_ABGR)
                && raster.getDataBuffer() instanceof DataBufferByte dataBuffer
                && raster.getSampleModel() instanceof ComponentSampleModel sampleModel) {
            final int expectedStride = type == BufferedImage.TYPE_4BYTE_ABGR ? 4 : 3;
            final int[] bandOffsets = sampleModel.getBandOffsets();
            if (sampleModel.getPixelStride() == expectedStride
                    && matchesBgrBandOffsets(bandOffsets, expectedStride == 4)) {
                final int scanlineStride = sampleModel.getScanlineStride();
                final int baseOffset = dataBuffer.getOffset()
                        - raster.getSampleModelTranslateY() * scanlineStride
                        - raster.getSampleModelTranslateX() * expectedStride;
                final byte[] data = dataBuffer.getData();
                if (scanlineStride >= width * expectedStride && baseOffset >= 0
                        && baseOffset + (long) (height - 1) * scanlineStride + (long) width * expectedStride <= data.length) {
                    return convertFromBgrByteArray(data, baseOffset, scanlineStride,
                            width, height, textureWidth, textureHeight, hasAlpha, buffer);
                }
            }
        }

        final int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
        return convertFromIntArray(pixels, 0, width,
                width, height, textureWidth, textureHeight, hasAlpha, buffer);
    }

    private static boolean matchesBgrBandOffsets(final int[] bandOffsets, final boolean withAlpha) {
        if (withAlpha) {
            return bandOffsets.length == 4
                    && bandOffsets[0] == 3
                    && bandOffsets[1] == 2
                    && bandOffsets[2] == 1
                    && bandOffsets[3] == 0;
        }
        return bandOffsets.length == 3
                && bandOffsets[0] == 2
                && bandOffsets[1] == 1
                && bandOffsets[2] == 0;
    }

    private static TexturePixelConversionResult convertFromIntArray(final int[] pixels,
                                                                    final int baseOffset,
                                                                    final int scanlineStride,
                                                                    final int width,
                                                                    final int height,
                                                                    final int textureWidth,
                                                                    final int textureHeight,
                                                                    final boolean hasAlpha,
                                                                    final ByteBuffer buffer) {
        final int channels = hasAlpha ? 4 : 3;
        final byte[] rowBytes = new byte[width * channels];
        final int[] histogramR = new int[256];
        final int[] histogramG = new int[256];
        final int[] histogramB = new int[256];

        long sumR = 0L;
        long sumG = 0L;
        long sumB = 0L;
        int sampledPixels = 0;
        boolean sawTransparentPixel = false;
        boolean sawPartialAlpha = false;

        for (int y = 0; y < height; y++) {
            final int srcRow = baseOffset + (height - 1 - y) * scanlineStride;
            int out = 0;

            if (hasAlpha) {
                for (int x = 0; x < width; x++) {
                    final int argb = pixels[srcRow + x];
                    final int alpha = (argb >>> 24) & 0xFF;
                    if (alpha == 0) {
                        sawTransparentPixel = true;
                        rowBytes[out] = 0;
                        rowBytes[out + 1] = 0;
                        rowBytes[out + 2] = 0;
                        rowBytes[out + 3] = 0;
                        out += 4;
                        continue;
                    }
                    if (alpha != 255) {
                        sawPartialAlpha = true;
                    }

                    final int red = (argb >>> 16) & 0xFF;
                    final int green = (argb >>> 8) & 0xFF;
                    final int blue = argb & 0xFF;

                    rowBytes[out] = (byte) red;
                    rowBytes[out + 1] = (byte) green;
                    rowBytes[out + 2] = (byte) blue;
                    rowBytes[out + 3] = (byte) alpha;
                    out += 4;

                    sumR += red;
                    sumG += green;
                    sumB += blue;
                    histogramR[red]++;
                    histogramG[green]++;
                    histogramB[blue]++;
                    sampledPixels++;
                }
            } else {
                for (int x = 0; x < width; x++) {
                    final int rgb = pixels[srcRow + x];
                    final int red = (rgb >>> 16) & 0xFF;
                    final int green = (rgb >>> 8) & 0xFF;
                    final int blue = rgb & 0xFF;

                    rowBytes[out] = (byte) red;
                    rowBytes[out + 1] = (byte) green;
                    rowBytes[out + 2] = (byte) blue;
                    out += 3;

                    sumR += red;
                    sumG += green;
                    sumB += blue;
                    histogramR[red]++;
                    histogramG[green]++;
                    histogramB[blue]++;
                    sampledPixels++;
                }
            }

            buffer.position(y * textureWidth * channels);
            buffer.put(rowBytes);
        }

        return finishConversion(buffer, textureWidth, textureHeight, hasAlpha,
                sawTransparentPixel, sawPartialAlpha, sampledPixels,
                sumR, sumG, sumB, histogramR, histogramG, histogramB);
    }

    private static TexturePixelConversionResult convertFromBgrByteArray(final byte[] data,
                                                                        final int baseOffset,
                                                                        final int scanlineStride,
                                                                        final int width,
                                                                        final int height,
                                                                        final int textureWidth,
                                                                        final int textureHeight,
                                                                        final boolean hasAlpha,
                                                                        final ByteBuffer buffer) {
        final int channels = hasAlpha ? 4 : 3;
        final byte[] rowBytes = new byte[width * channels];
        final int[] histogramR = new int[256];
        final int[] histogramG = new int[256];
        final int[] histogramB = new int[256];

        long sumR = 0L;
        long sumG = 0L;
        long sumB = 0L;
        int sampledPixels = 0;
        boolean sawTransparentPixel = false;
        boolean sawPartialAlpha = false;

        for (int y = 0; y < height; y++) {
            int src = baseOffset + (height - 1 - y) * scanlineStride;
            int out = 0;

            if (hasAlpha) {
                for (int x = 0; x < width; x++) {
                    final int alpha = data[src] & 0xFF;
                    if (alpha == 0) {
                        sawTransparentPixel = true;
                        rowBytes[out] = 0;
                        rowBytes[out + 1] = 0;
                        rowBytes[out + 2] = 0;
                        rowBytes[out + 3] = 0;
                        src += 4;
                        out += 4;
                        continue;
                    }
                    if (alpha != 255) {
                        sawPartialAlpha = true;
                    }

                    final int blue = data[src + 1] & 0xFF;
                    final int green = data[src + 2] & 0xFF;
                    final int red = data[src + 3] & 0xFF;

                    rowBytes[out] = (byte) red;
                    rowBytes[out + 1] = (byte) green;
                    rowBytes[out + 2] = (byte) blue;
                    rowBytes[out + 3] = (byte) alpha;
                    src += 4;
                    out += 4;

                    sumR += red;
                    sumG += green;
                    sumB += blue;
                    histogramR[red]++;
                    histogramG[green]++;
                    histogramB[blue]++;
                    sampledPixels++;
                }
            } else {
                for (int x = 0; x < width; x++) {
                    final int blue = data[src] & 0xFF;
                    final int green = data[src + 1] & 0xFF;
                    final int red = data[src + 2] & 0xFF;

                    rowBytes[out] = (byte) red;
                    rowBytes[out + 1] = (byte) green;
                    rowBytes[out + 2] = (byte) blue;
                    src += 3;
                    out += 3;

                    sumR += red;
                    sumG += green;
                    sumB += blue;
                    histogramR[red]++;
                    histogramG[green]++;
                    histogramB[blue]++;
                    sampledPixels++;
                }
            }

            buffer.position(y * textureWidth * channels);
            buffer.put(rowBytes);
        }

        return finishConversion(buffer, textureWidth, textureHeight, hasAlpha,
                sawTransparentPixel, sawPartialAlpha, sampledPixels,
                sumR, sumG, sumB, histogramR, histogramG, histogramB);
    }

    private static TexturePixelConversionResult finishConversion(final ByteBuffer buffer,
                                                                 final int textureWidth,
                                                                 final int textureHeight,
                                                                 final boolean hasAlpha,
                                                                 final boolean sawTransparentPixel,
                                                                 final boolean sawPartialAlpha,
                                                                 final int sampledPixels,
                                                                 final long sumR,
                                                                 final long sumG,
                                                                 final long sumB,
                                                                 final int[] histogramR,
                                                                 final int[] histogramG,
                                                                 final int[] histogramB) {
        buffer.position(0);
        buffer.limit(buffer.capacity());

        final AlphaKind alphaKind = alphaKindOf(hasAlpha, sawTransparentPixel, sawPartialAlpha);

        if (sampledPixels == 0) {
            return new TexturePixelConversionResult(buffer, textureWidth, textureHeight,
                    WHITE, WHITE, WHITE, alphaKind);
        }

        final Color averageColor = new Color(
                clampChannel((int) (sumR / sampledPixels)),
                clampChannel((int) (sumG / sampledPixels)),
                clampChannel((int) (sumB / sampledPixels)),
                255);

        final float halfThreshold = sampledPixels * 0.5f;
        final Color upperHalfColor = new Color(
                clampChannel(percentileFromHigh(histogramR, halfThreshold)),
                clampChannel(percentileFromHigh(histogramG, halfThreshold)),
                clampChannel(percentileFromHigh(histogramB, halfThreshold)),
                255);

        final Color lowerHalfColor = new Color(
                clampChannel(percentileFromLow(histogramR, halfThreshold)),
                clampChannel(percentileFromLow(histogramG, halfThreshold)),
                clampChannel(percentileFromLow(histogramB, halfThreshold)),
                255);

        return new TexturePixelConversionResult(buffer, textureWidth, textureHeight,
                averageColor, upperHalfColor, lowerHalfColor, alphaKind);
    }

    static AlphaKind alphaKindOf(final boolean hasAlphaChannel,
                                 final boolean sawTransparentPixel,
                                 final boolean sawPartialAlpha) {
        if (!hasAlphaChannel) {
            return AlphaKind.OPAQUE;
        }
        if (sawPartialAlpha) {
            return AlphaKind.FULL;
        }
        return sawTransparentPixel ? AlphaKind.BINARY : AlphaKind.OPAQUE;
    }

    private static int percentileFromLow(final int[] histogram, final float threshold) {
        float accumulated = 0.0f;
        for (int i = 0; i <= 255; i++) {
            accumulated += histogram[i];
            if (accumulated >= threshold) {
                return i;
            }
        }
        return 0;
    }

    private static int percentileFromHigh(final int[] histogram, final float threshold) {
        float accumulated = 0.0f;
        for (int i = 255; i >= 0; i--) {
            float contribution = histogram[i];
            if (accumulated + contribution >= threshold) {
                return i;
            }
            accumulated += contribution;
        }
        return 0;
    }

    private static int clampChannel(final int value) {
        return Math.max(0, Math.min(255, value));
    }

}

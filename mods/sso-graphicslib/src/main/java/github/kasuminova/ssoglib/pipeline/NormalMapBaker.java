package github.kasuminova.ssoglib.pipeline;

import org.jspecify.annotations.Nullable;

import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferByte;

public final class NormalMapBaker {

    private static final int     KERNEL_RADIUS = 15;
    private static final int     KERNEL_LENGTH = KERNEL_RADIUS + 1;
    private static final float[] BLUR_KERNEL   = createBlurKernel();
    private static final double  RMS_TARGET    = Math.sqrt(3.0) / 6.0;
    private static final double  SOBEL_DZ      = 0.133333;

    public static final class ScratchBuffers {

        private float[] heightMap   = new float[0];
        private float[] blurMap     = new float[0];
        private float[] xFade       = new float[0];
        private float[] yFade       = new float[0];
        private int[]   argbScratch = new int[0];

        float[] ensureHeightMap(int pixels) {
            if (heightMap.length < pixels) {
                heightMap = new float[pixels];
            }
            return heightMap;
        }

        float[] ensureBlurMap(int pixels) {
            if (blurMap.length < pixels) {
                blurMap = new float[pixels];
            }
            return blurMap;
        }

        float[] ensureXFade(int width) {
            if (xFade.length < width) {
                xFade = new float[width];
            }
            return xFade;
        }

        float[] ensureYFade(int height) {
            if (yFade.length < height) {
                yFade = new float[height];
            }
            return yFade;
        }

        int[] ensureArgb(int pixels) {
            if (argbScratch.length < pixels) {
                argbScratch = new int[pixels];
            }
            return argbScratch;
        }

    }

    private NormalMapBaker() {
    }

    public static byte[] extractRgba(BufferedImage image, @Nullable ScratchBuffers scratch) {
        int width = image.getWidth();
        int height = image.getHeight();
        int pixels = Math.multiplyExact(width, height);
        byte[] rgba = new byte[Math.multiplyExact(pixels, 4)];

        int type = image.getType();
        if (type == BufferedImage.TYPE_4BYTE_ABGR) {
            DataBuffer buffer = image.getRaster().getDataBuffer();
            if (buffer instanceof DataBufferByte byteBuffer) {
                byte[] src = byteBuffer.getData();
                if (src.length >= rgba.length) {
                    for (int i = 0; i < rgba.length; i += 4) {
                        rgba[i] = src[i + 3];
                        rgba[i + 1] = src[i + 2];
                        rgba[i + 2] = src[i + 1];
                        rgba[i + 3] = src[i];
                    }
                    return rgba;
                }
            }
        } else if (type == BufferedImage.TYPE_3BYTE_BGR) {
            DataBuffer buffer = image.getRaster().getDataBuffer();
            if (buffer instanceof DataBufferByte byteBuffer) {
                byte[] src = byteBuffer.getData();
                if (src.length >= pixels * 3) {
                    int s = 0;
                    for (int d = 0; d < rgba.length; d += 4) {
                        rgba[d] = src[s + 2];
                        rgba[d + 1] = src[s + 1];
                        rgba[d + 2] = src[s];
                        rgba[d + 3] = (byte) 0xFF;
                        s += 3;
                    }
                    return rgba;
                }
            }
        }

        int[] argb = scratch != null ? scratch.ensureArgb(pixels) : new int[pixels];
        image.getRGB(0, 0, width, height, argb, 0, width);
        for (int i = 0; i < pixels; i++) {
            int p = argb[i];
            int d = i * 4;
            rgba[d] = (byte) (p >>> 16);
            rgba[d + 1] = (byte) (p >>> 8);
            rgba[d + 2] = (byte) p;
            rgba[d + 3] = (byte) (p >>> 24);
        }
        return rgba;
    }

    public static byte[] bakeRgba(int width, int height, byte @Nullable [] sourceRgba, @Nullable ScratchBuffers scratch) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid image dimensions: " + width + "x" + height);
        }
        int pixels = Math.multiplyExact(width, height);
        int expectedBytes = Math.multiplyExact(pixels, 4);
        if (sourceRgba == null || sourceRgba.length < expectedBytes) {
            throw new IllegalArgumentException("Source RGBA buffer too small for " + width + "x" + height);
        }

        float[] heightMap = scratch != null ? scratch.ensureHeightMap(pixels) : new float[pixels];
        float[] blurMap = scratch != null ? scratch.ensureBlurMap(pixels) : new float[pixels];
        float[] xFade = scratch != null ? scratch.ensureXFade(width) : new float[width];
        float[] yFade = scratch != null ? scratch.ensureYFade(height) : new float[height];
        byte[] outputRgba = new byte[expectedBytes];

        double avgLuminosity = 0.0;
        double pixelWeight = 0.0;
        for (int i = 0; i < pixels; i++) {
            int p = i * 4;
            byte alphaByte = sourceRgba[p + 3];
            outputRgba[p + 3] = alphaByte;
            double alpha = (alphaByte & 0xFF) * (1.0 / 255.0);
            double red = ((sourceRgba[p] & 0xFF) * (1.0 / 255.0)) * alpha;
            double green = ((sourceRgba[p + 1] & 0xFF) * (1.0 / 255.0)) * alpha;
            double blue = ((sourceRgba[p + 2] & 0xFF) * (1.0 / 255.0)) * alpha;
            double lum = Math.sqrt((0.299 * red * red) + (0.587 * green * green) + (0.114 * blue * blue));
            if (lum > 1.0) {
                lum = 1.0;
            }
            heightMap[i] = (float) lum;
            avgLuminosity += lum;
            pixelWeight += alpha;
        }

        if (pixelWeight > 1E-6) {
            avgLuminosity /= pixelWeight;
        }
        double heightExponent = 1.0;
        if (avgLuminosity > 1E-6 && avgLuminosity < 1.0 - 1E-9) {
            heightExponent = Math.log(0.5) / Math.log(avgLuminosity);
        }

        if (Math.abs(heightExponent - 1.0) > 1E-9) {
            avgLuminosity = 0.0;
            for (int i = 0; i < pixels; i++) {
                double powered = Math.pow(heightMap[i], heightExponent);
                heightMap[i] = (float) powered;
                avgLuminosity += powered;
            }
        } else {
            avgLuminosity = 0.0;
            for (int i = 0; i < pixels; i++) {
                avgLuminosity += heightMap[i];
            }
        }

        if (pixelWeight > 1E-6) {
            avgLuminosity /= pixelWeight;
        }

        double rmsContrast = 0.0;
        for (int i = 0; i < pixels; i++) {
            double alpha = (outputRgba[i * 4 + 3] & 0xFF) * (1.0 / 255.0);
            double deviation = heightMap[i] - avgLuminosity;
            rmsContrast += deviation * deviation * alpha;
        }

        double heightMult = 1.0;
        if (pixelWeight > 1E-6) {
            rmsContrast = Math.sqrt(rmsContrast / pixelWeight);
            if (rmsContrast > 1E-9) {
                heightMult = RMS_TARGET / rmsContrast;
            }
        }
        double heightBias = 0.5 - (avgLuminosity * heightMult);

        if (width == 1) {
            xFade[0] = 1.0f;
        } else {
            double invW = 1.0 / (width - 1);
            for (int x = 0; x < width; x++) {
                double xRatio = ((width - 1) - x) * invW;
                xFade[x] = (float) Math.sqrt(1.0 - (1.75 * Math.abs(xRatio - 0.5)));
            }
        }
        if (height == 1) {
            yFade[0] = 1.0f;
        } else {
            double invH = 1.0 / (height - 1);
            for (int y = 0; y < height; y++) {
                double yRatio = ((height - 1) - y) * invH;
                yFade[y] = (float) Math.sqrt(1.0 - Math.abs(yRatio - 0.5));
            }
        }

        float multF = (float) heightMult;
        float biasF = (float) heightBias;
        float inv175 = 1.0f / 1.75f;
        for (int y = 0; y < height; y++) {
            float yf = yFade[y];
            int row = y * width;
            for (int x = 0; x < width; x++) {
                float cf = xFade[x] * yf;
                float hVal = heightMap[row + x];
                heightMap[row + x] = ((((hVal * multF) + biasF) * cf) + (cf - 0.25f)) * inv175;
            }
        }

        horizontalBlur(heightMap, blurMap, width, height);
        verticalBlur(blurMap, heightMap, width, height);
        sobelToNormals(heightMap, outputRgba, width, height);
        return outputRgba;
    }

    private static void horizontalBlur(float[] src, float[] dst, int width, int height) {
        float k0 = BLUR_KERNEL[0];
        int lastX = width - 1;
        int fastStart = Math.min(KERNEL_RADIUS, width);
        int fastEnd = Math.max(fastStart, width - KERNEL_RADIUS);

        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < fastStart; x++) {
                float sum = src[row + x] * k0;
                for (int i = 1; i < KERNEL_LENGTH; i++) {
                    int x1 = x - i;
                    if (x1 < 0) {
                        x1 = 0;
                    }
                    int x2 = x + i;
                    if (x2 > lastX) {
                        x2 = lastX;
                    }
                    sum += (src[row + x1] + src[row + x2]) * BLUR_KERNEL[i];
                }
                dst[row + x] = sum;
            }
            for (int x = fastStart; x < fastEnd; x++) {
                int idx = row + x;
                float sum = src[idx] * k0;
                for (int i = 1; i < KERNEL_LENGTH; i++) {
                    sum += (src[idx - i] + src[idx + i]) * BLUR_KERNEL[i];
                }
                dst[idx] = sum;
            }
            for (int x = fastEnd; x < width; x++) {
                float sum = src[row + x] * k0;
                for (int i = 1; i < KERNEL_LENGTH; i++) {
                    int x1 = x - i;
                    if (x1 < 0) {
                        x1 = 0;
                    }
                    int x2 = x + i;
                    if (x2 > lastX) {
                        x2 = lastX;
                    }
                    sum += (src[row + x1] + src[row + x2]) * BLUR_KERNEL[i];
                }
                dst[row + x] = sum;
            }
        }
    }

    private static void verticalBlur(float[] src, float[] dst, int width, int height) {
        float k0 = BLUR_KERNEL[0];
        int lastY = height - 1;
        for (int y = 0; y < height; y++) {
            int dstRow = y * width;
            for (int x = 0; x < width; x++) {
                dst[dstRow + x] = src[dstRow + x] * k0;
            }
            for (int i = 1; i < KERNEL_LENGTH; i++) {
                int y1 = y - i;
                if (y1 < 0) {
                    y1 = 0;
                }
                int y2 = y + i;
                if (y2 > lastY) {
                    y2 = lastY;
                }
                int row1 = y1 * width;
                int row2 = y2 * width;
                float ki = BLUR_KERNEL[i];
                for (int x = 0; x < width; x++) {
                    dst[dstRow + x] += (src[row1 + x] + src[row2 + x]) * ki;
                }
            }
        }
    }

    private static void sobelToNormals(float[] heightMap, byte[] outputRgba, int width, int height) {
        int lastX = width - 1;
        int lastY = height - 1;
        double dzSq = SOBEL_DZ * SOBEL_DZ;

        for (int y = 0; y < height; y++) {
            int rowM1 = (y > 0 ? y - 1 : 0) * width;
            int row0 = y * width;
            int rowP1 = (y < lastY ? y + 1 : lastY) * width;
            for (int x = 0; x < width; x++) {
                int xm1 = x > 0 ? x - 1 : 0;
                int xp1 = x < lastX ? x + 1 : lastX;

                double tl = heightMap[rowM1 + xm1];
                double l = heightMap[row0 + xm1];
                double bl = heightMap[rowP1 + xm1];
                double t = heightMap[rowM1 + x];
                double b = heightMap[rowP1 + x];
                double tr = heightMap[rowM1 + xp1];
                double r = heightMap[row0 + xp1];
                double br = heightMap[rowP1 + xp1];

                double dx = tl + (l * 2.0) + bl - tr - (r * 2.0) - br;
                double dy = tl + (t * 2.0) + tr - bl - (b * 2.0) - br;
                double invLen = 1.0 / Math.sqrt((dx * dx) + (dy * dy) + dzSq);

                int outIdx = (row0 + x) * 4;
                outputRgba[outIdx] = packNormalComponent((float) (dx * invLen));
                outputRgba[outIdx + 1] = packNormalComponent((float) (dy * invLen));
                outputRgba[outIdx + 2] = packNormalComponent((float) (SOBEL_DZ * invLen));
            }
        }
    }

    private static byte packNormalComponent(float component) {
        int value = Math.round((0.5f + (0.5f * component)) * 255.0f);
        if (value < 0) {
            return 0;
        }
        if (value > 255) {
            return (byte) 255;
        }
        return (byte) value;
    }

    private static float[] createBlurKernel() {
        double[] raw = new double[KERNEL_LENGTH];
        double sum = 0.0;
        for (int i = 0; i < KERNEL_LENGTH; i++) {
            double denom = (i + 1.0) * (i + 1.0);
            raw[i] = 1.0 / denom;
            sum += (i == 0) ? raw[i] : raw[i] * 2.0;
        }
        float[] normalized = new float[KERNEL_LENGTH];
        for (int i = 0; i < KERNEL_LENGTH; i++) {
            normalized[i] = (float) (raw[i] / sum);
        }
        return normalized;
    }

}

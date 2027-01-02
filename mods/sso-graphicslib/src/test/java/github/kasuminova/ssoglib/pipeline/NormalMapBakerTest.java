package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NormalMapBakerTest {

    @Test
    void matchesReferenceDoubleAlgorithmWithinOneLsb() {
        int w = 47;
        int h = 53;
        byte[] src = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                double dx = (x - w * 0.5) / (w * 0.45);
                double dy = (y - h * 0.5) / (h * 0.45);
                double dist = Math.sqrt(dx * dx + dy * dy);
                if (dist > 1.0) {
                    src[i] = 0;
                    src[i + 1] = 0;
                    src[i + 2] = 0;
                    src[i + 3] = 0;
                } else {
                    int ridge = (int) Math.round(90 + 130 * (1.0 - dist) + 25 * Math.sin(x * 0.4) * Math.cos(y * 0.3));
                    src[i] = (byte) Math.max(0, Math.min(255, ridge));
                    src[i + 1] = (byte) Math.max(0, Math.min(255, ridge - 15));
                    src[i + 2] = (byte) Math.max(0, Math.min(255, ridge + 10));
                    src[i + 3] = (byte) (dist > 0.9 ? 160 : 255);
                }
            }
        }

        byte[] actual = NormalMapBaker.bakeRgba(w, h, src, new NormalMapBaker.ScratchBuffers());
        byte[] expected = referenceBakeDouble(w, h, src);

        int maxRgbDiff = 0;
        for (int i = 0; i < w * h; i++) {
            int p = i * 4;
            assertEquals(src[p + 3], actual[p + 3], "Alpha channel must be preserved exactly");
            for (int c = 0; c < 3; c++) {
                int diff = Math.abs((actual[p + c] & 0xFF) - (expected[p + c] & 0xFF));
                if (diff > maxRgbDiff) {
                    maxRgbDiff = diff;
                }
            }
        }
        assertTrue(maxRgbDiff <= 1, "Expected <= 1 LSB diff against double reference, got " + maxRgbDiff);
    }

    @Test
    void handlesDegenerateOneByOneAndUniformImagesWithoutNan() {
        byte[] onePx = new byte[] {(byte) 200, (byte) 150, (byte) 100, (byte) 220};
        byte[] oneOut = NormalMapBaker.bakeRgba(1, 1, onePx, null);
        assertEquals(128, oneOut[0] & 0xFF);
        assertEquals(128, oneOut[1] & 0xFF);
        assertEquals(255, oneOut[2] & 0xFF);
        assertEquals(220, oneOut[3] & 0xFF);

        byte[] uniform = new byte[8 * 8 * 4];
        for (int i = 0; i < uniform.length; i += 4) {
            uniform[i] = (byte) 128;
            uniform[i + 1] = (byte) 128;
            uniform[i + 2] = (byte) 128;
            uniform[i + 3] = (byte) 255;
        }
        byte[] uniformOut = NormalMapBaker.bakeRgba(8, 8, uniform, null);
        for (int i = 0; i < 64; i++) {
            int z = uniformOut[i * 4 + 2] & 0xFF;
            assertTrue(z >= 128, "Normal Z component must remain positive");
        }
    }

    @Test
    void extractRgbaConsistentAcrossBufferedImageFormats() {
        int w = 5;
        int h = 4;
        BufferedImage abgr = new BufferedImage(w, h, BufferedImage.TYPE_4BYTE_ABGR);
        BufferedImage argb = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        byte[] abgrData = ((DataBufferByte) abgr.getRaster().getDataBuffer()).getData();

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = (x * 40 + 10) & 0xFF;
                int g = (y * 50 + 20) & 0xFF;
                int b = ((x + y) * 30 + 30) & 0xFF;
                int a = 255;
                int idx = (y * w + x) * 4;
                abgrData[idx] = (byte) a;
                abgrData[idx + 1] = (byte) b;
                abgrData[idx + 2] = (byte) g;
                abgrData[idx + 3] = (byte) r;
                argb.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }

        byte[] fromAbgr = NormalMapBaker.extractRgba(abgr, null);
        byte[] fromArgb = NormalMapBaker.extractRgba(argb, null);
        assertArrayEquals(fromArgb, fromAbgr);
    }

    private static byte[] referenceBakeDouble(int w, int h, byte[] src) {
        double[] kernel = new double[16];
        double kSum = 0.0;
        for (int i = 0; i < 16; i++) {
            kernel[i] = 1.0 / ((i + 1.0) * (i + 1.0));
            kSum += (i == 0) ? kernel[i] : kernel[i] * 2.0;
        }
        for (int i = 0; i < 16; i++) {
            kernel[i] /= kSum;
        }

        double[][] heightMap = new double[w][h];
        double avgLum = 0.0;
        double pw = 0.0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = (y * w + x) * 4;
                double a = (src[p + 3] & 0xFF) / 255.0;
                double r = ((src[p] & 0xFF) / 255.0) * a;
                double g = ((src[p + 1] & 0xFF) / 255.0) * a;
                double b = ((src[p + 2] & 0xFF) / 255.0) * a;
                heightMap[x][y] = Math.max(0.0, Math.min(1.0, Math.sqrt(0.299 * r * r + 0.587 * g * g + 0.114 * b * b)));
                avgLum += heightMap[x][y];
                pw += a;
            }
        }
        if (pw > 1E-6) {
            avgLum /= pw;
        }
        double exp = avgLum > 1E-6 ? Math.log(0.5) / Math.log(avgLum) : 1.0;
        avgLum = 0.0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                heightMap[x][y] = Math.pow(heightMap[x][y], exp);
                avgLum += heightMap[x][y];
            }
        }
        if (pw > 1E-6) {
            avgLum /= pw;
        }
        double rms = 0.0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double a = (src[(y * w + x) * 4 + 3] & 0xFF) / 255.0;
                double dev = heightMap[x][y] - avgLum;
                rms += dev * dev * a;
            }
        }
        double mult = 1.0;
        if (pw > 1E-6) {
            rms = Math.sqrt(rms / pw);
            mult = (Math.sqrt(3.0) / 6.0) / rms;
        }
        double bias = 0.5 - avgLum * mult;
        for (int y = 0; y < h; y++) {
            double yr = (double) ((h - 1) - y) / (double) (h - 1);
            for (int x = 0; x < w; x++) {
                double xr = (double) ((w - 1) - x) / (double) (w - 1);
                double cf = Math.sqrt(1.0 - 1.75 * Math.abs(xr - 0.5)) * Math.sqrt(1.0 - Math.abs(yr - 0.5));
                heightMap[x][y] = ((((heightMap[x][y] * mult) + bias) * cf) + (cf - 0.25)) / 1.75;
            }
        }
        double[][] blur = new double[w][h];
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                blur[x][y] = heightMap[x][y] * kernel[0];
                for (int i = 1; i < 16; i++) {
                    blur[x][y] += heightMap[Math.max(0, x - i)][y] * kernel[i];
                    blur[x][y] += heightMap[Math.min(w - 1, x + i)][y] * kernel[i];
                }
            }
        }
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                heightMap[x][y] = blur[x][y] * kernel[0];
                for (int i = 1; i < 16; i++) {
                    heightMap[x][y] += blur[x][Math.max(0, y - i)] * kernel[i];
                    heightMap[x][y] += blur[x][Math.min(h - 1, y + i)] * kernel[i];
                }
            }
        }
        byte[] out = new byte[w * h * 4];
        double dz = 0.133333;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = (y * w + x) * 4;
                double tl = heightMap[Math.max(0, x - 1)][Math.max(0, y - 1)];
                double l = heightMap[Math.max(0, x - 1)][y];
                double bl = heightMap[Math.max(0, x - 1)][Math.min(h - 1, y + 1)];
                double t = heightMap[x][Math.max(0, y - 1)];
                double b = heightMap[x][Math.min(h - 1, y + 1)];
                double tr = heightMap[Math.min(w - 1, x + 1)][Math.max(0, y - 1)];
                double r = heightMap[Math.min(w - 1, x + 1)][y];
                double br = heightMap[Math.min(w - 1, x + 1)][Math.min(h - 1, y + 1)];
                double dx = tl + l * 2.0 + bl - tr - r * 2.0 - br;
                double dy = tl + t * 2.0 + tr - bl - b * 2.0 - br;
                double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                out[p] = (byte) Math.max(0, Math.min(255, Math.round((0.5f + 0.5f * (float) (dx / len)) * 255f)));
                out[p + 1] = (byte) Math.max(0, Math.min(255, Math.round((0.5f + 0.5f * (float) (dy / len)) * 255f)));
                out[p + 2] = (byte) Math.max(0, Math.min(255, Math.round((0.5f + 0.5f * (float) (dz / len)) * 255f)));
                out[p + 3] = src[p + 3];
            }
        }
        return out;
    }

}

package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SpriteQuadMathTest {

    @Test
    void computesUnrotatedAndRotatedCenteredQuadCorners() {
        float[] out = new float[8];
        SpriteQuadMath.computeCenteredQuadCorners(100f, 50f, 20f, 10f, -1f, -1f, 0f, out);
        assertEquals(90f, out[0], 1e-4f);
        assertEquals(45f, out[1], 1e-4f);
        assertEquals(110f, out[2], 1e-4f);
        assertEquals(45f, out[3], 1e-4f);
        assertEquals(110f, out[4], 1e-4f);
        assertEquals(55f, out[5], 1e-4f);
        assertEquals(90f, out[6], 1e-4f);
        assertEquals(55f, out[7], 1e-4f);

        SpriteQuadMath.computeCenteredQuadCorners(0f, 0f, 20f, 10f, 10f, 5f, 90f, out);
        assertEquals(5f, out[0], 1e-4f);
        assertEquals(-10f, out[1], 1e-4f);
        assertEquals(5f, out[2], 1e-4f);
        assertEquals(10f, out[3], 1e-4f);
        assertEquals(-5f, out[4], 1e-4f);
        assertEquals(10f, out[5], 1e-4f);
        assertEquals(-5f, out[6], 1e-4f);
        assertEquals(-10f, out[7], 1e-4f);
    }

    @Test
    void normalMatrixMatchesOriginal2dTangentFormula() {
        float[] mat = new float[4];
        float[] angles = {0f, 37.5f, -123.4f, 270f};
        float[] flips = {1f, -1f};
        float vx = 0.35f;
        float vy = -0.62f;

        for (float angle : angles) {
            for (float flipH : flips) {
                for (float flipV : flips) {
                    SpriteQuadMath.computeNormalMatrix2x2(angle, flipH, flipV, mat);
                    float gotX = vx * mat[0] + vy * mat[1];
                    float gotY = vx * mat[2] + vy * mat[3];

                    float cs = (float) Math.cos(angle * -0.0174533f);
                    float sn = (float) Math.sin(angle * -0.0174533f);
                    float fx = vx * flipH;
                    float fy = vy * flipV;
                    float expX = fx * cs - fy * sn;
                    float expY = fx * sn + fy * cs;

                    assertEquals(expX, gotX, 1e-5f);
                    assertEquals(expY, gotY, 1e-5f);
                }
            }
        }
    }

    @Test
    void packsAndUnpacksTextureSlotsLosslesslyThroughFloat() {
        int[] baseVals = {0, 1, 7, 15};
        int[] optVals = {-1, 0, 5, 15};
        for (int b : baseVals) {
            for (int m : optVals) {
                for (int n : optVals) {
                    for (int s : optVals) {
                        int packed = SpriteQuadMath.packTextureSlots(b, m, n, s);
                        int roundTrip = (int) ((float) packed + 0.5f);
                        assertEquals(b, roundTrip & 15);
                        assertEquals(m, ((roundTrip >> 4) & 31) - 1);
                        assertEquals(n, ((roundTrip >> 9) & 31) - 1);
                        assertEquals(s, ((roundTrip >> 14) & 31) - 1);
                    }
                }
            }
        }
    }
}

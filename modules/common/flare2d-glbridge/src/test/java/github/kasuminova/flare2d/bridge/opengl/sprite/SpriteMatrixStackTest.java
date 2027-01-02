package github.kasuminova.flare2d.bridge.opengl.sprite;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpriteMatrixStackTest {

    private static final float EPS = 1e-4f;

    @Test
    void identityAndDefaultCenterMatchVanillaSpriteCorners() {
        SpriteMatrixStack stack = new SpriteMatrixStack();
        float[] basis = new float[6];
        stack.computeSpriteBasis(10f, 20f, 30f, 40f, 15f, 20f, 0f, basis);

        float[] corners = cornersFromBasis(basis);
        assertCornersEqual(new float[] {
                10f, 20f,
                10f, 60f,
                40f, 60f,
                40f, 20f
        }, corners);
    }

    @Test
    void explicitNegativeOneCenterIsNotMisinterpretedAsDefaultCenter() {
        SpriteMatrixStack stack = new SpriteMatrixStack();
        float[] basis = new float[6];
        // 局部中心坐标正好为 (-1.0f, -1.0f)（例如 renderRegion 偏移后产生）必须按真实像素枢轴计算。
        float x = 10f;
        float y = 20f;
        float w = 40f;
        float h = 60f;
        float cx = -1.0f;
        float cy = -1.0f;
        float angle = 30f;
        stack.computeSpriteBasis(x, y, w, h, cx, cy, angle, basis);

        float[] expected = referenceCorners(x, y, w, h, cx, cy, angle);
        assertCornersEqual(expected, cornersFromBasis(basis));
    }

    @Test
    void rotatedCustomCenterAndNegativeDimensionsMatchVanillaFormula() {
        SpriteMatrixStack stack = new SpriteMatrixStack();
        float[] basis = new float[6];
        float x = 15f;
        float y = -8f;
        float w = -24f;
        float h = 18f;
        float cx = 5f;
        float cy = 7f;
        float angle = 37.5f;
        stack.computeSpriteBasis(x, y, w, h, cx, cy, angle, basis);

        float[] expected = referenceCorners(x, y, w, h, cx, cy, angle);
        assertCornersEqual(expected, cornersFromBasis(basis));
    }

    @Test
    void nestedTranslateRotateScalePushPopMatchesComposedTransform() {
        SpriteMatrixStack stack = new SpriteMatrixStack();
        assertTrue(stack.tryTranslate2d(100f, 50f, 0f));
        assertTrue(stack.tryPush());
        assertTrue(stack.tryRotateZ(90f, 0f, 0f, 1f));
        assertTrue(stack.tryScale2d(2f, 0.5f, 1f));

        float[] basis = new float[6];
        stack.computeSpriteBasis(0f, 0f, 10f, 20f, 5f, 10f, 0f, basis);
        assertCornersEqual(new float[] {
                100f, 50f,
                90f, 50f,
                90f, 70f,
                100f, 70f
        }, cornersFromBasis(basis));

        assertTrue(stack.tryPop());
        assertEquals(0, stack.depth());
        stack.computeSpriteBasis(0f, 0f, 10f, 20f, 5f, 10f, 0f, basis);
        assertCornersEqual(new float[] {
                100f, 50f,
                100f, 70f,
                110f, 70f,
                110f, 50f
        }, cornersFromBasis(basis));
    }

    @Test
    void negativeZAxisReversesRotationDirection() {
        SpriteMatrixStack stack = new SpriteMatrixStack();
        assertTrue(stack.tryRotateZ(90f, 0f, 0f, -2f));
        float[] basis = new float[6];
        stack.computeSpriteBasis(0f, 0f, 10f, 0f, 0f, 0f, 0f, basis);
        assertEquals(0f, basis[0], EPS);
        assertEquals(-5f, basis[1], EPS);
        assertEquals(0f, basis[2], EPS);
        assertEquals(-10f, basis[3], EPS);
    }

    @Test
    void rejects3dTransformsAndStackBounds() {
        SpriteMatrixStack stack = new SpriteMatrixStack();
        assertFalse(stack.tryPop());
        assertFalse(stack.tryTranslate2d(1f, 2f, 0.5f));
        assertFalse(stack.tryScale2d(1f, 1f, 2f));
        assertFalse(stack.tryRotateZ(45f, 1f, 0f, 0f));
        assertFalse(stack.tryRotateZ(45f, 0f, 0f, 0f));

        for (int i = 0; i < SpriteMatrixStack.MAX_DEPTH - 1; i++) {
            assertTrue(stack.tryPush());
        }
        assertFalse(stack.tryPush());
    }

    @Test
    void perLayerDelta4x4ReconstructsTotalMatrix() {
        SpriteMatrixStack stack = new SpriteMatrixStack();
        assertTrue(stack.tryTranslate2d(10f, 20f, 0f));
        assertTrue(stack.tryPush());
        assertTrue(stack.tryScale2d(3f, 4f, 1f));
        assertTrue(stack.tryTranslate2d(5f, -2f, 0f));

        assertTrue(stack.hasPendingState());
        assertTrue(stack.isLayerDirty(0));
        assertTrue(stack.isLayerDirty(1));

        FloatBuffer buf0 = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
        FloatBuffer buf1 = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
        stack.writeLayerDelta4x4(0, buf0);
        stack.writeLayerDelta4x4(1, buf1);

        assertEquals(10f, buf0.get(12), EPS);
        assertEquals(20f, buf0.get(13), EPS);
        assertEquals(3f, buf1.get(0), EPS);
        assertEquals(4f, buf1.get(5), EPS);
        assertEquals(15f, buf1.get(12), EPS);
        assertEquals(-8f, buf1.get(13), EPS);
    }

    private static float[] cornersFromBasis(float[] b) {
        return new float[] {
                b[0], b[1],
                b[0] + b[4], b[1] + b[5],
                b[0] + b[2] + b[4], b[1] + b[3] + b[5],
                b[0] + b[2], b[1] + b[3]
        };
    }

    private static float[] referenceCorners(float x, float y, float w, float h,
                                            float cx, float cy, float angleDeg) {
        float ox = x + w * 0.5f;
        float oy = y + h * 0.5f;
        double rad = Math.toRadians(angleDeg);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);
        float left = -cx;
        float right = w - cx;
        float bottom = -cy;
        float top = h - cy;
        return new float[] {
                ox + left * cos - bottom * sin, oy + left * sin + bottom * cos,
                ox + left * cos - top * sin, oy + left * sin + top * cos,
                ox + right * cos - top * sin, oy + right * sin + top * cos,
                ox + right * cos - bottom * sin, oy + right * sin + bottom * cos
        };
    }

    private static void assertCornersEqual(float[] expected, float[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], actual[i], EPS, "顶点分量下标 " + i);
        }
    }

}

package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import java.awt.Color;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BarrelCaptureSpriteTest {

    private static final float EPS = 1e-4f;

    /**
     * 按原版 com.fs.graphics.Sprite.renderRegionAtCenter 字节码变换顺序计算 4 个角点：
     * (x0,y0) 左下, (x1,y1) 右下, (x2,y2) 右上, (x3,y3) 左上。
     */
    private static float[] vanillaRegionAtCenterCorners(float pivotX, float pivotY,
                                                        float width, float height,
                                                        float centerX, float centerY,
                                                        float angleDeg,
                                                        float rx, float ry, float rw, float rh) {
        boolean hasCenter = centerX != -1.0f && centerY != -1.0f;
        float cx = hasCenter ? centerX : width * 0.5f;
        float cy = hasCenter ? centerY : height * 0.5f;
        double rad = Math.toRadians(angleDeg);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);

        float lx0 = rx * width - cx;
        float ly0 = ry * height - cy;
        float lx1 = (rx + rw) * width - cx;
        float ly1 = (ry + rh) * height - cy;

        return new float[] {
                pivotX + lx0 * cos - ly0 * sin, pivotY + lx0 * sin + ly0 * cos,
                pivotX + lx1 * cos - ly0 * sin, pivotY + lx1 * sin + ly0 * cos,
                pivotX + lx1 * cos - ly1 * sin, pivotY + lx1 * sin + ly1 * cos,
                pivotX + lx0 * cos - ly1 * sin, pivotY + lx0 * sin + ly1 * cos
        };
    }

    /**
     * 按 DirectMrtShaders 顶点着色器公式由 MrtFrameData 记录还原 4 个角点。
     */
    private static float[] gpuShaderCorners(MrtFrameData data, int idx) {
        float pivotX = data.pivotX(idx);
        float pivotY = data.pivotY(idx);
        float w = data.width(idx);
        float h = data.height(idx);
        float cx = data.centerX(idx);
        float cy = data.centerY(idx);
        double rad = Math.toRadians(data.spriteAngleDeg(idx));
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);

        float[] st = {0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f};
        float[] out = new float[8];
        for (int i = 0; i < 4; i++) {
            float lx = -cx + st[i * 2] * w;
            float ly = -cy + st[i * 2 + 1] * h;
            out[i * 2] = pivotX + lx * cos - ly * sin;
            out[i * 2 + 1] = pivotY + lx * sin + ly * cos;
        }
        return out;
    }

    @Test
    void regionAtCenterMatchesVanillaGeometryAndUvInset() {
        MrtFrameData frame = new MrtFrameData();
        BarrelCaptureSprite capture = new BarrelCaptureSprite();
        capture.beginCaptureRaw(
                frame, 10, 11, 12, 13,
                40.0f, 80.0f, 18.0f, 26.0f, 37.5f,
                0.0f, 0.0f, 0.8f, 0.9f,
                new Color(200, 150, 100, 220), 0.75f, 770, 771, 0.65f);

        capture.renderRegionAtCenter(120.0f, -45.0f, 0.25f, 0.1f, 0.5f, 0.7f);
        capture.endCapture();

        assertEquals(1, frame.instanceCount());
        float[] expected = vanillaRegionAtCenterCorners(
                120.0f, -45.0f, 40.0f, 80.0f, 18.0f, 26.0f, 37.5f, 0.25f, 0.1f, 0.5f, 0.7f);
        float[] actual = gpuShaderCorners(frame, 0);
        for (int i = 0; i < 8; i++) {
            assertEquals(expected[i], actual[i], EPS, "corner[" + i + "]");
        }

        assertEquals(0.25f * 0.8f + 0.001f, frame.texX(0), EPS);
        assertEquals(0.1f * 0.9f + 0.001f, frame.texY(0), EPS);
        assertEquals(0.5f * 0.8f - 0.002f, frame.texW(0), EPS);
        assertEquals(0.7f * 0.9f - 0.002f, frame.texH(0), EPS);
    }

    @Test
    void negativeWidthAndHeightFlipPreservesCornersAndSign() {
        MrtFrameData frame = new MrtFrameData();
        BarrelCaptureSprite capture = new BarrelCaptureSprite();
        capture.beginCaptureRaw(
                frame, 20, 0, 22, 0,
                -48.0f, -96.0f, -1.0f, -1.0f, -125.0f,
                0.0f, 0.0f, 1.0f, 1.0f,
                Color.WHITE, 1.0f, 770, 771, 0.8f);

        capture.renderRegionAtCenter(300.0f, 400.0f, 0.2f, 0.0f, 0.6f, 1.0f);
        capture.endCapture();

        assertEquals(1, frame.instanceCount());
        assertEquals(-48.0f * 0.6f, frame.width(0), EPS);
        assertEquals(-96.0f, frame.height(0), EPS);

        float[] expected = vanillaRegionAtCenterCorners(
                300.0f, 400.0f, -48.0f, -96.0f, -1.0f, -1.0f, -125.0f, 0.2f, 0.0f, 0.6f, 1.0f);
        float[] actual = gpuShaderCorners(frame, 0);
        for (int i = 0; i < 8; i++) {
            assertEquals(expected[i], actual[i], EPS, "flipped corner[" + i + "]");
        }
    }

    @Test
    void multiBarrelRecoilCaptureProducesIndependentSegmentsInSingleBatch() {
        MrtFrameData frame = new MrtFrameData();
        BarrelCaptureSprite capture = new BarrelCaptureSprite();
        float baseCenterY = 24.0f;
        float[] recoils = {0.0f, 5.5f, 11.0f};
        float[] splits = {0.33f, 0.67f, 1.0f};

        capture.beginCaptureRaw(
                frame, 30, 31, 32, 33,
                60.0f, 90.0f, 30.0f, baseCenterY, 0.0f,
                0.0f, 0.0f, 1.0f, 1.0f,
                Color.WHITE, 1.0f, 770, 771, 0.9f);

        capture.setAngle(55.0f);
        float prev = 0.0f;
        for (int b = 0; b < splits.length; b++) {
            capture.setAlphaMult(0.8f);
            capture.setCenterY(baseCenterY + recoils[b]);
            capture.renderRegionAtCenter(50.0f, 60.0f, prev, 0.0f, splits[b] - prev, 1.0f);
            prev = splits[b];
        }
        capture.endCapture();

        assertEquals(3, frame.instanceCount());
        assertEquals(1, frame.segmentCount());

        prev = 0.0f;
        for (int b = 0; b < splits.length; b++) {
            float[] expected = vanillaRegionAtCenterCorners(
                    50.0f, 60.0f, 60.0f, 90.0f, 30.0f, baseCenterY + recoils[b],
                    55.0f, prev, 0.0f, splits[b] - prev, 1.0f);
            float[] actual = gpuShaderCorners(frame, b);
            for (int i = 0; i < 8; i++) {
                assertEquals(expected[i], actual[i], EPS, "barrel " + b + " corner[" + i + "]");
            }
            assertEquals(55.0f, frame.normAngleDeg(b), EPS);
            assertEquals(0.8f, frame.normSurfAlpha(b), EPS);
            prev = splits[b];
        }
    }

    @Test
    void ultraThinRegionSkipsUvInsetToAvoidInversion() {
        MrtFrameData frame = new MrtFrameData();
        BarrelCaptureSprite capture = new BarrelCaptureSprite();
        capture.beginCaptureRaw(
                frame, 40, 0, 0, 0,
                100.0f, 50.0f, 50.0f, 25.0f, 0.0f,
                0.1f, 0.2f, 0.5f, 0.5f,
                Color.WHITE, 1.0f, 770, 771, -1.0f);

        // 0.002 * 0.5 = 0.001 <= 0.002，不做 UV 内缩
        capture.renderRegionAtCenter(0.0f, 0.0f, 0.3f, 0.0f, 0.002f, 1.0f);
        capture.endCapture();

        assertEquals(1, frame.instanceCount());
        assertEquals(0.1f + 0.3f * 0.5f, frame.texX(0), EPS);
        assertEquals(0.002f * 0.5f, frame.texW(0), EPS);
    }

    @Test
    void renderBottomLeftMatchesRenderAtCenterOffset() {
        MrtFrameData frame = new MrtFrameData();
        BarrelCaptureSprite capture = new BarrelCaptureSprite();
        capture.beginCaptureRaw(
                frame, 50, 0, 0, 0,
                32.0f, 64.0f, 10.0f, 20.0f, 15.0f,
                0.1f, 0.2f, 0.5f, 0.6f,
                Color.WHITE, 1.0f, 770, 771, -1.0f);

        capture.render(84.0f, 168.0f);
        capture.renderAtCenter(100.0f, 200.0f);
        capture.endCapture();

        assertEquals(2, frame.instanceCount());
        float[] c0 = gpuShaderCorners(frame, 0);
        float[] c1 = gpuShaderCorners(frame, 1);
        for (int i = 0; i < 8; i++) {
            assertEquals(c1[i], c0[i], EPS);
        }
        assertEquals(0.1f, frame.texX(0), EPS);
        assertEquals(0.5f, frame.texW(0), EPS);
    }

}

package github.kasuminova.ssoptimizer.common.render.strip;

import com.fs.starfarer.prototype.Utils;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArcStripRenderHelperTest {
    private static final int SOLID_STRIDE = Standard2DPipelines.POS_COLOR_VERTEX_BYTES;

    private static final float FULL_CIRCLE_SPAN =
            Utils.normalizeAngle((float) Math.toRadians(360.0) - (float) Math.toRadians(0.0));

    @BeforeEach
    void isolateStaticCache() {
        ArcStripRenderHelper.clearCache();
    }

    private static float[] vanillaDirections(final float step, final int count) {
        final float[] result = new float[(count + 1) * 2];
        for (float f = 0.0F; f < count + 1; f++) {
            final float angle = step * f;
            final int i = (int) f;
            result[i * 2] = (float) Math.cos(angle);
            result[i * 2 + 1] = (float) Math.sin(angle);
        }
        return result;
    }

    private static void assertDirectionsBitwiseEqual(final float[] expected, final float[] actual, final String context) {
        assertEquals(expected.length, actual.length, context + ": 方向表长度不一致");
        for (int i = 0; i < expected.length; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(actual[i]),
                    context + ": 第 " + i + " 个分量必须与即时计算位级一致");
        }
    }

    @Test
    void directionsMatchImmediateTrigonometryBitwise() {
        final float[] spans = {FULL_CIRCLE_SPAN, 1.0F, 3.7F, 0.5F, 2.0F};
        for (float span : spans) {
            for (int count : new int[]{36, 40, 52, 104, 256, 1024}) {
                final float step = span / count;
                final float[] cached = ArcStripRenderHelper.directions(step, count);
                assertDirectionsBitwiseEqual(vanillaDirections(step, count), cached,
                        "span=" + span + " count=" + count);
            }
        }
    }

    @Test
    void cachedVertexSequenceMatchesVanillaLoop() {
        final float radius = 137.0F;
        final float width = 1.75F;
        final float count = ArcStripRenderHelper.arcSegmentCount(FULL_CIRCLE_SPAN, radius, 6.0F);
        final float step = FULL_CIRCLE_SPAN / count;
        final float midRadius = radius - width / 2.0F;

        final float[] directions = ArcStripRenderHelper.directions(step, count);
        for (float f = 0.0F; f < count + 1; f++) {
            final int i = (int) f;
            final float angle = step * f;
            final float expectedX = (float) Math.cos(angle) * midRadius;
            final float expectedY = (float) Math.sin(angle) * midRadius;
            assertEquals(Float.floatToRawIntBits(expectedX),
                    Float.floatToRawIntBits(directions[i * 2] * midRadius),
                    "顶点 " + i + " X 必须位级一致");
            assertEquals(Float.floatToRawIntBits(expectedY),
                    Float.floatToRawIntBits(directions[i * 2 + 1] * midRadius),
                    "顶点 " + i + " Y 必须位级一致");
        }
    }

    @Test
    void dashedArcChangesColorAtDashBoundariesWithFeatherEdges() {
        final Color solid = new Color(255, 0, 0, 160);
        final Color dash = new Color(0, 0, 255, 80);
        final int segments = 4;
        final ByteBuffer buf = ByteBuffer.allocate(segments * ArcStripRenderHelper.DASH_VERTICES_PER_SEGMENT * SOLID_STRIDE)
                .order(ByteOrder.LITTLE_ENDIAN);

        final int vertices = ArcStripRenderHelper.writeDashedArcVertices(
                buf, 0, 0f, 0f, 0f, segments, 0.25f, 9f, 2f, solid, dash, 2, 64, 192, 1f);
        assertEquals(segments * ArcStripRenderHelper.DASH_VERTICES_PER_SEGMENT, vertices);

        final float rOuterCore = 9.0f;
        final float rInnerCore = 7.0f;
        final float rOuterFeather = rOuterCore + ArcStripRenderHelper.FEATHER_WIDTH;
        final float rInnerFeather = rInnerCore - ArcStripRenderHelper.FEATHER_WIDTH;

        for (int seg = 0; seg < segments; seg++) {
            final boolean useSolid = seg < 2;
            final Color active = useSolid ? solid : dash;
            final int alpha0 = 64 + 64 * Math.abs(seg - 2);
            final int alpha1 = 64 + 64 * Math.abs(seg + 1 - 2);
            final int col0 = Standard2DPipelines.packAbgr(active.getRed(), active.getGreen(), active.getBlue(),
                    (int) (active.getAlpha() * (alpha0 / 255f)));
            final int col1 = Standard2DPipelines.packAbgr(active.getRed(), active.getGreen(), active.getBlue(),
                    (int) (active.getAlpha() * (alpha1 / 255f)));
            final int zeroCol = Standard2DPipelines.packAbgr(active.getRed(), active.getGreen(), active.getBlue(), 0);

            final float c0 = (float) Math.cos(0.25f * seg);
            final float s0 = (float) Math.sin(0.25f * seg);
            final float c1 = (float) Math.cos(0.25f * (seg + 1));
            final float s1 = (float) Math.sin(0.25f * (seg + 1));

            final int base = seg * ArcStripRenderHelper.DASH_VERTICES_PER_SEGMENT * SOLID_STRIDE;
            // 外羽化带起点外缘（alpha=0）与内缘（col0）
            assertEquals(c0 * rOuterFeather, buf.getFloat(base), 1e-5);
            assertEquals(s0 * rOuterFeather, buf.getFloat(base + 4), 1e-5);
            assertEquals(zeroCol, buf.getInt(base + 8));

            final int coreBase = base + 6 * SOLID_STRIDE;
            // 实心主体带：oc0, ic0, oc1, ic0, ic1, oc1
            assertEquals(c0 * rOuterCore, buf.getFloat(coreBase), 1e-5);
            assertEquals(s0 * rOuterCore, buf.getFloat(coreBase + 4), 1e-5);
            assertEquals(col0, buf.getInt(coreBase + 8));

            assertEquals(c0 * rInnerCore, buf.getFloat(coreBase + SOLID_STRIDE), 1e-5);
            assertEquals(s0 * rInnerCore, buf.getFloat(coreBase + SOLID_STRIDE + 4), 1e-5);
            assertEquals(col0, buf.getInt(coreBase + SOLID_STRIDE + 8));

            assertEquals(c1 * rOuterCore, buf.getFloat(coreBase + 2 * SOLID_STRIDE), 1e-5);
            assertEquals(s1 * rOuterCore, buf.getFloat(coreBase + 2 * SOLID_STRIDE + 4), 1e-5);
            assertEquals(col1, buf.getInt(coreBase + 2 * SOLID_STRIDE + 8));

            final int innerFeatherBase = base + 12 * SOLID_STRIDE;
            assertEquals(c0 * rInnerFeather, buf.getFloat(innerFeatherBase + SOLID_STRIDE), 1e-5);
            assertEquals(s0 * rInnerFeather, buf.getFloat(innerFeatherBase + SOLID_STRIDE + 4), 1e-5);
            assertEquals(zeroCol, buf.getInt(innerFeatherBase + SOLID_STRIDE + 8));
        }
    }

    @Test
    void solidArcExpandsThreeFeatherStripsAndClosesFullCircle() {
        final Color color = new Color(40, 120, 220, 255);
        final int count = 4;
        final int steps = count + 2;
        final ByteBuffer buf = ByteBuffer.allocate(steps * 2 * 3 * SOLID_STRIDE).order(ByteOrder.LITTLE_ENDIAN);

        final int vertices = ArcStripRenderHelper.writeSolidArcStrips(
                buf, 0, 10f, 20f, 0f, count, FULL_CIRCLE_SPAN / count, 10f, 2f, true, color, 100, 200, 1f);
        assertEquals(steps * 2 * 3, vertices);

        final int stripBytes = steps * 2 * SOLID_STRIDE;
        // 外羽化带第 0 对：外缘 alpha=0，内缘 alpha=200
        assertEquals(Standard2DPipelines.packAbgr(40, 120, 220, 0), buf.getInt(8));
        assertEquals(Standard2DPipelines.packAbgr(40, 120, 220, 200), buf.getInt(SOLID_STRIDE + 8));

        // 闭合全圆：主体带首尾两对顶点坐标与颜色完全一致
        final int coreStart = stripBytes;
        final int coreLastPair = stripBytes + (steps - 1) * 2 * SOLID_STRIDE;
        assertEquals(buf.getFloat(coreStart), buf.getFloat(coreLastPair), 1e-5);
        assertEquals(buf.getFloat(coreStart + 4), buf.getFloat(coreLastPair + 4), 1e-5);
        assertEquals(buf.getInt(coreStart + 8), buf.getInt(coreLastPair + 8));
        assertEquals(buf.getFloat(coreStart + SOLID_STRIDE), buf.getFloat(coreLastPair + SOLID_STRIDE), 1e-5);
        assertEquals(buf.getFloat(coreStart + SOLID_STRIDE + 4), buf.getFloat(coreLastPair + SOLID_STRIDE + 4), 1e-5);
    }

    @Test
    void sameKeyReturnsSameInstanceDistinctKeysCreateEntries() {
        final float stepA = FULL_CIRCLE_SPAN / 36.0F;
        final float[] first = ArcStripRenderHelper.directions(stepA, 36.0F);
        final float[] second = ArcStripRenderHelper.directions(stepA, 36.0F);
        assertSame(first, second, "同 (step, count) 必须复用同一缓存条目");

        final int sizeBefore = ArcStripRenderHelper.cacheSize();
        ArcStripRenderHelper.directions(FULL_CIRCLE_SPAN / 40.0F, 40.0F);
        ArcStripRenderHelper.directions(1.0F / 36.0F, 36.0F);
        assertEquals(sizeBefore + 2, ArcStripRenderHelper.cacheSize(),
                "不同 step 或不同 count 必须产生独立缓存条目");
    }

    @Test
    void arcSegmentCountMatchesVanillaRounding() {
        for (float radius = 1.0F; radius <= 2000.0F; radius += 0.5F) {
            float expected = (float) Math.ceil(FULL_CIRCLE_SPAN * radius / 6.0F);
            if ((int) expected % 4 != 0) {
                expected = (int) expected / 4 * 4 + 4;
            }
            assertEquals(Float.floatToRawIntBits(expected),
                    Float.floatToRawIntBits(ArcStripRenderHelper.arcSegmentCount(FULL_CIRCLE_SPAN, radius, 6.0F)),
                    "radius=" + radius + " 段数推导必须与原版一致");
        }
    }

    @Test
    void lineArcSegmentCountMatchesVanillaRounding() {
        for (float radius = 1.0F; radius <= 500.0F; radius += 3.0F) {
            final float base = (float) Math.ceil(FULL_CIRCLE_SPAN * radius / 6.0F);
            float expectedPlain = base;
            if ((int) expectedPlain % 4 != 0) {
                expectedPlain = (int) expectedPlain / 4 * 4 + 4;
            }
            assertEquals(Float.floatToRawIntBits(expectedPlain),
                    Float.floatToRawIntBits(
                            ArcStripRenderHelper.lineArcSegmentCount(FULL_CIRCLE_SPAN, radius, 6.0F, 1, false)),
                    "radius=" + radius + " 实线段数推导必须与原版一致");

            for (int dash : new int[]{1, 3, 6, 12}) {
                float expectedDash = base;
                if ((int) expectedDash % dash != 0) {
                    expectedDash = (int) expectedDash / dash * dash + dash;
                }
                assertEquals(Float.floatToRawIntBits(expectedDash),
                        Float.floatToRawIntBits(ArcStripRenderHelper.lineArcSegmentCount(
                                FULL_CIRCLE_SPAN, radius, 6.0F, dash, true)),
                        "radius=" + radius + " dash=" + dash + " 虚线段数推导必须与原版一致");
            }
        }
    }

    @Test
    void dashSegmentsNormalizationClampsNonPositive() {
        assertEquals(1, ArcStripRenderHelper.normalizeDashSegments(0));
        assertEquals(1, ArcStripRenderHelper.normalizeDashSegments(-7));
        assertEquals(5, ArcStripRenderHelper.normalizeDashSegments(5));
    }

    @Test
    void negativeCountYieldsZeroVertices() {
        final float[] directions = ArcStripRenderHelper.directions(1.0F, -3.0F);
        assertEquals(0, directions.length, "负段数必须等价于原版的零顶点输出");
    }

    @Test
    void cacheCapStopsGrowthButKeepsResultsCorrect() {
        for (int i = 0; i < ArcStripRenderHelper.MAX_ENTRIES + 100; i++) {
            ArcStripRenderHelper.directions(1.0F + i * 0.001F, 36.0F);
        }
        assertTrue(ArcStripRenderHelper.cacheSize() <= ArcStripRenderHelper.MAX_ENTRIES,
                "缓存条目数不得超过上限");

        final float step = 9876.5F;
        final float[] uncached = ArcStripRenderHelper.directions(step, 36.0F);
        assertDirectionsBitwiseEqual(vanillaDirections(step, 36), uncached, "满缓存后的新键");
    }

    @Test
    void oversizedRadiusUsesAdaptiveSubdivisionBoundedByChordError() {
        final float radius = 3_000_000.0F;
        final float segmentLength = 8.0F;

        final float arcCount = ArcStripRenderHelper.arcSegmentCount(FULL_CIRCLE_SPAN, radius, segmentLength);
        assertTrue(arcCount >= ArcStripRenderHelper.ADAPTIVE_SEGMENT_THRESHOLD
                        && arcCount <= ArcStripRenderHelper.MAX_ARC_SEGMENTS,
                "超大半径自适应段数必须在阈值与上限之间，实际=" + arcCount);
        assertEquals(0, (int) arcCount % 4, "圆弧段数必须 4 对齐");
        final double arcSagitta = radius * (1.0 - Math.cos(FULL_CIRCLE_SPAN / (2.0 * arcCount)));
        assertTrue(arcSagitta <= 0.25 + 1e-3, "圆弧弦高误差必须不超过 0.25px，实际=" + arcSagitta);

        final int dash = 12;
        final float dashedCount = ArcStripRenderHelper.lineArcSegmentCount(
                FULL_CIRCLE_SPAN, radius, segmentLength, dash, true);
        assertTrue(dashedCount >= ArcStripRenderHelper.ADAPTIVE_SEGMENT_THRESHOLD
                        && dashedCount <= ArcStripRenderHelper.MAX_ARC_SEGMENTS,
                "超大半径虚线段数必须在阈值与上限之间，实际=" + dashedCount);
        assertEquals(0, (int) dashedCount % dash, "虚线段数必须按 dashSegments 对齐");
        final double dashSagitta = radius * (1.0 - Math.cos(FULL_CIRCLE_SPAN / (2.0 * dashedCount)));
        assertTrue(dashSagitta <= 0.25 + 1e-3, "虚线圆弧弦高误差必须不超过 0.25px，实际=" + dashSagitta);

        final float extremeCount = ArcStripRenderHelper.lineArcSegmentCount(
                FULL_CIRCLE_SPAN, 1_000_000_000.0F, 1.0F, dash, true);
        assertTrue(extremeCount <= ArcStripRenderHelper.MAX_ARC_SEGMENTS,
                "极端半径不得突破 MAX_ARC_SEGMENTS，实际=" + extremeCount);
        assertEquals((ArcStripRenderHelper.MAX_ARC_SEGMENTS / dash) * dash, (int) extremeCount,
                "触顶时必须向下对齐到不超过上限的最大 dashSegments 倍数");
    }

    @Test
    void directionsAboveCacheThresholdComputesCorrectlyWithoutCaching() {
        final int largeCount = ArcStripRenderHelper.MAX_CACHED_SEGMENTS + 16;
        final float step = FULL_CIRCLE_SPAN / largeCount;
        final float[] dirs = ArcStripRenderHelper.directions(step, largeCount);
        assertDirectionsBitwiseEqual(vanillaDirections(step, largeCount), dirs,
                "超过缓存上限的大段数方向表");
        assertEquals(0, ArcStripRenderHelper.cacheSize(),
                "超过 MAX_CACHED_SEGMENTS 的方向表不得写入 ThreadLocal 缓存");
    }

    @Test
    void invalidParametersReturnNegativeAndEmitZeroVertices() {
        assertTrue(ArcStripRenderHelper.arcSegmentCount(0.0F, 100.0F, 6.0F) < 0.0F);
        assertTrue(ArcStripRenderHelper.arcSegmentCount(-1.0F, 100.0F, 6.0F) < 0.0F);
        assertTrue(ArcStripRenderHelper.arcSegmentCount(FULL_CIRCLE_SPAN, 0.0F, 6.0F) < 0.0F);
        assertTrue(ArcStripRenderHelper.arcSegmentCount(FULL_CIRCLE_SPAN, -10.0F, 6.0F) < 0.0F);
        assertTrue(ArcStripRenderHelper.arcSegmentCount(FULL_CIRCLE_SPAN, 100.0F, 0.0F) < 0.0F);
        assertTrue(ArcStripRenderHelper.arcSegmentCount(FULL_CIRCLE_SPAN, 100.0F, -2.0F) < 0.0F);
        assertTrue(ArcStripRenderHelper.arcSegmentCount(Float.NaN, 100.0F, 6.0F) < 0.0F);
        assertTrue(ArcStripRenderHelper.arcSegmentCount(FULL_CIRCLE_SPAN, Float.POSITIVE_INFINITY, 6.0F) < 0.0F);
        assertTrue(ArcStripRenderHelper.lineArcSegmentCount(0.0F, 100.0F, 6.0F, 4, true) < 0.0F);
        assertTrue(ArcStripRenderHelper.lineArcSegmentCount(FULL_CIRCLE_SPAN, 0.0F, 6.0F, 4, true) < 0.0F);
        assertTrue(ArcStripRenderHelper.lineArcSegmentCount(FULL_CIRCLE_SPAN, -5.0F, 6.0F, 4, false) < 0.0F);
        assertTrue(ArcStripRenderHelper.lineArcSegmentCount(FULL_CIRCLE_SPAN, 100.0F, 0.0F, 4, true) < 0.0F);
        assertTrue(ArcStripRenderHelper.lineArcSegmentCount(FULL_CIRCLE_SPAN, Float.NaN, 6.0F, 4, false) < 0.0F);

        assertEquals(0, ArcStripRenderHelper.directions(Float.NaN, 16.0F).length);
        assertEquals(0, ArcStripRenderHelper.directions(0.1F, Float.POSITIVE_INFINITY).length);
        assertEquals(0, ArcStripRenderHelper.directions(0.1F, Float.NaN).length);

        final Color solid = new Color(255, 255, 255, 255);
        final Color dash = new Color(0, 128, 255, 255);
        final ByteBuffer empty = ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN);

        for (float badCount : new float[]{0.0F, -1.0F, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            assertEquals(0, ArcStripRenderHelper.writeSolidArcStrips(
                    empty, 0, 0f, 0f, 0f, badCount, 0.1F, 100.0F, 4.0F, false, solid, 255, 255, 1.0F),
                    "非法段数 " + badCount + " 不得发出任何实线顶点");
            assertEquals(0, ArcStripRenderHelper.writeDashedArcVertices(
                    empty, 0, 0f, 0f, 0f, badCount, 0.1F, 100.0F, 4.0F, solid, dash, 4, 255, 255, 1.0F),
                    "非法段数 " + badCount + " 不得发出任何虚线顶点");
        }

        for (float badStep : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            assertEquals(0, ArcStripRenderHelper.writeSolidArcStrips(
                    empty, 0, 0f, 0f, 0f, 8.0F, badStep, 100.0F, 4.0F, false, solid, 255, 255, 1.0F),
                    "非法步长 " + badStep + " 不得发出任何实线顶点");
            assertEquals(0, ArcStripRenderHelper.writeDashedArcVertices(
                    empty, 0, 0f, 0f, 0f, 8.0F, badStep, 100.0F, 4.0F, solid, dash, 4, 255, 255, 1.0F),
                    "非法步长 " + badStep + " 不得发出任何虚线顶点");
        }
    }

    @Test
    void texturedArcExpandsToTrianglesWithConsistentWindingAndSlotZero() {
        final int stride = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
        final float count = 4.0F;
        final float step = (float) (Math.PI / 2.0) / count;
        final float[] dirs = ArcStripRenderHelper.directions(step, count);
        final Color color = new Color(80, 160, 240, 255);
        final float cx = 12.0F;
        final float cy = -8.0F;
        final float radius = 20.0F;
        final float inner = 16.0F;

        final ByteBuffer full = ByteBuffer.allocate(4 * 6 * stride).order(ByteOrder.LITTLE_ENDIAN);
        final int vertices = ArcStripRenderHelper.writeTexturedArcTriangles(
                full, 0, dirs, cx, cy, 1.0F, 0.0F, count, radius, inner,
                color, 255, 100, 1.0F, 0, 4);
        assertEquals(24, vertices);

        for (int q = 0; q < 4; q++) {
            final int base = q * 6 * stride;
            for (int v = 0; v < 6; v++) {
                final int off = base + v * stride;
                assertEquals(0.0F, full.getFloat(off + 8));
                assertEquals(0.0F, full.getFloat(off + 20));
            }
            // Tri 0: (O0, I0, O1) -> V 为 (0, 1, 0); Tri 1: (O1, I0, I1) -> V 为 (0, 1, 1)
            assertEquals(0.0F, full.getFloat(base + 12));
            assertEquals(1.0F, full.getFloat(base + stride + 12));
            assertEquals(0.0F, full.getFloat(base + 2 * stride + 12));
            assertEquals(0.0F, full.getFloat(base + 3 * stride + 12));
            assertEquals(1.0F, full.getFloat(base + 4 * stride + 12));
            assertEquals(1.0F, full.getFloat(base + 5 * stride + 12));

            final float area0 = signedArea2(full, base, stride);
            final float area1 = signedArea2(full, base + 3 * stride, stride);
            assertTrue(area0 < 0.0F && area1 < 0.0F, "两条带三角形应保持与原 GL_TRIANGLE_STRIP 相同的缠绕方向");
        }

        // 分块写入与整块写入逐字节一致
        final ByteBuffer chunked = ByteBuffer.allocate(4 * 6 * stride).order(ByteOrder.LITTLE_ENDIAN);
        ArcStripRenderHelper.writeTexturedArcTriangles(
                chunked, 0, dirs, cx, cy, 1.0F, 0.0F, count, radius, inner,
                color, 255, 100, 1.0F, 0, 2);
        ArcStripRenderHelper.writeTexturedArcTriangles(
                chunked, 2 * 6 * stride, dirs, cx, cy, 1.0F, 0.0F, count, radius, inner,
                color, 255, 100, 1.0F, 2, 2);
        assertArrayEquals(full.array(), chunked.array());
    }

    private static float signedArea2(final ByteBuffer buf, final int triOffset, final int stride) {
        final float x0 = buf.getFloat(triOffset);
        final float y0 = buf.getFloat(triOffset + 4);
        final float x1 = buf.getFloat(triOffset + stride);
        final float y1 = buf.getFloat(triOffset + stride + 4);
        final float x2 = buf.getFloat(triOffset + 2 * stride);
        final float y2 = buf.getFloat(triOffset + 2 * stride + 4);
        return (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0);
    }
}

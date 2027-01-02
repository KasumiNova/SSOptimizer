package github.kasuminova.ssoptimizer.common.render.strip;

import com.fs.graphics.TextureObject;
import com.fs.starfarer.prototype.Utils;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.awt.Color;
import java.nio.ByteBuffer;

public final class ArcStripRenderHelper {

    static final int MAX_ENTRIES = 1024;

    static final int ADAPTIVE_SEGMENT_THRESHOLD = 4096;
    static final int MAX_ARC_SEGMENTS           = 32768;
    static final int MAX_CACHED_SEGMENTS        = 4096;

    static final float FEATHER_WIDTH = 0.75F;

    static final int DASH_VERTICES_PER_SEGMENT = 18;

    private static final int TEX_VERTEX_BYTES       = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    private static final int TEX_QUAD_BYTES         = TEX_VERTEX_BYTES * 6;
    private static final int SOLID_VERTEX_BYTES     = Standard2DPipelines.POS_COLOR_VERTEX_BYTES;
    private static final int DASH_BYTES_PER_SEGMENT = DASH_VERTICES_PER_SEGMENT * SOLID_VERTEX_BYTES;

    private static final double MAX_CHORD_ERROR_PX = 0.25;

    private static final float[] EMPTY = new float[0];

    private static final ThreadLocal<Long2ObjectOpenHashMap<float[]>> DIRECTION_CACHE = ThreadLocal.withInitial(Long2ObjectOpenHashMap::new);

    private ArcStripRenderHelper() {
    }

    public static void renderArc(final TextureObject texture,
                                 final float x, final float y,
                                 final float startAngle, final float endAngle,
                                 final float segmentLength,
                                 final float radius, final float width,
                                 final Color color,
                                 final int alphaStart, final int alphaEnd,
                                 final float alphaMult,
                                 final boolean additive) {
        if (color == null) {
            return;
        }
        final float startRad = (float) Math.toRadians(startAngle);
        final float endRad = (float) Math.toRadians(endAngle);
        final float span = Utils.normalizeAngle(endRad - startRad);
        final float count = arcSegmentCount(span, radius, segmentLength);
        final float step = span / count;
        if (!isValidArc(count, step)) {
            return;
        }

        final float cosStart = (float) Math.cos(startRad);
        final float sinStart = (float) Math.sin(startRad);
        final BlendMode blend = additive ? BlendMode.ADDITIVE : BlendMode.ALPHA;
        if (texture != null) {
            submitTexturedArc(texture, x, y, cosStart, sinStart, count, step, radius, width,
                    color, alphaStart, alphaEnd, alphaMult, blend);
        } else {
            final boolean closed = isClosedCircle(startAngle, endAngle);
            submitSolidArc(x, y, cosStart, sinStart, count, step, radius, width, closed,
                    color, alphaStart, alphaEnd, alphaMult, blend);
        }
    }

    public static void renderLineArc(
            final float x, final float y,
            final float startAngle, final float endAngle,
            final float segmentLength,
            final float radius, final float lineWidth,
            final Color color, final Color dashColor,
            int dashSegments,
            final int alphaStart, final int alphaEnd,
            final float alphaMult,
            final boolean additive) {
        if (color == null) {
            return;
        }
        final float startRad = (float) Math.toRadians(startAngle);
        final float endRad = (float) Math.toRadians(endAngle);
        final float span = Utils.normalizeAngle(endRad - startRad);
        dashSegments = normalizeDashSegments(dashSegments);
        final float count = lineArcSegmentCount(span, radius, segmentLength, dashSegments, dashColor != null);
        final float step = span / count;
        if (!isValidArc(count, step)) {
            return;
        }

        final float cosStart = (float) Math.cos(startRad);
        final float sinStart = (float) Math.sin(startRad);
        final BlendMode blend = additive ? BlendMode.ADDITIVE : BlendMode.ALPHA;
        if (dashColor == null) {
            final boolean closed = isClosedCircle(startAngle, endAngle);
            submitSolidArc(x, y, cosStart, sinStart, count, step, radius, lineWidth, closed,
                    color, alphaStart, alphaEnd, alphaMult, blend);
        } else {
            submitDashedArc(x, y, cosStart, sinStart, count, step, radius, lineWidth,
                    color, dashColor, dashSegments, alphaStart, alphaEnd, alphaMult, blend);
        }
    }

    private static boolean isClosedCircle(final float startAngle, final float endAngle) {
        return Math.abs(startAngle - endAngle) >= 360.0F;
    }

    private static boolean isValidArc(final float count, final float step) {
        return Float.isFinite(count) && count > 0.0F && (int) count > 0 && Float.isFinite(step);
    }

    private static int arcAlpha(final int i, final float count,
                                final int alphaStart, final int alphaEnd, final float alphaMult) {
        final float pos = 1.0F - 2.0F * Math.min(i / count, (count - i) / count);
        return (int) (((int) ((alphaEnd - alphaStart) * pos) + alphaStart) * alphaMult);
    }

    private static void submitTexturedArc(final TextureObject texture,
                                          final float x, final float y,
                                          final float cosStart, final float sinStart,
                                          final float count, final float step,
                                          final float radius, final float width,
                                          final Color color,
                                          final int alphaStart, final int alphaEnd, final float alphaMult,
                                          final BlendMode blend) {
        final int textureId = resolveTextureId(texture);
        final float[] dirs = directions(step, count);
        final int totalQuads = (int) count;
        final float inner = radius - width;
        final int maxQuadsPerChunk = Math.max(1, Standard2DPipelines.maxDrawBytes() / TEX_QUAD_BYTES);
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();

        final CommandEncoderPool pool = Standard2DPipelines.encoderPool();
        final CommandEncoder encoder = pool.acquire();
        final CommandSegment segment;
        try {
            int startQuad = 0;
            while (startQuad < totalQuads) {
                final int chunkQuads = Math.min(totalQuads - startQuad, maxQuadsPerChunk);
                final int blockStart = startQuad;
                encoder.drawArrays(pipeline, blend, textureId, chunkQuads * 6,
                        (dst, dstOffset) -> writeTexturedArcTriangles(dst, dstOffset, dirs,
                                x, y, cosStart, sinStart, count, radius, inner,
                                color, alphaStart, alphaEnd, alphaMult, blockStart, chunkQuads));
                startQuad += chunkQuads;
            }
            if (encoder.isEmpty()) {
                pool.releaseUnused(encoder);
                return;
            }
            segment = pool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                pool.releaseUnused(encoder);
            }
            throw failure;
        }
        submitSegment(segment);
    }

    static int writeTexturedArcTriangles(final ByteBuffer dst, final int dstOffset,
                                         final float[] dirs,
                                         final float x, final float y,
                                         final float cosStart, final float sinStart,
                                         final float count, final float radius, final float inner,
                                         final Color color,
                                         final int alphaStart, final int alphaEnd, final float alphaMult,
                                         final int startQuad, final int quadCount) {
        final int red = color.getRed();
        final int green = color.getGreen();
        final int blue = color.getBlue();

        int prevAbgr = Standard2DPipelines.packAbgr(red, green, blue,
                arcAlpha(startQuad, count, alphaStart, alphaEnd, alphaMult));
        float prevC = dirs[startQuad * 2];
        float prevS = dirs[startQuad * 2 + 1];
        float prevDx = prevC * cosStart - prevS * sinStart;
        float prevDy = prevC * sinStart + prevS * cosStart;
        float prevOx = x + prevDx * radius;
        float prevOy = y + prevDy * radius;
        float prevIx = x + prevDx * inner;
        float prevIy = y + prevDy * inner;

        int p = dstOffset;
        final int endStep = startQuad + quadCount;
        for (int i = startQuad + 1; i <= endStep; i++) {
            final int abgr = Standard2DPipelines.packAbgr(red, green, blue,
                    arcAlpha(i, count, alphaStart, alphaEnd, alphaMult));
            final float c = dirs[i * 2];
            final float s = dirs[i * 2 + 1];
            final float dx = c * cosStart - s * sinStart;
            final float dy = c * sinStart + s * cosStart;
            final float ox = x + dx * radius;
            final float oy = y + dy * radius;
            final float ix = x + dx * inner;
            final float iy = y + dy * inner;

            // 保持与原 TRIANGLE_STRIP (O0, I0, O1, I1) 相同的缠绕顺序：(O0, I0, O1) 与 (O1, I0, I1)。
            p = putTexturedVertex(dst, p, prevOx, prevOy, 0.0F, 0.0F, prevAbgr);
            p = putTexturedVertex(dst, p, prevIx, prevIy, 0.0F, 1.0F, prevAbgr);
            p = putTexturedVertex(dst, p, ox, oy, 0.0F, 0.0F, abgr);

            p = putTexturedVertex(dst, p, ox, oy, 0.0F, 0.0F, abgr);
            p = putTexturedVertex(dst, p, prevIx, prevIy, 0.0F, 1.0F, prevAbgr);
            p = putTexturedVertex(dst, p, ix, iy, 0.0F, 1.0F, abgr);

            prevOx = ox;
            prevOy = oy;
            prevIx = ix;
            prevIy = iy;
            prevAbgr = abgr;
        }
        return quadCount * 6;
    }

    private static int putTexturedVertex(final ByteBuffer dst, final int offset,
                                         final float x, final float y, final float u, final float v,
                                         final int abgr) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.putInt(offset + 16, abgr);
        dst.putFloat(offset + 20, 0.0F);
        return offset + TEX_VERTEX_BYTES;
    }

    private static void submitSolidArc(final float x, final float y,
                                       final float cosStart, final float sinStart,
                                       final float count, final float step,
                                       final float radius, final float width,
                                       final boolean closed,
                                       final Color color,
                                       final int alphaStart, final int alphaEnd, final float alphaMult,
                                       final BlendMode blend) {
        final float[] dirs = directions(step, count);
        final int n = (int) count;
        final int totalSteps = closed ? n + 2 : n + 1;
        final float mid = radius - width * 0.5F;
        final float halfW = Math.max(width * 0.5F, 0.5F);
        final float rOuterFeather = mid + halfW + FEATHER_WIDTH;
        final float rOuterCore = mid + halfW;
        final float rInnerCore = Math.max(0.0F, mid - halfW);
        final float rInnerFeather = Math.max(0.0F, mid - halfW - FEATHER_WIDTH);

        final int maxPairsPerChunk = Math.max(2, Standard2DPipelines.maxDrawBytes() / (SOLID_VERTEX_BYTES * 2));
        final RenderPipeline pipeline = Standard2DPipelines.solidWorldTriangleStrip();

        final CommandEncoderPool pool = Standard2DPipelines.encoderPool();
        final CommandEncoder encoder = pool.acquire();
        final CommandSegment segment;
        try {
            // 外羽化裙边、实心主体、内羽化裙边 3 条带连续绘制，模拟平滑抗锯齿圆弧。
            encodeSolidBandStrip(encoder, pipeline, blend, dirs, x, y, cosStart, sinStart,
                    count, n, totalSteps, rOuterFeather, rOuterCore, true, false,
                    color, alphaStart, alphaEnd, alphaMult, maxPairsPerChunk);
            encodeSolidBandStrip(encoder, pipeline, blend, dirs, x, y, cosStart, sinStart,
                    count, n, totalSteps, rOuterCore, rInnerCore, false, false,
                    color, alphaStart, alphaEnd, alphaMult, maxPairsPerChunk);
            encodeSolidBandStrip(encoder, pipeline, blend, dirs, x, y, cosStart, sinStart,
                    count, n, totalSteps, rInnerCore, rInnerFeather, false, true,
                    color, alphaStart, alphaEnd, alphaMult, maxPairsPerChunk);
            if (encoder.isEmpty()) {
                pool.releaseUnused(encoder);
                return;
            }
            segment = pool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                pool.releaseUnused(encoder);
            }
            throw failure;
        }
        submitSegment(segment);
    }

    private static void encodeSolidBandStrip(final CommandEncoder encoder,
                                             final RenderPipeline pipeline,
                                             final BlendMode blend,
                                             final float[] dirs,
                                             final float x, final float y,
                                             final float cosStart, final float sinStart,
                                             final float count, final int n, final int totalSteps,
                                             final float radiusA, final float radiusB,
                                             final boolean zeroAlphaA, final boolean zeroAlphaB,
                                             final Color color,
                                             final int alphaStart, final int alphaEnd, final float alphaMult,
                                             final int maxPairsPerChunk) {
        int startStep = 0;
        while (startStep < totalSteps) {
            final int chunkSteps = Math.min(totalSteps - startStep, maxPairsPerChunk);
            if (chunkSteps < 2) {
                break;
            }
            final int blockStart = startStep;
            encoder.drawArrays(pipeline, blend, 0, chunkSteps * 2,
                    (dst, dstOffset) -> writeSolidBandStrip(dst, dstOffset, dirs,
                            x, y, cosStart, sinStart, count, n,
                            radiusA, radiusB, zeroAlphaA, zeroAlphaB,
                            color, alphaStart, alphaEnd, alphaMult, blockStart, chunkSteps));
            if (startStep + chunkSteps >= totalSteps) {
                break;
            }
            startStep += chunkSteps - 1;
        }
    }

    static int writeSolidArcStrips(final ByteBuffer dst, final int dstOffset,
                                   final float x, final float y, final float startAngle,
                                   final float count, final float step,
                                   final float radius, final float width,
                                   final boolean closed,
                                   final Color color,
                                   final int alphaStart, final int alphaEnd, final float alphaMult) {
        if (color == null || !isValidArc(count, step)) {
            return 0;
        }
        final float[] dirs = directions(step, count);
        final int n = (int) count;
        final int totalSteps = closed ? n + 2 : n + 1;
        final double startRad = Math.toRadians(startAngle);
        final float cosStart = (float) Math.cos(startRad);
        final float sinStart = (float) Math.sin(startRad);

        final float mid = radius - width * 0.5F;
        final float halfW = Math.max(width * 0.5F, 0.5F);
        final float rOuterFeather = mid + halfW + FEATHER_WIDTH;
        final float rOuterCore = mid + halfW;
        final float rInnerCore = Math.max(0.0F, mid - halfW);
        final float rInnerFeather = Math.max(0.0F, mid - halfW - FEATHER_WIDTH);

        final int stripBytes = totalSteps * 2 * SOLID_VERTEX_BYTES;
        writeSolidBandStrip(dst, dstOffset, dirs, x, y, cosStart, sinStart, count, n,
                rOuterFeather, rOuterCore, true, false, color, alphaStart, alphaEnd, alphaMult, 0, totalSteps);
        writeSolidBandStrip(dst, dstOffset + stripBytes, dirs, x, y, cosStart, sinStart, count, n,
                rOuterCore, rInnerCore, false, false, color, alphaStart, alphaEnd, alphaMult, 0, totalSteps);
        writeSolidBandStrip(dst, dstOffset + stripBytes * 2, dirs, x, y, cosStart, sinStart, count, n,
                rInnerCore, rInnerFeather, false, true, color, alphaStart, alphaEnd, alphaMult, 0, totalSteps);
        return totalSteps * 2 * 3;
    }

    private static void writeSolidBandStrip(final ByteBuffer dst, final int dstOffset,
                                            final float[] dirs,
                                            final float x, final float y,
                                            final float cosStart, final float sinStart,
                                            final float count, final int n,
                                            final float radiusA, final float radiusB,
                                            final boolean zeroAlphaA, final boolean zeroAlphaB,
                                            final Color color,
                                            final int alphaStart, final int alphaEnd, final float alphaMult,
                                            final int startStep, final int stepCount) {
        final int red = color.getRed();
        final int green = color.getGreen();
        final int blue = color.getBlue();
        final int zeroAbgr = Standard2DPipelines.packAbgr(red, green, blue, 0);

        int p = dstOffset;
        final int endStep = startStep + stepCount;
        for (int stepIdx = startStep; stepIdx < endStep; stepIdx++) {
            final int i = stepIdx <= n ? stepIdx : 0;
            final int fullAbgr = Standard2DPipelines.packAbgr(red, green, blue,
                    arcAlpha(i, count, alphaStart, alphaEnd, alphaMult));
            final int abgrA = zeroAlphaA ? zeroAbgr : fullAbgr;
            final int abgrB = zeroAlphaB ? zeroAbgr : fullAbgr;

            final float c = dirs[i * 2];
            final float s = dirs[i * 2 + 1];
            final float dx = c * cosStart - s * sinStart;
            final float dy = c * sinStart + s * cosStart;

            p = putSolidVertex(dst, p, x + dx * radiusA, y + dy * radiusA, abgrA);
            p = putSolidVertex(dst, p, x + dx * radiusB, y + dy * radiusB, abgrB);
        }
    }

    private static void submitDashedArc(final float x, final float y,
                                        final float cosStart, final float sinStart,
                                        final float count, final float step,
                                        final float radius, final float width,
                                        final Color color, final Color dashColor, final int dashSegments,
                                        final int alphaStart, final int alphaEnd, final float alphaMult,
                                        final BlendMode blend) {
        final float[] dirs = directions(step, count);
        final int totalSegments = (int) count;
        final int dashLength = computeDashLength(count, totalSegments, dashSegments);
        final int maxSegmentsPerChunk = Math.max(1, Standard2DPipelines.maxDrawBytes() / DASH_BYTES_PER_SEGMENT);
        final RenderPipeline pipeline = Standard2DPipelines.solidWorldTriangles();

        final CommandEncoderPool pool = Standard2DPipelines.encoderPool();
        final CommandEncoder encoder = pool.acquire();
        final CommandSegment segment;
        try {
            int startSeg = 0;
            while (startSeg < totalSegments) {
                final int chunkSegs = Math.min(totalSegments - startSeg, maxSegmentsPerChunk);
                final int blockStart = startSeg;
                encoder.drawArrays(pipeline, blend, 0, chunkSegs * DASH_VERTICES_PER_SEGMENT,
                        (dst, dstOffset) -> writeDashedArcChunk(dst, dstOffset, dirs,
                                x, y, cosStart, sinStart, count, radius, width,
                                color, dashColor, dashLength, alphaStart, alphaEnd, alphaMult,
                                blockStart, chunkSegs));
                startSeg += chunkSegs;
            }
            if (encoder.isEmpty()) {
                pool.releaseUnused(encoder);
                return;
            }
            segment = pool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                pool.releaseUnused(encoder);
            }
            throw failure;
        }
        submitSegment(segment);
    }

    static int writeDashedArcVertices(final ByteBuffer dst, final int dstOffset,
                                      final float x, final float y, final float startAngle,
                                      final float count, final float step,
                                      final float radius, final float width,
                                      final Color color, final Color dashColor, final int dashSegments,
                                      final int alphaStart, final int alphaEnd, final float alphaMult) {
        if (color == null || dashColor == null || !isValidArc(count, step)) {
            return 0;
        }
        final float[] dirs = directions(step, count);
        final int totalSegments = (int) count;
        final int dashLength = computeDashLength(count, totalSegments, normalizeDashSegments(dashSegments));
        final double startRad = Math.toRadians(startAngle);
        final float cosStart = (float) Math.cos(startRad);
        final float sinStart = (float) Math.sin(startRad);
        writeDashedArcChunk(dst, dstOffset, dirs, x, y, cosStart, sinStart, count, radius, width,
                color, dashColor, dashLength, alphaStart, alphaEnd, alphaMult, 0, totalSegments);
        return totalSegments * DASH_VERTICES_PER_SEGMENT;
    }

    private static int computeDashLength(final float count, final int totalSegments, final int dashSegments) {
        final int clamped = Math.min(normalizeDashSegments(dashSegments), totalSegments);
        return Math.max(1, (int) (count / clamped));
    }

    private static void writeDashedArcChunk(final ByteBuffer dst, final int dstOffset,
                                            final float[] dirs,
                                            final float x, final float y,
                                            final float cosStart, final float sinStart,
                                            final float count, final float radius, final float width,
                                            final Color color, final Color dashColor, final int dashLength,
                                            final int alphaStart, final int alphaEnd, final float alphaMult,
                                            final int startSeg, final int segmentCount) {
        final float mid = radius - width * 0.5F;
        final float halfW = Math.max(width * 0.5F, 0.5F);
        final float rOuterFeather = mid + halfW + FEATHER_WIDTH;
        final float rOuterCore = mid + halfW;
        final float rInnerCore = Math.max(0.0F, mid - halfW);
        final float rInnerFeather = Math.max(0.0F, mid - halfW - FEATHER_WIDTH);

        final int solidR = color.getRed();
        final int solidG = color.getGreen();
        final int solidB = color.getBlue();
        final int solidA = color.getAlpha();
        final int solidZero = Standard2DPipelines.packAbgr(solidR, solidG, solidB, 0);

        final int dashR = dashColor.getRed();
        final int dashG = dashColor.getGreen();
        final int dashB = dashColor.getBlue();
        final int dashA = dashColor.getAlpha();
        final int dashZero = Standard2DPipelines.packAbgr(dashR, dashG, dashB, 0);

        int p = dstOffset;
        final int endSeg = startSeg + segmentCount;
        for (int i = startSeg; i < endSeg; i++) {
            // 原虚线从 dash 开始，在 i % dashLength == 0 时切换一次；因此偶数块使用 color，奇数块使用 dashColor。
            final boolean useSolid = ((i / dashLength) & 1) == 0;
            final int r = useSolid ? solidR : dashR;
            final int g = useSolid ? solidG : dashG;
            final int b = useSolid ? solidB : dashB;
            final int colorAlpha = useSolid ? solidA : dashA;
            final int zeroAbgr = useSolid ? solidZero : dashZero;

            final int a0 = arcAlpha(i, count, alphaStart, alphaEnd, alphaMult);
            final int a1 = arcAlpha(i + 1, count, alphaStart, alphaEnd, alphaMult);
            final int col0 = Standard2DPipelines.packAbgr(r, g, b, (int) (colorAlpha * (a0 / 255.0F)));
            final int col1 = Standard2DPipelines.packAbgr(r, g, b, (int) (colorAlpha * (a1 / 255.0F)));

            final float c0 = dirs[i * 2];
            final float s0 = dirs[i * 2 + 1];
            final float dx0 = c0 * cosStart - s0 * sinStart;
            final float dy0 = c0 * sinStart + s0 * cosStart;

            final float c1 = dirs[(i + 1) * 2];
            final float s1 = dirs[(i + 1) * 2 + 1];
            final float dx1 = c1 * cosStart - s1 * sinStart;
            final float dy1 = c1 * sinStart + s1 * cosStart;

            final float of0x = x + dx0 * rOuterFeather;
            final float of0y = y + dy0 * rOuterFeather;
            final float oc0x = x + dx0 * rOuterCore;
            final float oc0y = y + dy0 * rOuterCore;
            final float ic0x = x + dx0 * rInnerCore;
            final float ic0y = y + dy0 * rInnerCore;
            final float if0x = x + dx0 * rInnerFeather;
            final float if0y = y + dy0 * rInnerFeather;

            final float of1x = x + dx1 * rOuterFeather;
            final float of1y = y + dy1 * rOuterFeather;
            final float oc1x = x + dx1 * rOuterCore;
            final float oc1y = y + dy1 * rOuterCore;
            final float ic1x = x + dx1 * rInnerCore;
            final float ic1y = y + dy1 * rInnerCore;
            final float if1x = x + dx1 * rInnerFeather;
            final float if1y = y + dy1 * rInnerFeather;

            // 外羽化带
            p = putSolidQuad(dst, p, of0x, of0y, zeroAbgr, oc0x, oc0y, col0, of1x, of1y, zeroAbgr, oc1x, oc1y, col1);
            // 实心主体带
            p = putSolidQuad(dst, p, oc0x, oc0y, col0, ic0x, ic0y, col0, oc1x, oc1y, col1, ic1x, ic1y, col1);
            // 内羽化带
            p = putSolidQuad(dst, p, ic0x, ic0y, col0, if0x, if0y, zeroAbgr, ic1x, ic1y, col1, if1x, if1y, zeroAbgr);
        }
    }

    private static int putSolidQuad(final ByteBuffer dst, final int offset,
                                    final float a0x, final float a0y, final int a0Col,
                                    final float b0x, final float b0y, final int b0Col,
                                    final float a1x, final float a1y, final int a1Col,
                                    final float b1x, final float b1y, final int b1Col) {
        int p = offset;
        p = putSolidVertex(dst, p, a0x, a0y, a0Col);
        p = putSolidVertex(dst, p, b0x, b0y, b0Col);
        p = putSolidVertex(dst, p, a1x, a1y, a1Col);
        p = putSolidVertex(dst, p, b0x, b0y, b0Col);
        p = putSolidVertex(dst, p, b1x, b1y, b1Col);
        p = putSolidVertex(dst, p, a1x, a1y, a1Col);
        return p;
    }

    private static int putSolidVertex(final ByteBuffer dst, final int offset,
                                      final float x, final float y, final int abgr) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putInt(offset + 8, abgr);
        return offset + SOLID_VERTEX_BYTES;
    }

    private static int resolveTextureId(final TextureObject texture) {
        if (texture == null) {
            return 0;
        }
        if (texture.getClass() == TextureObject.class) {
            return texture.getTextureId();
        }
        texture.bind();
        return BridgeSupport.currentRecordingTexture2d();
    }

    private static void submitSegment(final CommandSegment segment) {
        boolean submitted = false;
        try {
            BridgeSupport.submitCommandSegment(segment);
            submitted = true;
        } finally {
            if (!submitted) {
                segment.release();
            }
        }
    }

    static float arcSegmentCount(final float span, final float radius, final float segmentLength) {
        if (!Float.isFinite(span) || !Float.isFinite(radius)
                || !Float.isFinite(segmentLength)
                || span <= 0.0F || radius <= 0.0F || segmentLength <= 0.0F) {
            return -1.0F;
        }
        final double raw = Math.ceil((double) span * (double) radius / (double) segmentLength);
        if (raw <= ADAPTIVE_SEGMENT_THRESHOLD) {
            float count = (float) Math.ceil(span * radius / segmentLength);
            if ((int) count % 4 != 0) {
                count = (int) count / 4 * 4 + 4;
            }
            return count;
        }
        return adaptiveSegmentCount(span, radius, raw, 4);
    }

    static float lineArcSegmentCount(final float span, final float radius, final float segmentLength, final int dashSegments, final boolean dashed) {
        if (!Float.isFinite(span) || !Float.isFinite(radius)
                || !Float.isFinite(segmentLength)
                || span <= 0.0F || radius <= 0.0F || segmentLength <= 0.0F) {
            return -1.0F;
        }
        final int align = dashed ? normalizeDashSegments(dashSegments) : 4;
        final double raw = Math.ceil((double) span * (double) radius / (double) segmentLength);
        if (raw <= ADAPTIVE_SEGMENT_THRESHOLD) {
            float count = (float) Math.ceil(span * radius / segmentLength);
            if ((int) count % align != 0) {
                count = (int) count / align * align + align;
            }
            return count;
        }
        return adaptiveSegmentCount(span, radius, raw, align);
    }

    private static float adaptiveSegmentCount(final float span, final float radius, final double raw, final int align) {
        final double sagittaLimit = Math.ceil(
                (double) span * Math.sqrt((double) radius / (8.0 * MAX_CHORD_ERROR_PX)));
        final int target = (int) Math.min(raw, Math.min(
                (double) MAX_ARC_SEGMENTS,
                Math.max((double) ADAPTIVE_SEGMENT_THRESHOLD, sagittaLimit)));
        return (float) alignToCap(target, align);
    }

    private static int alignToCap(final int target, final int align) {
        if (align <= 1 || target % align == 0) {
            return Math.min(target, MAX_ARC_SEGMENTS);
        }
        final int up = (target / align + 1) * align;
        if (up > 0 && up <= MAX_ARC_SEGMENTS) {
            return up;
        }
        if (align <= MAX_ARC_SEGMENTS) {
            return Math.max(align, (MAX_ARC_SEGMENTS / align) * align);
        }
        return MAX_ARC_SEGMENTS;
    }

    static int normalizeDashSegments(final int dashSegments) {
        return dashSegments <= 0 ? 1 : dashSegments;
    }

    static float[] directions(final float step, final float count) {
        if (!Float.isFinite(step) || !Float.isFinite(count) || count < 0.0F) {
            return EMPTY;
        }
        final int n = (int) count;
        if (n > MAX_CACHED_SEGMENTS) {
            return computeDirections(step, n);
        }
        final long key = (long) Float.floatToRawIntBits(step) << 32 | n & 0xFFFFFFFFL;
        final var cache = DIRECTION_CACHE.get();
        float[] entry = cache.get(key);
        if (entry != null) {
            return entry;
        }
        entry = computeDirections(step, n);
        if (cache.size() < MAX_ENTRIES) {
            cache.put(key, entry);
        }
        return entry;
    }

    private static float[] computeDirections(final float step, final int n) {
        final float[] entry = new float[(n + 1) * 2];
        for (int i = 0; i <= n; i++) {
            final float angle = step * i;
            entry[i * 2] = (float) Math.cos(angle);
            entry[i * 2 + 1] = (float) Math.sin(angle);
        }
        return entry;
    }

    static int cacheSize() {
        return DIRECTION_CACHE.get().size();
    }

    static void clearCache() {
        DIRECTION_CACHE.remove();
    }

}

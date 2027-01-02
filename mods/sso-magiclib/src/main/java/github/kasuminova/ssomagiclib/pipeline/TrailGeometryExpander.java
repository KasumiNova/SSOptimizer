package github.kasuminova.ssomagiclib.pipeline;

import github.kasuminova.ssoptimizer.api.concurrent.FrameRangeScheduler;
import org.jspecify.annotations.Nullable;

public final class TrailGeometryExpander {

    private static final int PARALLEL_TRAIL_THRESHOLD = 16;
    private static final int PARALLEL_QUAD_THRESHOLD  = 256;

    private TrailGeometryExpander() {
    }

    public static void expandAll(TrailFrameData data, @Nullable FrameRangeScheduler scheduler) {
        int count = data.trailCount();
        if (count <= 0) {
            return;
        }
        if (scheduler != null
                && scheduler.workerCount() > 1
                && (count >= PARALLEL_TRAIL_THRESHOLD || data.totalMaxQuads() >= PARALLEL_QUAD_THRESHOLD)) {
            int minGrain = Math.max(4, count / (scheduler.workerCount() * 4));
            scheduler.executeRanges(count, minGrain, (start, end) -> expandRange(data, start, end));
        } else {
            expandRange(data, 0, count);
        }
    }

    public static void expandRange(TrailFrameData data, int orderStart, int orderEnd) {
        float llx = data.llx();
        float lly = data.lly();
        float vpMaxX = llx + data.visibleWidth();
        float vpMaxY = lly + data.visibleHeight();
        boolean everythingNear = data.isEverythingNearViewport();

        float[] partX = data.partXArray();
        float[] partY = data.partYArray();
        float[] partHalfSize = data.partHalfSizeArray();
        float[] partCos = data.partCosArray();
        float[] partSin = data.partSinArray();
        int[] partRgb = data.partRgbArray();
        float[] partOpacity = data.partOpacityArray();
        float[] partTexLoopLen = data.partTexLoopLenArray();
        int[] out = data.vertexWordsArray();

        for (int o = orderStart; o < orderEnd; o++) {
            int trailIdx = data.orderedTrailIdx(o);
            int partStart = data.trailPartStart(trailIdx);
            int size = data.trailPartCount(trailIdx);
            if (size <= 1) {
                data.setOrderedWrittenQuads(o, 0);
                continue;
            }
            int texSlot = data.orderedTexSlot(o);
            int wordCursor = data.orderedQuadBase(o) * TrailFrameData.QUAD_WORDS;
            float scrollOffset = data.trailScrollOffset(trailIdx);
            float texPos = data.trailNewestTexOffset(trailIdx);
            boolean forward = data.trailForwardProp(trailIdx);

            int writtenQuads = forward
                    ? expandForward(partStart, size, texSlot, scrollOffset, texPos,
                            everythingNear, llx, lly, vpMaxX, vpMaxY,
                            partX, partY, partHalfSize, partCos, partSin, partRgb, partOpacity, partTexLoopLen,
                            out, wordCursor)
                    : expandBackward(partStart, size, texSlot, scrollOffset, texPos,
                            everythingNear, llx, lly, vpMaxX, vpMaxY,
                            partX, partY, partHalfSize, partCos, partSin, partRgb, partOpacity, partTexLoopLen,
                            out, wordCursor);
            data.setOrderedWrittenQuads(o, writtenQuads);
        }
    }

    private static int expandForward(int partStart,
                                     int size,
                                     int texSlot,
                                     float scrollOffset,
                                     float texPos,
                                     boolean everythingNear,
                                     float llx,
                                     float lly,
                                     float vpMaxX,
                                     float vpMaxY,
                                     float[] partX,
                                     float[] partY,
                                     float[] partHalfSize,
                                     float[] partCos,
                                     float[] partSin,
                                     int[] partRgb,
                                     float[] partOpacity,
                                     float[] partTexLoopLen,
                                     int[] out,
                                     int wordCursor) {
        int written = 0;
        int limit = size - 1;
        float invSize = 1.0f / size;

        for (int i = 0; i < limit; i++) {
            int idxA = partStart + i;
            int idxB = idxA + 1;

            float ax = partX[idxA];
            float ay = partY[idxA];
            float bx = partX[idxB];
            float by = partY[idxB];
            float dx = bx - ax;
            float dy = by - ay;
            float dist = (float) Math.sqrt((double) dx * dx + (double) dy * dy);
            float loopLen = partTexLoopLen[idxA];
            float nextTexPos = loopLen <= 0.0f ? (i + 1) * invSize : (texPos + dist / loopLen);

            if (!everythingNear && !TrailPartMath.isPointNearViewport(ax, ay, dist * 2.0f, llx, lly, vpMaxX, vpMaxY)) {
                texPos = nextTexPos;
                continue;
            }

            float halfA = partHalfSize[idxA];
            float offAx = halfA * partSin[idxA];
            float offAy = -halfA * partCos[idxA];
            float halfB = partHalfSize[idxB];
            float offBx = halfB * partSin[idxB];
            float offBy = -halfB * partCos[idxB];

            float endAlphaA = TrailPartMath.endpointOpacityFactor(i, size);
            int rgbaA = TrailPartMath.packRgba(partRgb[idxA], (int) (partOpacity[idxA] * endAlphaA * 255.0f));
            float vA = texPos + scrollOffset;

            texPos = nextTexPos;
            float endAlphaB = TrailPartMath.endpointOpacityFactor(i + 1, size);
            int rgbaB = TrailPartMath.packRgba(partRgb[idxB], (int) (partOpacity[idxB] * endAlphaB * 255.0f));
            float vB = texPos + scrollOffset;

            wordCursor = writeQuad(
                    out, wordCursor,
                    ax + offAx, ay + offAy,
                    ax - offAx, ay - offAy,
                    bx - offBx, by - offBy,
                    bx + offBx, by + offBy,
                    vA, vB, rgbaA, rgbaB, texSlot);
            written++;
        }
        return written;
    }

    private static int expandBackward(int partStart,
                                      int size,
                                      int texSlot,
                                      float scrollOffset,
                                      float texPos,
                                      boolean everythingNear,
                                      float llx,
                                      float lly,
                                      float vpMaxX,
                                      float vpMaxY,
                                      float[] partX,
                                      float[] partY,
                                      float[] partHalfSize,
                                      float[] partCos,
                                      float[] partSin,
                                      int[] partRgb,
                                      float[] partOpacity,
                                      float[] partTexLoopLen,
                                      int[] out,
                                      int wordCursor) {
        int written = 0;
        float invSize = 1.0f / size;

        for (int i = size - 1; i > 0; i--) {
            int idxA = partStart + i;
            int idxB = idxA - 1;

            float ax = partX[idxA];
            float ay = partY[idxA];
            float bx = partX[idxB];
            float by = partY[idxB];
            float dx = bx - ax;
            float dy = by - ay;
            float dist = (float) Math.sqrt((double) dx * dx + (double) dy * dy);
            float loopLen = partTexLoopLen[idxA];
            float nextTexPos = loopLen <= 0.0f ? (i - 1) * invSize : (texPos + dist / loopLen);

            if (!everythingNear && !TrailPartMath.isPointNearViewport(ax, ay, dist * 2.0f, llx, lly, vpMaxX, vpMaxY)) {
                texPos = nextTexPos;
                continue;
            }

            float halfA = partHalfSize[idxA];
            float offAx = halfA * partSin[idxA];
            float offAy = -halfA * partCos[idxA];
            float halfB = partHalfSize[idxB];
            float offBx = halfB * partSin[idxB];
            float offBy = -halfB * partCos[idxB];

            float endAlphaA = TrailPartMath.endpointOpacityFactor(i, size);
            int rgbaA = TrailPartMath.packRgba(partRgb[idxA], (int) (partOpacity[idxA] * endAlphaA * 255.0f));
            float vA = texPos + scrollOffset;

            texPos = nextTexPos;
            float endAlphaB = TrailPartMath.endpointOpacityFactor(i - 1, size);
            int rgbaB = TrailPartMath.packRgba(partRgb[idxB], (int) (partOpacity[idxB] * endAlphaB * 255.0f));
            float vB = texPos + scrollOffset;

            wordCursor = writeQuad(
                    out, wordCursor,
                    ax + offAx, ay + offAy,
                    ax - offAx, ay - offAy,
                    bx - offBx, by - offBy,
                    bx + offBx, by + offBy,
                    vA, vB, rgbaA, rgbaB, texSlot);
            written++;
        }
        return written;
    }

    private static int writeQuad(int[] out, int off,
                                 float x0, float y0,
                                 float x1, float y1,
                                 float x2, float y2,
                                 float x3, float y3,
                                 float vA, float vB,
                                 int rgbaA, int rgbaB,
                                 int texSlot) {
        int u0 = 0; // Float.floatToRawIntBits(0.0f) == 0
        int u1 = 0x3F800000; // Float.floatToRawIntBits(1.0f)
        int vABits = Float.floatToRawIntBits(vA);
        int vBBits = Float.floatToRawIntBits(vB);

        out[off] = Float.floatToRawIntBits(x0);
        out[off + 1] = Float.floatToRawIntBits(y0);
        out[off + 2] = u0;
        out[off + 3] = vABits;
        out[off + 4] = rgbaA;
        out[off + 5] = texSlot;

        out[off + 6] = Float.floatToRawIntBits(x1);
        out[off + 7] = Float.floatToRawIntBits(y1);
        out[off + 8] = u1;
        out[off + 9] = vABits;
        out[off + 10] = rgbaA;
        out[off + 11] = texSlot;

        out[off + 12] = Float.floatToRawIntBits(x2);
        out[off + 13] = Float.floatToRawIntBits(y2);
        out[off + 14] = u1;
        out[off + 15] = vBBits;
        out[off + 16] = rgbaB;
        out[off + 17] = texSlot;

        out[off + 18] = Float.floatToRawIntBits(x3);
        out[off + 19] = Float.floatToRawIntBits(y3);
        out[off + 20] = u0;
        out[off + 21] = vBBits;
        out[off + 22] = rgbaB;
        out[off + 23] = texSlot;

        return off + TrailFrameData.QUAD_WORDS;
    }

}

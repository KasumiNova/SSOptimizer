package github.kasuminova.ssomagiclib.pipeline;

import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

public final class TrailFrameData {

    public static final int VERTEX_WORDS        = 6;
    public static final int VERTEX_STRIDE_BYTES = VERTEX_WORDS * Integer.BYTES;
    public static final int QUAD_VERTICES       = 4;
    public static final int QUAD_WORDS          = QUAD_VERTICES * VERTEX_WORDS;

    private static final int INITIAL_PART_CAPACITY     = 1024;
    private static final int INITIAL_TRAIL_CAPACITY    = 128;
    private static final int INITIAL_BATCH_CAPACITY    = 16;
    private static final int INITIAL_SLOT_TEX_CAPACITY = 64;

    private float   llx;
    private float   lly;
    private float   visibleWidth;
    private float   visibleHeight;
    private boolean everythingNearViewport;

    private int     partCount;
    private float[] partX          = new float[INITIAL_PART_CAPACITY];
    private float[] partY          = new float[INITIAL_PART_CAPACITY];
    private float[] partHalfSize   = new float[INITIAL_PART_CAPACITY];
    private float[] partCos        = new float[INITIAL_PART_CAPACITY];
    private float[] partSin        = new float[INITIAL_PART_CAPACITY];
    private int[]   partRgb        = new int[INITIAL_PART_CAPACITY];
    private float[] partOpacity    = new float[INITIAL_PART_CAPACITY];
    private float[] partTexLoopLen = new float[INITIAL_PART_CAPACITY];

    private int       trailCount;
    private int[]     trailPartStart       = new int[INITIAL_TRAIL_CAPACITY];
    private int[]     trailPartCount       = new int[INITIAL_TRAIL_CAPACITY];
    private int[]     trailBlendSrc        = new int[INITIAL_TRAIL_CAPACITY];
    private int[]     trailBlendDst        = new int[INITIAL_TRAIL_CAPACITY];
    private int[]     trailTexId           = new int[INITIAL_TRAIL_CAPACITY];
    private float[]   trailScrollOffset    = new float[INITIAL_TRAIL_CAPACITY];
    private float[]   trailNewestTexOffset = new float[INITIAL_TRAIL_CAPACITY];
    private boolean[] trailForwardProp     = new boolean[INITIAL_TRAIL_CAPACITY];

    private int[] orderedTrailIdx     = new int[INITIAL_TRAIL_CAPACITY];
    private int[] orderedTexSlot      = new int[INITIAL_TRAIL_CAPACITY];
    private int[] orderedQuadBase     = new int[INITIAL_TRAIL_CAPACITY];
    private int[] orderedWrittenQuads = new int[INITIAL_TRAIL_CAPACITY];
    private int   totalMaxQuads;

    private int   batchCount;
    private int[] batchBlendSrc   = new int[INITIAL_BATCH_CAPACITY];
    private int[] batchBlendDst   = new int[INITIAL_BATCH_CAPACITY];
    private int[] batchOrderStart = new int[INITIAL_BATCH_CAPACITY];
    private int[] batchOrderCount = new int[INITIAL_BATCH_CAPACITY];
    private int[] batchSlotOffset = new int[INITIAL_BATCH_CAPACITY];
    private int[] batchSlotCount  = new int[INITIAL_BATCH_CAPACITY];

    private int   batchSlotTexCount;
    private int[] batchSlotTextures = new int[INITIAL_SLOT_TEX_CAPACITY];

    private int[] vertexWords = new int[INITIAL_PART_CAPACITY * QUAD_WORDS];

    public void reset(float llx, float lly, float visibleWidth, float visibleHeight, boolean everythingNearViewport) {
        this.llx = llx;
        this.lly = lly;
        this.visibleWidth = visibleWidth;
        this.visibleHeight = visibleHeight;
        this.everythingNearViewport = everythingNearViewport;
        this.partCount = 0;
        this.trailCount = 0;
        this.totalMaxQuads = 0;
        this.batchCount = 0;
        this.batchSlotTexCount = 0;
    }

    public int reserveParts(int count) {
        int start = partCount;
        int needed = start + count;
        if (needed > partX.length) {
            int next = growCapacity(partX.length, needed);
            partX = Arrays.copyOf(partX, next);
            partY = Arrays.copyOf(partY, next);
            partHalfSize = Arrays.copyOf(partHalfSize, next);
            partCos = Arrays.copyOf(partCos, next);
            partSin = Arrays.copyOf(partSin, next);
            partRgb = Arrays.copyOf(partRgb, next);
            partOpacity = Arrays.copyOf(partOpacity, next);
            partTexLoopLen = Arrays.copyOf(partTexLoopLen, next);
        }
        partCount = needed;
        return start;
    }

    public void setPart(int index,
                        float x,
                        float y,
                        float halfSize,
                        float cosA,
                        float sinA,
                        int rgb24,
                        float opacity,
                        float texLoopLen) {
        partX[index] = x;
        partY[index] = y;
        partHalfSize[index] = halfSize;
        partCos[index] = cosA;
        partSin[index] = sinA;
        partRgb[index] = rgb24;
        partOpacity[index] = opacity;
        partTexLoopLen[index] = texLoopLen;
    }

    public int addTrail(int partStart,
                        int count,
                        int blendSrc,
                        int blendDst,
                        int texId,
                        float scrollOffset,
                        float newestTexOffset,
                        boolean forwardProp) {
        int idx = trailCount;
        if (idx >= trailPartStart.length) {
            int next = growCapacity(trailPartStart.length, idx + 1);
            trailPartStart = Arrays.copyOf(trailPartStart, next);
            trailPartCount = Arrays.copyOf(trailPartCount, next);
            trailBlendSrc = Arrays.copyOf(trailBlendSrc, next);
            trailBlendDst = Arrays.copyOf(trailBlendDst, next);
            trailTexId = Arrays.copyOf(trailTexId, next);
            trailScrollOffset = Arrays.copyOf(trailScrollOffset, next);
            trailNewestTexOffset = Arrays.copyOf(trailNewestTexOffset, next);
            trailForwardProp = Arrays.copyOf(trailForwardProp, next);
            orderedTrailIdx = Arrays.copyOf(orderedTrailIdx, next);
            orderedTexSlot = Arrays.copyOf(orderedTexSlot, next);
            orderedQuadBase = Arrays.copyOf(orderedQuadBase, next);
            orderedWrittenQuads = Arrays.copyOf(orderedWrittenQuads, next);
        }
        trailPartStart[idx] = partStart;
        trailPartCount[idx] = count;
        trailBlendSrc[idx] = blendSrc;
        trailBlendDst[idx] = blendDst;
        trailTexId[idx] = texId;
        trailScrollOffset[idx] = scrollOffset;
        trailNewestTexOffset[idx] = newestTexOffset;
        trailForwardProp[idx] = forwardProp;
        trailCount = idx + 1;
        return idx;
    }

    public void resetPlan() {
        batchCount = 0;
        batchSlotTexCount = 0;
        totalMaxQuads = 0;
    }

    public void setOrderedEntry(int orderIndex, int trailIndex, int texSlot, int quadBase) {
        orderedTrailIdx[orderIndex] = trailIndex;
        orderedTexSlot[orderIndex] = texSlot;
        orderedQuadBase[orderIndex] = quadBase;
        orderedWrittenQuads[orderIndex] = 0;
    }

    public void setOrderedWrittenQuads(int orderIndex, int writtenQuads) {
        orderedWrittenQuads[orderIndex] = writtenQuads;
    }

    public void addBatch(int blendSrc,
                         int blendDst,
                         int orderStart,
                         int orderCount,
                         int[] slotTextures,
                         int slotCount) {
        int b = batchCount;
        if (b >= batchBlendSrc.length) {
            int next = growCapacity(batchBlendSrc.length, b + 1);
            batchBlendSrc = Arrays.copyOf(batchBlendSrc, next);
            batchBlendDst = Arrays.copyOf(batchBlendDst, next);
            batchOrderStart = Arrays.copyOf(batchOrderStart, next);
            batchOrderCount = Arrays.copyOf(batchOrderCount, next);
            batchSlotOffset = Arrays.copyOf(batchSlotOffset, next);
            batchSlotCount = Arrays.copyOf(batchSlotCount, next);
        }
        int slotOff = batchSlotTexCount;
        int neededSlotTex = slotOff + slotCount;
        if (neededSlotTex > batchSlotTextures.length) {
            batchSlotTextures = Arrays.copyOf(batchSlotTextures, growCapacity(batchSlotTextures.length, neededSlotTex));
        }
        System.arraycopy(slotTextures, 0, batchSlotTextures, slotOff, slotCount);
        batchSlotTexCount = neededSlotTex;

        batchBlendSrc[b] = blendSrc;
        batchBlendDst[b] = blendDst;
        batchOrderStart[b] = orderStart;
        batchOrderCount[b] = orderCount;
        batchSlotOffset[b] = slotOff;
        batchSlotCount[b] = slotCount;
        batchCount = b + 1;
    }

    public void finishPlan(int totalMaxQuads) {
        this.totalMaxQuads = totalMaxQuads;
        int neededWords = totalMaxQuads * QUAD_WORDS;
        if (neededWords > vertexWords.length) {
            vertexWords = new int[growCapacity(vertexWords.length, neededWords)];
        }
    }

    public float llx() {
        return llx;
    }

    public float lly() {
        return lly;
    }

    public float visibleWidth() {
        return visibleWidth;
    }

    public float visibleHeight() {
        return visibleHeight;
    }

    public boolean isEverythingNearViewport() {
        return everythingNearViewport;
    }

    public int partCount() {
        return partCount;
    }

    public int trailCount() {
        return trailCount;
    }

    public int totalMaxQuads() {
        return totalMaxQuads;
    }

    public int batchCount() {
        return batchCount;
    }

    public float[] partXArray() {
        return partX;
    }

    public float[] partYArray() {
        return partY;
    }

    public float[] partHalfSizeArray() {
        return partHalfSize;
    }

    public float[] partCosArray() {
        return partCos;
    }

    public float[] partSinArray() {
        return partSin;
    }

    public int[] partRgbArray() {
        return partRgb;
    }

    public float[] partOpacityArray() {
        return partOpacity;
    }

    public float[] partTexLoopLenArray() {
        return partTexLoopLen;
    }

    public int trailPartStart(int trailIdx) {
        return trailPartStart[trailIdx];
    }

    public int trailPartCount(int trailIdx) {
        return trailPartCount[trailIdx];
    }

    public int trailBlendSrc(int trailIdx) {
        return trailBlendSrc[trailIdx];
    }

    public int trailBlendDst(int trailIdx) {
        return trailBlendDst[trailIdx];
    }

    public int trailTexId(int trailIdx) {
        return trailTexId[trailIdx];
    }

    public float trailScrollOffset(int trailIdx) {
        return trailScrollOffset[trailIdx];
    }

    public float trailNewestTexOffset(int trailIdx) {
        return trailNewestTexOffset[trailIdx];
    }

    public boolean trailForwardProp(int trailIdx) {
        return trailForwardProp[trailIdx];
    }

    public int orderedTrailIdx(int orderIdx) {
        return orderedTrailIdx[orderIdx];
    }

    public int orderedTexSlot(int orderIdx) {
        return orderedTexSlot[orderIdx];
    }

    public int orderedQuadBase(int orderIdx) {
        return orderedQuadBase[orderIdx];
    }

    public int orderedWrittenQuads(int orderIdx) {
        return orderedWrittenQuads[orderIdx];
    }

    public int batchBlendSrc(int batchIdx) {
        return batchBlendSrc[batchIdx];
    }

    public int batchBlendDst(int batchIdx) {
        return batchBlendDst[batchIdx];
    }

    public int batchOrderStart(int batchIdx) {
        return batchOrderStart[batchIdx];
    }

    public int batchOrderCount(int batchIdx) {
        return batchOrderCount[batchIdx];
    }

    public int batchSlotOffset(int batchIdx) {
        return batchSlotOffset[batchIdx];
    }

    public int batchSlotCount(int batchIdx) {
        return batchSlotCount[batchIdx];
    }

    public int[] batchSlotTexturesArray() {
        return batchSlotTextures;
    }

    public int[] vertexWordsArray() {
        return vertexWords;
    }

    private static int growCapacity(int current, int needed) {
        int next = Math.max(16, current);
        while (next < needed) {
            next = next + (next >>> 1);
            if (next < 0) {
                return needed;
            }
        }
        return next;
    }

    public static final class Pool {

        private static final int MAX_POOLED = 6;

        private final ConcurrentLinkedQueue<TrailFrameData> queue = new ConcurrentLinkedQueue<>();

        private final AtomicInteger size = new AtomicInteger();

        public TrailFrameData acquire(float llx, float lly, float visibleWidth, float visibleHeight,
                                      boolean everythingNearViewport) {
            TrailFrameData data = queue.poll();
            if (data != null) {
                size.decrementAndGet();
            } else {
                data = new TrailFrameData();
            }
            data.reset(llx, lly, visibleWidth, visibleHeight, everythingNearViewport);
            return data;
        }

        public void release(TrailFrameData data) {
            if (data == null) {
                return;
            }
            if (size.incrementAndGet() <= MAX_POOLED) {
                queue.offer(data);
            } else {
                size.decrementAndGet();
            }
        }

    }

}

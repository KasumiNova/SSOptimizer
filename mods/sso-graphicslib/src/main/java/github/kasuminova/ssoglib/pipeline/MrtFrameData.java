package github.kasuminova.ssoglib.pipeline;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;

public final class MrtFrameData {
    private static final int INITIAL_INSTANCE_CAPACITY = 512;
    private static final int INITIAL_SEGMENT_CAPACITY = 16;
    private static final int INITIAL_STENCIL_CAPACITY = 16;
    public static final int NO_STENCIL = -1;

    public static final class Pool {
        private static final int CAPACITY = 8;
        private final AtomicReferenceArray<MrtFrameData> slots = new AtomicReferenceArray<>(CAPACITY);

        public MrtFrameData acquire() {
            for (int i = 0; i < CAPACITY; i++) {
                if (slots.get(i) != null) {
                    MrtFrameData item = slots.getAndSet(i, null);
                    if (item != null) {
                        item.reset();
                        return item;
                    }
                }
            }
            return new MrtFrameData();
        }

        public void recycle(MrtFrameData data) {
            if (data == null) {
                return;
            }
            data.reset();
            for (int i = 0; i < CAPACITY; i++) {
                if (slots.get(i) == null && slots.compareAndSet(i, null, data)) {
                    return;
                }
            }
        }
    }

    private float llx;
    private float lly;
    private float visibleWidth;
    private float visibleHeight;
    private int viewportWidth;
    private int viewportHeight;
    private boolean clearBeforeRender;

    private float[] pivotX = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] pivotY = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] width = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] height = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] centerX = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] centerY = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] spriteAngleDeg = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] normAngleDeg = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] texX = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] texY = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] texW = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] texH = new float[INITIAL_INSTANCE_CAPACITY];
    private int[] packedMatRgba = new int[INITIAL_INSTANCE_CAPACITY];
    private float[] oneMinusFlatness = new float[INITIAL_INSTANCE_CAPACITY];
    private float[] normSurfAlpha = new float[INITIAL_INSTANCE_CAPACITY];
    private int[] baseTex = new int[INITIAL_INSTANCE_CAPACITY];
    private int[] matTex = new int[INITIAL_INSTANCE_CAPACITY];
    private int[] normTex = new int[INITIAL_INSTANCE_CAPACITY];
    private int[] surfTex = new int[INITIAL_INSTANCE_CAPACITY];
    private int instanceCount;

    private int[] segStart = new int[INITIAL_SEGMENT_CAPACITY];
    private int[] segCount = new int[INITIAL_SEGMENT_CAPACITY];
    private int[] segBlendSrc = new int[INITIAL_SEGMENT_CAPACITY];
    private int[] segBlendDst = new int[INITIAL_SEGMENT_CAPACITY];
    private boolean[] segWriteNormSurf = new boolean[INITIAL_SEGMENT_CAPACITY];
    private int[] segStencilIndex = new int[INITIAL_SEGMENT_CAPACITY];
    private int segmentCount;

    private float[][] stencilTrisXy = new float[INITIAL_STENCIL_CAPACITY][];
    private float[] stencilShipX = new float[INITIAL_STENCIL_CAPACITY];
    private float[] stencilShipY = new float[INITIAL_STENCIL_CAPACITY];
    private float[] stencilShipFacingRad = new float[INITIAL_STENCIL_CAPACITY];
    private int stencilCount;

    private boolean currentWriteNormSurf = true;

    public void reset() {
        if (stencilCount > 0) {
            Arrays.fill(stencilTrisXy, 0, stencilCount, null);
        }
        instanceCount = 0;
        segmentCount = 0;
        stencilCount = 0;
        currentWriteNormSurf = true;
        clearBeforeRender = false;
    }

    public void configureFrame(float llx, float lly, float visibleWidth, float visibleHeight,
                               int viewportWidth, int viewportHeight, boolean clearBeforeRender) {
        this.llx = llx;
        this.lly = lly;
        this.visibleWidth = visibleWidth;
        this.visibleHeight = visibleHeight;
        this.viewportWidth = viewportWidth;
        this.viewportHeight = viewportHeight;
        this.clearBeforeRender = clearBeforeRender;
    }

    public void setWriteNormSurf(boolean enabled) {
        this.currentWriteNormSurf = enabled;
    }

    public boolean isWriteNormSurf() {
        return currentWriteNormSurf;
    }

    public int addStencilMask(float[] localTrisXy, float shipX, float shipY, float shipFacingRad) {
        int idx = stencilCount;
        ensureStencilCapacity(idx + 1);
        stencilTrisXy[idx] = localTrisXy;
        stencilShipX[idx] = shipX;
        stencilShipY[idx] = shipY;
        stencilShipFacingRad[idx] = shipFacingRad;
        stencilCount = idx + 1;
        return idx;
    }

    public void addInstance(int baseTexId, int matTexId, int normTexId, int surfTexId,
                            int blendSrc, int blendDst,
                            float pivotX, float pivotY,
                            float width, float height,
                            float resolvedCenterX, float resolvedCenterY,
                            float spriteAngleDeg,
                            float texX, float texY, float texW, float texH,
                            int packedMatRgba,
                            float normAngleDeg, float oneMinusFlatness, float normSurfAlpha) {
        addInstanceWithStencil(
                NO_STENCIL,
                baseTexId, matTexId, normTexId, surfTexId,
                blendSrc, blendDst,
                pivotX, pivotY,
                width, height,
                resolvedCenterX, resolvedCenterY,
                spriteAngleDeg,
                texX, texY, texW, texH,
                packedMatRgba,
                normAngleDeg, oneMinusFlatness, normSurfAlpha);
    }

    public void addInstanceWithStencil(int stencilIndex,
                                       int baseTexId, int matTexId, int normTexId, int surfTexId,
                                       int blendSrc, int blendDst,
                                       float pivotX, float pivotY,
                                       float width, float height,
                                       float resolvedCenterX, float resolvedCenterY,
                                       float spriteAngleDeg,
                                       float texX, float texY, float texW, float texH,
                                       int packedMatRgba,
                                       float normAngleDeg, float oneMinusFlatness, float normSurfAlpha) {
        if (baseTexId <= 0) {
            return;
        }
        int effStencil = (stencilIndex >= 0 && stencilIndex < stencilCount) ? stencilIndex : NO_STENCIL;
        int idx = instanceCount;
        ensureInstanceCapacity(idx + 1);

        int effMat = matTexId > 0 ? matTexId : 0;
        int effNorm = (normTexId > 0 && oneMinusFlatness >= -0.5f) ? normTexId : 0;
        int effSurf = surfTexId > 0 ? surfTexId : 0;
        float effFlatness = effNorm > 0 ? oneMinusFlatness : -1.0f;

        this.pivotX[idx] = pivotX;
        this.pivotY[idx] = pivotY;
        this.width[idx] = width;
        this.height[idx] = height;
        this.centerX[idx] = resolvedCenterX;
        this.centerY[idx] = resolvedCenterY;
        this.spriteAngleDeg[idx] = spriteAngleDeg;
        this.normAngleDeg[idx] = normAngleDeg;
        this.texX[idx] = texX;
        this.texY[idx] = texY;
        this.texW[idx] = texW;
        this.texH[idx] = texH;
        this.packedMatRgba[idx] = packedMatRgba;
        this.oneMinusFlatness[idx] = effFlatness;
        this.normSurfAlpha[idx] = normSurfAlpha;
        this.baseTex[idx] = baseTexId;
        this.matTex[idx] = effMat;
        this.normTex[idx] = effNorm;
        this.surfTex[idx] = effSurf;
        instanceCount = idx + 1;

        if (segmentCount > 0) {
            int last = segmentCount - 1;
            if (segBlendSrc[last] == blendSrc
                    && segBlendDst[last] == blendDst
                    && segWriteNormSurf[last] == currentWriteNormSurf
                    && segStencilIndex[last] == effStencil) {
                segCount[last]++;
                return;
            }
        }
        int segIdx = segmentCount;
        ensureSegmentCapacity(segIdx + 1);
        segStart[segIdx] = idx;
        segCount[segIdx] = 1;
        segBlendSrc[segIdx] = blendSrc;
        segBlendDst[segIdx] = blendDst;
        segWriteNormSurf[segIdx] = currentWriteNormSurf;
        segStencilIndex[segIdx] = effStencil;
        segmentCount = segIdx + 1;
    }

    public static float resolveCenterX(float centerX, float centerY, float width) {
        return (centerX != -1.0f && centerY != -1.0f) ? centerX : width * 0.5f;
    }

    public static float resolveCenterY(float centerX, float centerY, float height) {
        return (centerX != -1.0f && centerY != -1.0f) ? centerY : height * 0.5f;
    }

    public static int packRgbaUnorm8(float r, float g, float b, float a) {
        int ri = toByteChannel(r);
        int gi = toByteChannel(g);
        int bi = toByteChannel(b);
        int ai = toByteChannel(a);
        return ri | (gi << 8) | (bi << 16) | (ai << 24);
    }

    private static int toByteChannel(float value) {
        if (value <= 0.0f) {
            return 0;
        }
        if (value >= 1.0f) {
            return 255;
        }
        return (int) (value * 255.0f + 0.5f);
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

    public int viewportWidth() {
        return viewportWidth;
    }

    public int viewportHeight() {
        return viewportHeight;
    }

    public boolean clearBeforeRender() {
        return clearBeforeRender;
    }

    public int instanceCount() {
        return instanceCount;
    }

    public boolean isEmpty() {
        return instanceCount == 0;
    }

    public int segmentCount() {
        return segmentCount;
    }

    public int segStart(int segIndex) {
        return segStart[segIndex];
    }

    public int segCount(int segIndex) {
        return segCount[segIndex];
    }

    public int segBlendSrc(int segIndex) {
        return segBlendSrc[segIndex];
    }

    public int segBlendDst(int segIndex) {
        return segBlendDst[segIndex];
    }

    public boolean segWriteNormSurf(int segIndex) {
        return segWriteNormSurf[segIndex];
    }

    public int segStencilIndex(int segIndex) {
        return segStencilIndex[segIndex];
    }

    public int stencilCount() {
        return stencilCount;
    }

    public float[] stencilTrisXy(int stencilIndex) {
        return stencilTrisXy[stencilIndex];
    }

    public float stencilShipX(int stencilIndex) {
        return stencilShipX[stencilIndex];
    }

    public float stencilShipY(int stencilIndex) {
        return stencilShipY[stencilIndex];
    }

    public float stencilShipFacingRad(int stencilIndex) {
        return stencilShipFacingRad[stencilIndex];
    }

    public float pivotX(int index) {
        return pivotX[index];
    }

    public float pivotY(int index) {
        return pivotY[index];
    }

    public float width(int index) {
        return width[index];
    }

    public float height(int index) {
        return height[index];
    }

    public float centerX(int index) {
        return centerX[index];
    }

    public float centerY(int index) {
        return centerY[index];
    }

    public float spriteAngleDeg(int index) {
        return spriteAngleDeg[index];
    }

    public float normAngleDeg(int index) {
        return normAngleDeg[index];
    }

    public float texX(int index) {
        return texX[index];
    }

    public float texY(int index) {
        return texY[index];
    }

    public float texW(int index) {
        return texW[index];
    }

    public float texH(int index) {
        return texH[index];
    }

    public int packedMatRgba(int index) {
        return packedMatRgba[index];
    }

    public float oneMinusFlatness(int index) {
        return oneMinusFlatness[index];
    }

    public float normSurfAlpha(int index) {
        return normSurfAlpha[index];
    }

    public int baseTex(int index) {
        return baseTex[index];
    }

    public int matTex(int index) {
        return matTex[index];
    }

    public int normTex(int index) {
        return normTex[index];
    }

    public int surfTex(int index) {
        return surfTex[index];
    }

    private void ensureInstanceCapacity(int required) {
        int current = pivotX.length;
        if (required <= current) {
            return;
        }
        int next = current * 2;
        while (next < required) {
            next *= 2;
        }
        pivotX = Arrays.copyOf(pivotX, next);
        pivotY = Arrays.copyOf(pivotY, next);
        width = Arrays.copyOf(width, next);
        height = Arrays.copyOf(height, next);
        centerX = Arrays.copyOf(centerX, next);
        centerY = Arrays.copyOf(centerY, next);
        spriteAngleDeg = Arrays.copyOf(spriteAngleDeg, next);
        normAngleDeg = Arrays.copyOf(normAngleDeg, next);
        texX = Arrays.copyOf(texX, next);
        texY = Arrays.copyOf(texY, next);
        texW = Arrays.copyOf(texW, next);
        texH = Arrays.copyOf(texH, next);
        packedMatRgba = Arrays.copyOf(packedMatRgba, next);
        oneMinusFlatness = Arrays.copyOf(oneMinusFlatness, next);
        normSurfAlpha = Arrays.copyOf(normSurfAlpha, next);
        baseTex = Arrays.copyOf(baseTex, next);
        matTex = Arrays.copyOf(matTex, next);
        normTex = Arrays.copyOf(normTex, next);
        surfTex = Arrays.copyOf(surfTex, next);
    }

    private void ensureSegmentCapacity(int required) {
        int current = segStart.length;
        if (required <= current) {
            return;
        }
        int next = current * 2;
        while (next < required) {
            next *= 2;
        }
        segStart = Arrays.copyOf(segStart, next);
        segCount = Arrays.copyOf(segCount, next);
        segBlendSrc = Arrays.copyOf(segBlendSrc, next);
        segBlendDst = Arrays.copyOf(segBlendDst, next);
        segWriteNormSurf = Arrays.copyOf(segWriteNormSurf, next);
        segStencilIndex = Arrays.copyOf(segStencilIndex, next);
    }

    private void ensureStencilCapacity(int required) {
        int current = stencilTrisXy.length;
        if (required <= current) {
            return;
        }
        int next = current * 2;
        while (next < required) {
            next *= 2;
        }
        stencilTrisXy = Arrays.copyOf(stencilTrisXy, next);
        stencilShipX = Arrays.copyOf(stencilShipX, next);
        stencilShipY = Arrays.copyOf(stencilShipY, next);
        stencilShipFacingRad = Arrays.copyOf(stencilShipFacingRad, next);
    }
}

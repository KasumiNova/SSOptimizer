package github.kasuminova.ssoglib.pipeline;

import org.jspecify.annotations.Nullable;

import java.util.concurrent.atomic.AtomicReferenceArray;

public final class LightFrameData {

    public static final int MAX_LIGHT_FLOATS = LightBatchPacker.MAX_LIGHTS * LightBatchPacker.FLOATS_PER_LIGHT;

    public static final class Pool {

        private static final int CAPACITY = 8;

        private final AtomicReferenceArray<@Nullable LightFrameData> slots = new AtomicReferenceArray<>(CAPACITY);

        public LightFrameData acquire() {
            for (int i = 0; i < CAPACITY; i++) {
                if (slots.get(i) != null) {
                    LightFrameData item = slots.getAndSet(i, null);
                    if (item != null) {
                        item.reset();
                        return item;
                    }
                }
            }
            return new LightFrameData();
        }

        public void recycle(@Nullable LightFrameData data) {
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

    private final float[] lightData = new float[MAX_LIGHT_FLOATS];
    private int           dirEnd;
    private int           pointEnd;
    private int           lineEnd;
    private int           coneEnd;
    private int           totalLights;

    private int     screenTex;
    private int     fgTex;
    private int     normalTex;
    private int     auxTex;
    private boolean firstScreenCopy;
    private int     rttWidth;
    private int     rttHeight;
    private float   visibleU;
    private float   visibleV;
    private int     physW;
    private int     physH;
    private boolean extraScreenClear;

    private boolean bloomEnabled;
    private int     bloomViewportW;
    private int     bloomViewportH;
    private int     hdrBufferId;
    private int     hdrBuffer2Id;
    private int     hdrBuffer3Id;
    private int     hdrTex;
    private int     hdrTex2;
    private int     hdrTex3;

    public void reset() {
        dirEnd = 0;
        pointEnd = 0;
        lineEnd = 0;
        coneEnd = 0;
        totalLights = 0;
        screenTex = 0;
        fgTex = 0;
        normalTex = 0;
        auxTex = 0;
        firstScreenCopy = false;
        rttWidth = 0;
        rttHeight = 0;
        visibleU = 0.0f;
        visibleV = 0.0f;
        physW = 0;
        physH = 0;
        extraScreenClear = false;
        bloomEnabled = false;
        bloomViewportW = 0;
        bloomViewportH = 0;
        hdrBufferId = 0;
        hdrBuffer2Id = 0;
        hdrBuffer3Id = 0;
        hdrTex = 0;
        hdrTex2 = 0;
        hdrTex3 = 0;
    }

    public void packLightsFrom(@Nullable LightBatchPacker packer) {
        if (packer == null) {
            dirEnd = 0;
            pointEnd = 0;
            lineEnd = 0;
            coneEnd = 0;
            totalLights = 0;
            return;
        }
        totalLights = packer.copyPackedTo(lightData);
        dirEnd = packer.dirEnd();
        pointEnd = packer.pointEnd();
        lineEnd = packer.lineEnd();
        coneEnd = packer.coneEnd();
    }

    public void configureScreenAndTextures(int screenTex, int fgTex, int normalTex, int auxTex,
                                           boolean firstScreenCopy, int rttWidth, int rttHeight,
                                           float visibleU, float visibleV,
                                           int physW, int physH,
                                           boolean extraScreenClear) {
        this.screenTex = screenTex;
        this.fgTex = fgTex;
        this.normalTex = normalTex;
        this.auxTex = auxTex;
        this.firstScreenCopy = firstScreenCopy;
        this.rttWidth = rttWidth;
        this.rttHeight = rttHeight;
        this.visibleU = visibleU;
        this.visibleV = visibleV;
        this.physW = physW;
        this.physH = physH;
        this.extraScreenClear = extraScreenClear;
    }

    public void configureBloom(boolean bloomEnabled, int bloomViewportW, int bloomViewportH,
                               int hdrBufferId, int hdrBuffer2Id, int hdrBuffer3Id,
                               int hdrTex, int hdrTex2, int hdrTex3) {
        this.bloomEnabled = bloomEnabled;
        this.bloomViewportW = bloomViewportW;
        this.bloomViewportH = bloomViewportH;
        this.hdrBufferId = hdrBufferId;
        this.hdrBuffer2Id = hdrBuffer2Id;
        this.hdrBuffer3Id = hdrBuffer3Id;
        this.hdrTex = hdrTex;
        this.hdrTex2 = hdrTex2;
        this.hdrTex3 = hdrTex3;
    }

    public float[] lightDataArray() {
        return lightData;
    }

    public int lightFloatCount() {
        return totalLights * LightBatchPacker.FLOATS_PER_LIGHT;
    }

    public int dirEnd() {
        return dirEnd;
    }

    public int pointEnd() {
        return pointEnd;
    }

    public int lineEnd() {
        return lineEnd;
    }

    public int coneEnd() {
        return coneEnd;
    }

    public int totalLights() {
        return totalLights;
    }

    public int screenTex() {
        return screenTex;
    }

    public int fgTex() {
        return fgTex;
    }

    public int normalTex() {
        return normalTex;
    }

    public int auxTex() {
        return auxTex;
    }

    public boolean firstScreenCopy() {
        return firstScreenCopy;
    }

    public int rttWidth() {
        return rttWidth;
    }

    public int rttHeight() {
        return rttHeight;
    }

    public float visibleU() {
        return visibleU;
    }

    public float visibleV() {
        return visibleV;
    }

    public int physW() {
        return physW;
    }

    public int physH() {
        return physH;
    }

    public boolean extraScreenClear() {
        return extraScreenClear;
    }

    public boolean bloomEnabled() {
        return bloomEnabled;
    }

    public int bloomViewportW() {
        return bloomViewportW;
    }

    public int bloomViewportH() {
        return bloomViewportH;
    }

    public int hdrBufferId() {
        return hdrBufferId;
    }

    public int hdrBuffer2Id() {
        return hdrBuffer2Id;
    }

    public int hdrBuffer3Id() {
        return hdrBuffer3Id;
    }

    public int hdrTex() {
        return hdrTex;
    }

    public int hdrTex2() {
        return hdrTex2;
    }

    public int hdrTex3() {
        return hdrTex3;
    }

}

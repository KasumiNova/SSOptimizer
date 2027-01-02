package github.kasuminova.ssoptimizer.common.render.engine;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.util.buffer.LittleEndianBytes;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;

public final class EngineInstanceCollector {

    private static final float DEG_TO_RAD = 0.017453292519943295769f;
    public static final float  TEX_PAD    = 0.01f;
    public static final float  TEX_MIN    = 0.01f;
    public static final float  TEX_MAX    = 0.99f;

    public static final int VERTEX_BYTES   = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    public static final int STRIP_VERTICES = 6;
    public static final int CORE_VERTICES  = 4;
    public static final int GLOW_VERTICES  = 4;

    private EngineInstanceCollector() {
    }

    /**
     * 单线程独占的扁平引擎实例批次，按当前帧活跃纹理桶复用数组并直接展开写入编码器数据页。
     */
    public static final class FlatBatch {

        static final int STRIP_STRIDE = 19;
        static final int CORE_STRIDE  = 11;
        static final int GLOW_STRIDE  = 14;

        private static final int INITIAL_STRIP_CAP         = 16;
        private static final int INITIAL_CORE_CAP          = 16;
        private static final int INITIAL_GLOW_CAP          = 8;
        private static final int MAX_RETAINED_BUCKETS      = 8;
        private static final int MAX_RETAINED_STRIP_FLOATS = 256 * STRIP_STRIDE;
        private static final int MAX_RETAINED_CORE_FLOATS  = 256 * CORE_STRIDE;
        private static final int MAX_RETAINED_GLOW_FLOATS  = 256 * GLOW_STRIDE;

        static final class StripBucket {

            int     textureId;
            int     count;
            float[] data = new float[INITIAL_STRIP_CAP * STRIP_STRIDE];

        }

        static final class CoreBucket {

            int     textureId;
            int     count;
            float[] data = new float[INITIAL_CORE_CAP * CORE_STRIDE];

        }

        static final class GlowBucket {

            int     textureId;
            int     count;
            float[] data = new float[INITIAL_GLOW_CAP * GLOW_STRIDE];

        }

        final ArrayList<StripBucket> strips = new ArrayList<>(4);
        final ArrayList<CoreBucket>  cores  = new ArrayList<>(2);
        final ArrayList<GlowBucket>  glows  = new ArrayList<>(2);

        private int activeStripBuckets;
        private int activeCoreBuckets;
        private int activeGlowBuckets;

        // 供 EngineNativeExecutor 同步传给 encoder.drawQuads，消除逐块 lambda 与中间 byte[] 拷贝。
        private int writeStage;
        private int writeGroup;
        private int writeStart;
        private int writeCount;

        final CommandEncoder.InstanceWriter chunkWriter = this::writeBoundChunk;

        public boolean isEmpty() {
            return activeStripBuckets == 0 && activeCoreBuckets == 0 && activeGlowBuckets == 0;
        }

        public void clear() {
            for (int i = 0; i < activeStripBuckets; i++) {
                final StripBucket b = strips.get(i);
                b.count = 0;
                if (b.data.length > MAX_RETAINED_STRIP_FLOATS) {
                    b.data = new float[INITIAL_STRIP_CAP * STRIP_STRIDE];
                }
            }
            if (strips.size() > MAX_RETAINED_BUCKETS) {
                strips.subList(MAX_RETAINED_BUCKETS, strips.size()).clear();
            }
            activeStripBuckets = 0;

            for (int i = 0; i < activeCoreBuckets; i++) {
                final CoreBucket b = cores.get(i);
                b.count = 0;
                if (b.data.length > MAX_RETAINED_CORE_FLOATS) {
                    b.data = new float[INITIAL_CORE_CAP * CORE_STRIDE];
                }
            }
            if (cores.size() > MAX_RETAINED_BUCKETS) {
                cores.subList(MAX_RETAINED_BUCKETS, cores.size()).clear();
            }
            activeCoreBuckets = 0;

            for (int i = 0; i < activeGlowBuckets; i++) {
                final GlowBucket b = glows.get(i);
                b.count = 0;
                if (b.data.length > MAX_RETAINED_GLOW_FLOATS) {
                    b.data = new float[INITIAL_GLOW_CAP * GLOW_STRIDE];
                }
            }
            if (glows.size() > MAX_RETAINED_BUCKETS) {
                glows.subList(MAX_RETAINED_BUCKETS, glows.size()).clear();
            }
            activeGlowBuckets = 0;
        }

        public int stripGroupCount() {
            return activeStripBuckets;
        }

        public int coreGroupCount() {
            return activeCoreBuckets;
        }

        public int glowGroupCount() {
            return activeGlowBuckets;
        }

        public int stripTextureId(final int g) {
            return strips.get(g).textureId;
        }

        public int coreTextureId(final int g) {
            return cores.get(g).textureId;
        }

        public int glowTextureId(final int g) {
            return glows.get(g).textureId;
        }

        public int stripCount(final int g) {
            return strips.get(g).count;
        }

        public int coreCount(final int g) {
            return cores.get(g).count;
        }

        public int glowCount(final int g) {
            return glows.get(g).count;
        }

        int allocatedStripBucketCount() {
            return strips.size();
        }

        float[] stripData(final int g) {
            return strips.get(g).data;
        }

        float[] coreData(final int g) {
            return cores.get(g).data;
        }

        float[] glowData(final int g) {
            return glows.get(g).data;
        }

        void bindChunkWrite(final int stage, final int group, final int start, final int count) {
            this.writeStage = stage;
            this.writeGroup = group;
            this.writeStart = start;
            this.writeCount = count;
        }

        private void writeBoundChunk(final ByteBuffer dst, final int dstOffset) {
            switch (writeStage) {
                case 0 -> writeStripQuadRange(writeGroup, writeStart, writeCount, dst, dstOffset);
                case 1 -> writeCoreQuadRange(writeGroup, writeStart, writeCount, dst, dstOffset);
                case 2 -> writeGlowQuadRange(writeGroup, writeStart, writeCount, dst, dstOffset);
                default -> throw new IllegalStateException("Unexpected engine write stage: " + writeStage);
            }
        }

        void writeStripQuadRange(final int g, final int start, final int count,
                                 final ByteBuffer dst, final int dstOffset) {
            final float[] d = strips.get(g).data;
            final byte[] heapArr;
            int p;
            if (LittleEndianBytes.isLittleEndianHeap(dst)) {
                heapArr = dst.array();
                p = LittleEndianBytes.checkHeapSliceBounds(dst, dstOffset, count * 8 * VERTEX_BYTES);
            } else {
                heapArr = null;
                p = dstOffset;
            }
            for (int i = start, end = start + count; i < end; i++) {
                final int off = i * STRIP_STRIDE;
                p = writeStripQuads(heapArr, dst, p,
                        d[off], d[off + 1], d[off + 2], d[off + 3], d[off + 4],
                        d[off + 5], d[off + 6], d[off + 7], d[off + 8], d[off + 9],
                        d[off + 10], d[off + 11], d[off + 12], d[off + 13],
                        (int) d[off + 14], (int) d[off + 15], (int) d[off + 16],
                        (int) d[off + 17], (int) d[off + 18]);
            }
        }

        void writeCoreQuadRange(final int g, final int start, final int count,
                                final ByteBuffer dst, final int dstOffset) {
            final float[] d = cores.get(g).data;
            final byte[] heapArr;
            int p;
            if (LittleEndianBytes.isLittleEndianHeap(dst)) {
                heapArr = dst.array();
                p = LittleEndianBytes.checkHeapSliceBounds(dst, dstOffset, count * 4 * VERTEX_BYTES);
            } else {
                heapArr = null;
                p = dstOffset;
            }
            for (int i = start, end = start + count; i < end; i++) {
                final int off = i * CORE_STRIDE;
                p = writeCoreQuads(heapArr, dst, p,
                        d[off], d[off + 1], d[off + 2], d[off + 3], d[off + 4],
                        d[off + 5], d[off + 6],
                        (int) d[off + 7], (int) d[off + 8], (int) d[off + 9], (int) d[off + 10]);
            }
        }

        void writeGlowQuadRange(final int g, final int start, final int count,
                                final ByteBuffer dst, final int dstOffset) {
            final float[] d = glows.get(g).data;
            final byte[] heapArr;
            int p;
            if (LittleEndianBytes.isLittleEndianHeap(dst)) {
                heapArr = dst.array();
                p = LittleEndianBytes.checkHeapSliceBounds(dst, dstOffset, count * 4 * VERTEX_BYTES);
            } else {
                heapArr = null;
                p = dstOffset;
            }
            for (int i = start, end = start + count; i < end; i++) {
                final int off = i * GLOW_STRIDE;
                p = writeGlowQuads(heapArr, dst, p,
                        d[off], d[off + 1], d[off + 2], d[off + 3], d[off + 4], d[off + 5],
                        d[off + 6], d[off + 7], d[off + 8], d[off + 9],
                        (int) d[off + 10], (int) d[off + 11], (int) d[off + 12], (int) d[off + 13]);
            }
        }

        private StripBucket stripBucket(final int textureId) {
            for (int i = 0; i < activeStripBuckets; i++) {
                final StripBucket bucket = strips.get(i);
                if (bucket.textureId == textureId) {
                    return bucket;
                }
            }
            final StripBucket bucket;
            if (activeStripBuckets < strips.size()) {
                bucket = strips.get(activeStripBuckets);
            } else {
                bucket = new StripBucket();
                strips.add(bucket);
            }
            bucket.textureId = textureId;
            bucket.count = 0;
            activeStripBuckets++;
            return bucket;
        }

        private CoreBucket coreBucket(final int textureId) {
            for (int i = 0; i < activeCoreBuckets; i++) {
                final CoreBucket bucket = cores.get(i);
                if (bucket.textureId == textureId) {
                    return bucket;
                }
            }
            final CoreBucket bucket;
            if (activeCoreBuckets < cores.size()) {
                bucket = cores.get(activeCoreBuckets);
            } else {
                bucket = new CoreBucket();
                cores.add(bucket);
            }
            bucket.textureId = textureId;
            bucket.count = 0;
            activeCoreBuckets++;
            return bucket;
        }

        private GlowBucket glowBucket(final int textureId) {
            for (int i = 0; i < activeGlowBuckets; i++) {
                final GlowBucket bucket = glows.get(i);
                if (bucket.textureId == textureId) {
                    return bucket;
                }
            }
            final GlowBucket bucket;
            if (activeGlowBuckets < glows.size()) {
                bucket = glows.get(activeGlowBuckets);
            } else {
                bucket = new GlowBucket();
                glows.add(bucket);
            }
            bucket.textureId = textureId;
            bucket.count = 0;
            activeGlowBuckets++;
            return bucket;
        }

        void addStrip(final float posX, final float posY, final float angle,
                      final float rotation1, final float rotation2, final float translateX,
                      final float scaleX, final float scaleY, final float halfWidth,
                      final float innerLength, final float stripLength,
                      final float texU, final float texSpan, final float texAdvance,
                      final int red, final int green, final int blue,
                      final int alphaStart, final int alphaMid, final int textureId) {
            final StripBucket bucket = stripBucket(textureId);
            if (bucket.count == bucket.data.length / STRIP_STRIDE) {
                bucket.data = Arrays.copyOf(bucket.data, bucket.data.length << 1);
            }
            final int off = bucket.count * STRIP_STRIDE;
            final float[] d = bucket.data;
            d[off] = posX;
            d[off + 1] = posY;
            d[off + 2] = angle;
            d[off + 3] = rotation1;
            d[off + 4] = rotation2;
            d[off + 5] = translateX;
            d[off + 6] = scaleX;
            d[off + 7] = scaleY;
            d[off + 8] = halfWidth;
            d[off + 9] = innerLength;
            d[off + 10] = stripLength;
            d[off + 11] = texU;
            d[off + 12] = texSpan;
            d[off + 13] = texAdvance;
            d[off + 14] = red;
            d[off + 15] = green;
            d[off + 16] = blue;
            d[off + 17] = alphaStart;
            d[off + 18] = alphaMid;
            bucket.count++;
        }

        void addCore(final float posX, final float posY, final float angle,
                     final float coreRotation, final float omegaRotation,
                     final float stripLength, final float halfWidth,
                     final int red, final int green, final int blue,
                     final int alpha, final int textureId) {
            final CoreBucket bucket = coreBucket(textureId);
            if (bucket.count == bucket.data.length / CORE_STRIDE) {
                bucket.data = Arrays.copyOf(bucket.data, bucket.data.length << 1);
            }
            final int off = bucket.count * CORE_STRIDE;
            final float[] d = bucket.data;
            d[off] = posX;
            d[off + 1] = posY;
            d[off + 2] = angle;
            d[off + 3] = coreRotation;
            d[off + 4] = omegaRotation;
            d[off + 5] = stripLength;
            d[off + 6] = halfWidth;
            d[off + 7] = red;
            d[off + 8] = green;
            d[off + 9] = blue;
            d[off + 10] = alpha;
            bucket.count++;
        }

        void addGlow(final float posX, final float posY, final float angle,
                     final float coreRotation, final float scaleX, final float size,
                     final float texU0, final float texV0, final float texU1, final float texV1,
                     final int red, final int green, final int blue,
                     final int alpha, final int textureId) {
            final GlowBucket bucket = glowBucket(textureId);
            if (bucket.count == bucket.data.length / GLOW_STRIDE) {
                bucket.data = Arrays.copyOf(bucket.data, bucket.data.length << 1);
            }
            final int off = bucket.count * GLOW_STRIDE;
            final float[] d = bucket.data;
            d[off] = posX;
            d[off + 1] = posY;
            d[off + 2] = angle;
            d[off + 3] = coreRotation;
            d[off + 4] = scaleX;
            d[off + 5] = size;
            d[off + 6] = texU0;
            d[off + 7] = texV0;
            d[off + 8] = texU1;
            d[off + 9] = texV1;
            d[off + 10] = red;
            d[off + 11] = green;
            d[off + 12] = blue;
            d[off + 13] = alpha;
            bucket.count++;
        }

    }

    static final class DirectFrameCursor {

        private float   alphaScale;
        private boolean omegaMode;
        private boolean withSpread;
        private boolean fighter;
        private boolean missile;
        private boolean boostedFlameMode;
        private float   primaryBrightness;
        private boolean shiftersShifted;
        private float   lengthShiftCurr;
        private float   widthShiftCurr;
        private float   glowShiftCurr;
        private int     stripPrimaryTextureId;
        private int     stripSecondaryTextureId;
        private int     flameTextureId;
        private int     glowSpriteTextureId;
        private float   glowSpriteUScale;
        private float   glowSpriteVScale;
        private float   angularRotation;
        private float   glowBrightness;

        void set(final float alphaScale, final float angularVelocity,
                 final boolean omegaMode, final boolean withSpread, final boolean fighter, final boolean missile,
                 final boolean boostedFlameMode,
                 final float primaryBrightness, final float secondaryBrightness,
                 final boolean shiftersShifted, final float lengthShiftCurr, final float widthShiftCurr, final float glowShiftCurr,
                 final int stripPrimaryTextureId, final int stripSecondaryTextureId, final int flameTextureId,
                 final int glowSpriteTextureId, final float glowSpriteUScale, final float glowSpriteVScale) {
            this.alphaScale = alphaScale;
            this.omegaMode = omegaMode;
            this.withSpread = withSpread;
            this.fighter = fighter;
            this.missile = missile;
            this.boostedFlameMode = boostedFlameMode;
            this.primaryBrightness = primaryBrightness;
            this.shiftersShifted = shiftersShifted;
            this.lengthShiftCurr = lengthShiftCurr;
            this.widthShiftCurr = widthShiftCurr;
            this.glowShiftCurr = glowShiftCurr;
            this.stripPrimaryTextureId = stripPrimaryTextureId;
            this.stripSecondaryTextureId = stripSecondaryTextureId;
            this.flameTextureId = flameTextureId;
            this.glowSpriteTextureId = glowSpriteTextureId;
            this.glowSpriteUScale = glowSpriteUScale;
            this.glowSpriteVScale = glowSpriteVScale;
            this.angularRotation = computeAngularRotation(angularVelocity, omegaMode);
            this.glowBrightness = computeGlowBrightness(secondaryBrightness);
        }

        void collectSlot(final FlatBatch out,
                         final float flameLevel, final float adjustedLevel, final float texU, final float coreRotation,
                         final float spread,
                         final float posX, final float posY, final float midArcAngle, final float maxSpread,
                         final float slotLength, final float slotWidth,
                         final int colorR, final int colorG, final int colorB, final int colorA,
                         final int glowR, final int glowG, final int glowB, final int glowA,
                         final float glowSizeMult, final boolean primaryGlowType) {
            if (fighter) {
                collectFighterSlotScalar(
                        alphaScale, missile, boostedFlameMode, primaryBrightness,
                        shiftersShifted, lengthShiftCurr, widthShiftCurr, glowShiftCurr,
                        stripPrimaryTextureId, stripSecondaryTextureId,
                        glowSpriteTextureId, glowSpriteUScale, glowSpriteVScale,
                        angularRotation, glowBrightness,
                        flameLevel, adjustedLevel, texU, spread,
                        posX, posY, midArcAngle, maxSpread, slotLength, slotWidth,
                        colorR, colorG, colorB, colorA, glowR, glowG, glowB, glowA,
                        glowSizeMult, primaryGlowType, out);
            } else {
                collectShipSlotScalar(
                        alphaScale, omegaMode, withSpread, missile, boostedFlameMode, primaryBrightness,
                        shiftersShifted, lengthShiftCurr, widthShiftCurr, glowShiftCurr,
                        stripPrimaryTextureId, stripSecondaryTextureId, flameTextureId,
                        glowSpriteTextureId, glowSpriteUScale, glowSpriteVScale,
                        angularRotation, glowBrightness,
                        flameLevel, adjustedLevel, texU, coreRotation, spread,
                        posX, posY, midArcAngle, maxSpread, slotLength, slotWidth,
                        colorR, colorG, colorB, colorA, glowR, glowG, glowB, glowA,
                        glowSizeMult, primaryGlowType, out);
            }
        }

    }

    private static float computeAngularRotation(final float angularVelocity, final boolean omegaMode) {
        float angularRotation = -(angularVelocity * 0.15f);
        if (omegaMode) {
            final float sign = Math.signum(-angularVelocity);
            float ratio = Math.min(1.0f, Math.abs(angularVelocity) / 120.0f);
            ratio *= ratio;
            angularRotation = sign * ratio * 10.0f;
        }
        return angularRotation;
    }

    private static float computeGlowBrightness(final float secondaryBrightness) {
        float glowBrightness = secondaryBrightness;
        if (glowBrightness > 0.0f) {
            glowBrightness = (float) Math.sqrt(glowBrightness);
        }
        return glowBrightness * 0.75f;
    }

    private static void collectShipSlotScalar(final float alphaScale, final boolean omegaMode, final boolean withSpread,
                                              final boolean missile, final boolean boostedFlameMode,
                                              final float primaryBrightness, final boolean shiftersShifted,
                                              final float lengthShiftCurr, final float widthShiftCurr, final float glowShiftCurr,
                                              final int stripPrimaryTextureId, final int stripSecondaryTextureId, final int flameTextureId,
                                              final int glowSpriteTextureId, final float glowSpriteUScale, final float glowSpriteVScale,
                                              final float angularRotation, final float glowBrightness,
                                              final float flameLevel, final float adjustedLevel, float texU, final float coreRotation, float spread,
                                              final float posX, final float posY, final float midArcAngle, final float maxSpread,
                                              final float slotLength, final float slotWidth,
                                              final int colorR, final int colorG, final int colorB, final int colorAlpha,
                                              final int glowR, final int glowG, final int glowB, final int glowA,
                                              final float glowSizeMult, final boolean primaryGlowType,
                                              final FlatBatch out) {
        float edgeAlpha = flameLevel / 0.4f;
        if (edgeAlpha > 1.0f) {
            edgeAlpha = 1.0f;
        }

        float widthFactor;
        float lengthFactor;
        if (boostedFlameMode) {
            widthFactor = Math.min(adjustedLevel, 0.8f) / 0.8f;
            widthFactor *= widthFactor;
            if (widthFactor < 0.45000005f) {
                widthFactor = 0.45000005f;
            }
            lengthFactor = Math.max(0.0f, adjustedLevel - 0.8f) / 0.19999999f;
            lengthFactor *= lengthFactor;
        } else {
            widthFactor = Math.max(0.09f, adjustedLevel - 0.8f) / 0.19999999f;
            lengthFactor = Math.max(0.0f, adjustedLevel - 0.8f) / 0.19999999f;
        }

        // maxSpread 为 0 时保留 NaN 传播，不做除零保护。
        if (omegaMode) {
            widthFactor *= (spread * 2.0f + maxSpread) / maxSpread;
        } else {
            widthFactor *= (spread + maxSpread) / maxSpread;
        }

        float length = slotLength + slotLength * 0.25f * primaryBrightness;
        length += slotLength * lengthShiftCurr;
        float width = slotWidth;
        width += slotWidth * widthShiftCurr;

        float stripLength = length * (0.2f + lengthFactor * 0.8f);
        final float innerWidth = slotWidth * (0.1f + widthFactor * 0.9f);
        float stripWidth = width * (0.1f + widthFactor * 0.9f);

        if (!withSpread) {
            float spreadRatio = spread / 90.0f;
            if (spreadRatio > 1.0f) {
                spreadRatio = 1.0f;
            }
            if (spreadRatio < 0.0f) {
                spreadRatio = 0.0f;
            }
            spread = 0.0f;
            stripLength *= 1.0f - spreadRatio * 0.5f;
            stripWidth *= 1.0f + spreadRatio * 0.25f;
        }

        float spreadRotation = (1.0f - stripLength / length) * spread;
        final float textureAdvance = flameLevel * 1.0f;
        float passCount = 6.0f;
        if (omegaMode) {
            passCount = 1.0f;
            spreadRotation = 0.0f;
        }

        final float innerLength = Math.min(innerWidth / 2.0f, stripLength / 4.0f);
        final float texSpan = innerLength / stripLength;

        final int stripTextureId = primaryGlowType ? stripPrimaryTextureId : stripSecondaryTextureId;
        final int layerCount = omegaMode ? 2 : 1;

        for (int layer = 0; layer < layerCount; layer++) {
            for (int pass = 0; pass < (int) passCount; pass++) {
                final float passF = pass;
                float rotation1 = (passCount - passF - 1.0f) / passCount * angularRotation;
                if (omegaMode) {
                    rotation1 = angularRotation;
                }
                final float direction = passF % 2.0f == 0.0f ? -1.0f : 1.0f;
                final float phase = (passF + 1.0f) / 2.0f;
                final float rotation2 = (passCount / 2.0f - phase - 1.0f) / (passCount / 2.0f)
                        * direction * 2.0f * spreadRotation;
                final float translateX = (passCount - passF - 1.0f) * innerLength / (passCount * 2.0f);
                final float scaleX = 0.5f + 0.5f * (passF + 1.0f) / passCount;
                final float scaleY = 1.0f * (passCount - passF) / passCount;

                final int alphaStart = glColorByte(passF * 5.0f * colorAlpha / 255.0f
                        * alphaScale * edgeAlpha);
                final int alphaMid = glColorByte(100.0f * 1.0f * colorAlpha / 255.0f
                        * alphaScale * edgeAlpha);

                out.addStrip(
                        posX, posY, midArcAngle,
                        rotation1, rotation2, translateX, scaleX, scaleY,
                        stripWidth * 0.5f, innerLength, stripLength,
                        texU, texSpan, textureAdvance,
                        colorR, colorG, colorB,
                        alphaStart, alphaMid, stripTextureId);

                texU += 1.0f / passCount;
            }
        }

        final float omegaRotation = omegaMode ? angularRotation : 0.0f;
        final int coreAlpha = glColorByte(flameLevel * 50.0f * colorAlpha / 255.0f
                * alphaScale * edgeAlpha);
        out.addCore(
                posX, posY, midArcAngle,
                coreRotation, omegaRotation,
                stripLength, stripWidth * 0.5f,
                colorR, colorG, colorB,
                coreAlpha, flameTextureId);

        // 舰船辉光继承核心 pass 的旋转和 0.9 横向缩放。
        collectGlowScalar(alphaScale, false, missile, shiftersShifted, widthShiftCurr, glowShiftCurr,
                glowSpriteTextureId, glowSpriteUScale, glowSpriteVScale,
                posX, posY, midArcAngle, glowR, glowG, glowB, glowA, glowSizeMult,
                glowBrightness, primaryBrightness, edgeAlpha,
                spread, maxSpread, innerWidth, stripWidth,
                coreRotation, 0.9f, out);
    }

    private static void collectFighterSlotScalar(final float alphaScale, final boolean missile,
                                                 final boolean boostedFlameMode, final float primaryBrightness,
                                                 final boolean shiftersShifted, final float lengthShiftCurr, final float widthShiftCurr,
                                                 final float glowShiftCurr,
                                                 final int stripPrimaryTextureId, final int stripSecondaryTextureId,
                                                 final int glowSpriteTextureId, final float glowSpriteUScale, final float glowSpriteVScale,
                                                 final float angularRotation, final float glowBrightness,
                                                 final float flameLevel, final float adjustedLevel, float texU, final float spread,
                                                 final float posX, final float posY, final float midArcAngle, final float maxSpread,
                                                 final float slotLength, final float slotWidth,
                                                 final int colorR, final int colorG, final int colorB, final int colorAlpha,
                                                 final int glowR, final int glowG, final int glowB, final int glowA,
                                                 final float glowSizeMult, final boolean primaryGlowType,
                                                 final FlatBatch out) {
        float edgeAlpha = flameLevel / 0.4f;
        if (edgeAlpha > 1.0f) {
            edgeAlpha = 1.0f;
        }

        float widthFactor;
        float lengthFactor;
        if (boostedFlameMode) {
            widthFactor = Math.min(adjustedLevel, 0.8f) / 0.8f;
            widthFactor *= widthFactor;
            if (widthFactor < 0.45000005f) {
                widthFactor = 0.45000005f;
            }
            lengthFactor = Math.max(0.0f, adjustedLevel - 0.8f) / 0.19999999f;
            lengthFactor *= lengthFactor;
        } else {
            widthFactor = Math.max(0.09f, adjustedLevel - 0.8f) / 0.19999999f;
            lengthFactor = Math.max(0.0f, adjustedLevel - 0.8f) / 0.19999999f;
        }
        widthFactor *= (spread + maxSpread) / maxSpread;

        float length = slotLength + slotLength * 0.25f * primaryBrightness;
        length += slotLength * lengthShiftCurr;
        float width = slotWidth;
        width += slotWidth * widthShiftCurr;

        final float stripLength = length * (0.2f + lengthFactor * 0.8f);
        final float innerWidth = slotWidth * (0.1f + widthFactor * 0.9f);
        final float stripWidth = width * (0.1f + widthFactor * 0.9f);

        final float textureAdvance = flameLevel * 1.0f;
        final float passCount = 3.0f;
        final float innerLength = Math.min(innerWidth / 2.0f, stripLength / 4.0f);
        final float texSpan = innerLength / stripLength;

        final int stripTextureId = primaryGlowType ? stripPrimaryTextureId : stripSecondaryTextureId;

        for (int pass = 0; pass < (int) passCount; pass++) {
            final float passF = pass;
            final float rotation1 = (passCount - passF - 1.0f) / passCount * angularRotation;
            final float translateX = (passCount - passF - 1.0f) * innerLength / (passCount * 2.0f);
            final float scaleX = 0.5f + 0.5f * (passF + 1.0f) / passCount;
            final float scaleY = 1.0f * (passCount - passF) / passCount;

            final int alphaStart = glColorByte(passF * 5.0f * colorAlpha / 255.0f
                    * alphaScale * edgeAlpha);
            final int alphaMid = glColorByte(255.0f * 1.0f * colorAlpha / 255.0f
                    * alphaScale * edgeAlpha);

            out.addStrip(
                    posX, posY, midArcAngle,
                    rotation1, 0.0f, translateX, scaleX, scaleY,
                    stripWidth * 0.5f, innerLength, stripLength,
                    texU, texSpan, textureAdvance,
                    colorR, colorG, colorB,
                    alphaStart, alphaMid, stripTextureId);

            texU += 1.0f / passCount;
        }

        collectGlowScalar(alphaScale, true, missile, shiftersShifted, widthShiftCurr, glowShiftCurr,
                glowSpriteTextureId, glowSpriteUScale, glowSpriteVScale,
                posX, posY, midArcAngle, glowR, glowG, glowB, glowA, glowSizeMult,
                glowBrightness, primaryBrightness, edgeAlpha,
                spread, maxSpread, innerWidth, stripWidth,
                0.0f, 1.0f, out);
    }

    private static void collectGlowScalar(final float alphaScale, final boolean fighter, final boolean missile,
                                          final boolean shiftersShifted, final float widthShiftCurr, final float glowShiftCurr,
                                          final int glowSpriteTextureId, final float glowSpriteUScale, final float glowSpriteVScale,
                                          final float posX, final float posY, final float midArcAngle,
                                          final int glowR, final int glowG, final int glowB, final int glowA, final float glowSizeMult,
                                          final float glowBrightness, final float primaryBrightness,
                                          final float edgeAlpha,
                                          final float spread, final float maxSpread,
                                          final float innerWidth, final float stripWidth,
                                          final float glowRotation, final float glowScaleX,
                                          final FlatBatch out) {
        if (glowSpriteTextureId < 0) {
            return;
        }

        float glowSize;
        if (!shiftersShifted) {
            glowSize = stripWidth * (2.0f + 1.0f * primaryBrightness);
        } else {
            final float extra = (stripWidth - innerWidth * widthShiftCurr) * 2.0f;
            glowSize = extra + extra * 0.5f * primaryBrightness;
            glowSize += extra * glowShiftCurr;
        }

        float glowAlphaBase = Math.max(primaryBrightness * 0.25f, spread / maxSpread * 0.5f);
        glowAlphaBase = Math.max(glowAlphaBase, glowBrightness);
        float glowAlpha = Math.max(glowAlphaBase, 1.0f - 0.4f) * 0.75f * alphaScale;
        glowAlpha = Math.min(edgeAlpha, glowAlpha);

        if (missile) {
            glowSize *= 2.0f;
        } else if (fighter) {
            glowSize *= 0.66f;
        }

        if (glowAlpha < 0.5f) {
            glowSize *= 0.15f + 0.85f * (glowAlpha / 0.5f);
        }

        // NaN 必须走不发射分支。
        if (!(glowAlpha > 0.0f)) {
            return;
        }

        float pulseSize = Math.min(glowSize, 15.0f) * 1.0f * primaryBrightness;
        pulseSize *= 1.0f + glowBrightness;

        final float outerSize = glowSizeMult * (glowSize * 2.0f + pulseSize);
        final int outerAlpha = ((byte) (glowA * glowAlpha)) & 0xFF;
        out.addGlow(
                posX, posY, midArcAngle, glowRotation, glowScaleX,
                outerSize,
                0.0f, 0.0f, glowSpriteUScale, glowSpriteVScale,
                glowR, glowG, glowB,
                outerAlpha, glowSpriteTextureId);

        final float innerSize = glowSizeMult * glowSize * 0.75f;
        final int innerAlpha = ((byte) (255 * glowAlpha)) & 0xFF;
        out.addGlow(
                posX, posY, midArcAngle, glowRotation, glowScaleX,
                innerSize,
                0.0f, 0.0f, glowSpriteUScale, glowSpriteVScale,
                255, 255, 255,
                innerAlpha, glowSpriteTextureId);
    }

    /**
     * 保持 setGlColor 先截断再取低 8 位的语义，不做钳制。
     */
    public static int glColorByte(final float value) {
        return ((byte) (int) value) & 0xFF;
    }

    private static int writeStripQuads(final byte @Nullable [] heapArr, final ByteBuffer dst, final int offset,
                                       final float posX, final float posY, final float angle,
                                       final float rotation1, final float rotation2, final float translateX,
                                       final float scaleX, final float scaleY, final float halfWidth,
                                       final float innerLength, final float stripLength,
                                       final float texU, final float texSpan, final float texAdvance,
                                       final int red, final int green, final int blue,
                                       final int alphaStart, final int alphaMid) {
        final float rad2 = rotation2 * DEG_TO_RAD;
        final float sin2 = (float) Math.sin(rad2);
        final float cos2 = (float) Math.cos(rad2);
        final float rad1 = rotation1 * DEG_TO_RAD;
        final float sin1 = (float) Math.sin(rad1);
        final float cos1 = (float) Math.cos(rad1);
        final float radA = angle * DEG_TO_RAD;
        final float sinA = (float) Math.sin(radA);
        final float cosA = (float) Math.cos(radA);

        for (int vi = 0; vi < STRIP_VERTICES; vi++) {
            final float px = vi < 2 ? 0.0f : (vi < 4 ? innerLength : stripLength);
            final float py = (vi & 1) == 0 ? -halfWidth : halfWidth;
            final float u = vi < 2 ? texU : (vi < 4 ? texU + texSpan : texU + texAdvance);
            final float v = (vi & 1) == 0 ? TEX_MIN : TEX_MAX;
            final int alpha = vi < 2 ? alphaStart : (vi < 4 ? alphaMid : 0);

            float x = px * scaleX + translateX;
            float y = py * scaleY;
            float rx = x * cos2 - y * sin2;
            float ry = x * sin2 + y * cos2;
            x = rx * cos1 - ry * sin1;
            y = rx * sin1 + ry * cos1;
            rx = x * cosA - y * sinA;
            ry = x * sinA + y * cosA;

            final float wx = posX + rx;
            final float wy = posY + ry;
            switch (vi) {
                case 0 -> putVertex(heapArr, dst, offset, wx, wy, u, v, red, green, blue, alpha);
                case 1 -> putVertex(heapArr, dst, offset + VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                case 2 -> {
                    putVertex(heapArr, dst, offset + 3 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                    putVertex(heapArr, dst, offset + 4 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                }
                case 3 -> {
                    putVertex(heapArr, dst, offset + 2 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                    putVertex(heapArr, dst, offset + 5 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                }
                case 4 -> putVertex(heapArr, dst, offset + 7 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                case 5 -> putVertex(heapArr, dst, offset + 6 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                default -> throw new IllegalStateException("Unexpected strip vertex index: " + vi);
            }
        }
        return offset + 8 * VERTEX_BYTES;
    }

    private static int writeCoreQuads(final byte @Nullable [] heapArr, final ByteBuffer dst, final int offset,
                                      final float posX, final float posY, final float angle,
                                      final float coreRotation, final float omegaRotation,
                                      final float stripLength, final float halfWidth,
                                      final int red, final int green, final int blue, final int alpha) {
        final float radOmega = omegaRotation * DEG_TO_RAD;
        final float sinOmega = (float) Math.sin(radOmega);
        final float cosOmega = (float) Math.cos(radOmega);
        final float radCore = coreRotation * DEG_TO_RAD;
        final float sinCore = (float) Math.sin(radCore);
        final float cosCore = (float) Math.cos(radCore);
        final float radA = angle * DEG_TO_RAD;
        final float sinA = (float) Math.sin(radA);
        final float cosA = (float) Math.cos(radA);

        for (int vi = 0; vi < CORE_VERTICES; vi++) {
            final float px = vi < 2 ? 0.0f : stripLength;
            final float py = (vi & 1) == 0 ? -halfWidth : halfWidth;
            final float u = vi < 2 ? TEX_PAD : 1.0f - TEX_PAD;
            final float v = (vi & 1) == 0 ? TEX_MIN : TEX_MAX;

            float x = (px * cosOmega - py * sinOmega) * 0.9f;
            float y = px * sinOmega + py * cosOmega;
            final float rx = x * cosCore - y * sinCore;
            final float ry = x * sinCore + y * cosCore;
            x = rx * cosA - ry * sinA;
            y = rx * sinA + ry * cosA;

            final int slot = vi == 2 ? 3 : (vi == 3 ? 2 : vi);
            putVertex(heapArr, dst, offset + slot * VERTEX_BYTES,
                    posX + x, posY + y, u, v, red, green, blue, alpha);
        }
        return offset + 4 * VERTEX_BYTES;
    }

    private static int writeGlowQuads(final byte @Nullable [] heapArr, final ByteBuffer dst, final int offset,
                                      final float posX, final float posY, final float angle,
                                      final float coreRotation, final float scaleX, final float size,
                                      final float texU0, final float texV0, final float texU1, final float texV1,
                                      final int red, final int green, final int blue, final int alpha) {
        final float half = size / 2.0f;
        final float radCore = coreRotation * DEG_TO_RAD;
        final float sinCore = (float) Math.sin(radCore);
        final float cosCore = (float) Math.cos(radCore);
        final float radA = angle * DEG_TO_RAD;
        final float sinA = (float) Math.sin(radA);
        final float cosA = (float) Math.cos(radA);

        for (int vi = 0; vi < GLOW_VERTICES; vi++) {
            final float cx = vi == 2 || vi == 3 ? size : 0.0f;
            final float cy = vi == 1 || vi == 2 ? size : 0.0f;
            final float u = vi == 2 || vi == 3 ? texU1 : texU0;
            final float v = vi == 1 || vi == 2 ? texV1 : texV0;

            final float qx = (cx - half) * scaleX;
            final float qy = cy - half;
            final float rx = qx * cosCore - qy * sinCore;
            final float ry = qx * sinCore + qy * cosCore;
            final float x = rx * cosA - ry * sinA;
            final float y = rx * sinA + ry * cosA;

            putVertex(heapArr, dst, offset + vi * VERTEX_BYTES,
                    posX + x, posY + y, u, v, red, green, blue, alpha);
        }
        return offset + 4 * VERTEX_BYTES;
    }

    private static void putVertex(final byte @Nullable [] heapArr, final ByteBuffer dst, final int offset,
                                  final float x, final float y, final float u, final float v,
                                  final int r, final int g, final int b, final int a) {
        if (heapArr != null) {
            final int abgr = (r & 0xFF) | ((g & 0xFF) << 8) | ((b & 0xFF) << 16) | ((a & 0xFF) << 24);
            Standard2DPipelines.putPosUvColorSlot0(heapArr, offset, x, y, u, v, abgr);
            return;
        }
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.put(offset + 16, (byte) r);
        dst.put(offset + 17, (byte) g);
        dst.put(offset + 18, (byte) b);
        dst.put(offset + 19, (byte) a);
        dst.putFloat(offset + 20, 0.0f);
    }

}

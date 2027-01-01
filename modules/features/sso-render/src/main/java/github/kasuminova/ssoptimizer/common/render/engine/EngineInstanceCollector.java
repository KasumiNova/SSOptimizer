package github.kasuminova.ssoptimizer.common.render.engine;

import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.util.buffer.LittleEndianBytes;

import java.awt.*;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public final class EngineInstanceCollector {
    private static final float DEG_TO_RAD = 0.017453292519943295769f;
    public static final float TEX_PAD = 0.01f;
    public static final float TEX_MIN = 0.01f;
    public static final float TEX_MAX = 0.99f;

    public static final int VERTEX_BYTES = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    public static final int STRIP_VERTICES = 6;
    public static final int CORE_VERTICES = 4;
    public static final int GLOW_VERTICES = 4;
    public static final int STRIP_INDICES = 12;
    public static final int CORE_INDICES = 6;
    public static final int GLOW_INDICES = 6;

    private EngineInstanceCollector() {
    }

    public enum Stage {
        FLAME_STRIP,
        FLAME_CORE,
        GLOW_SPRITE
    }

    public record GroupKey(Stage stage, int textureId) {
    }

    public record FrameInput(
            float alphaScale,
            float angularVelocity,
            boolean omegaMode,
            boolean withSpread,
            boolean fighter,
            boolean missile,
            boolean boostedFlameMode,
            float primaryBrightness,
            float secondaryBrightness,
            boolean shiftersShifted,
            float lengthShiftCurr,
            float widthShiftCurr,
            float glowShiftCurr,
            int stripPrimaryTextureId,
            int stripSecondaryTextureId,
            int flameTextureId,
            int glowSpriteTextureId,
            float glowSpriteUScale,
            float glowSpriteVScale) {
    }

    public record SlotInput(
            float flameLevel,
            float adjustedLevel,
            float texU,
            float coreRotation,
            float spread,
            float posX,
            float posY,
            float midArcAngle,
            float maxSpread,
            float slotLength,
            float slotWidth,
            Color color,
            Color glowColor,
            float glowSizeMult,
            boolean primaryGlowType) {
    }

    public record StripInstance(
            float posX, float posY,
            float angle,
            float rotation1,
            float rotation2,
            float translateX,
            float scaleX,
            float scaleY,
            float halfWidth,
            float innerLength,
            float stripLength,
            float texU,
            float texSpan,
            float texAdvance,
            int red, int green, int blue,
            int alphaStart,
            int alphaMid,
            int textureId) {
    }

    public record CoreInstance(
            float posX, float posY,
            float angle,
            float coreRotation,
            float omegaRotation,
            float stripLength,
            float halfWidth,
            int red, int green, int blue,
            int alpha,
            int textureId) {
    }

    public record GlowInstance(
            float posX, float posY,
            float angle,
            float coreRotation,
            float scaleX,
            float size,
            float texU0, float texV0,
            float texU1, float texV1,
            int red, int green, int blue,
            int alpha,
            int textureId) {
    }

    public interface EngineGroup {
        int textureId();

        int instanceCount();
    }

    public record StripGroup(int textureId, List<StripInstance> instances) implements EngineGroup {
        public GroupKey key() {
            return new GroupKey(Stage.FLAME_STRIP, textureId);
        }

        @Override
        public int instanceCount() {
            return instances.size();
        }
    }

    public record CoreGroup(int textureId, List<CoreInstance> instances) implements EngineGroup {
        public GroupKey key() {
            return new GroupKey(Stage.FLAME_CORE, textureId);
        }

        @Override
        public int instanceCount() {
            return instances.size();
        }
    }

    public record GlowGroup(int textureId, List<GlowInstance> instances) implements EngineGroup {
        public GroupKey key() {
            return new GroupKey(Stage.GLOW_SPRITE, textureId);
        }

        @Override
        public int instanceCount() {
            return instances.size();
        }
    }

    /** 实例收集接收端：记录路径创建 record，扁平路径直接展开为最终顶点字节。 */
    interface Sink {
        void addStrip(float posX, float posY, float angle,
                      float rotation1, float rotation2, float translateX,
                      float scaleX, float scaleY, float halfWidth,
                      float innerLength, float stripLength,
                      float texU, float texSpan, float texAdvance,
                      int red, int green, int blue,
                      int alphaStart, int alphaMid, int textureId);

        void addCore(float posX, float posY, float angle,
                     float coreRotation, float omegaRotation,
                     float stripLength, float halfWidth,
                     int red, int green, int blue,
                     int alpha, int textureId);

        void addGlow(float posX, float posY, float angle,
                     float coreRotation, float scaleX, float size,
                     float texU0, float texV0, float texU1, float texV1,
                     int red, int green, int blue,
                     int alpha, int textureId);
    }

    public static final class CollectedBatch implements Sink {
        public final List<StripGroup> strips = new ArrayList<>(4);
        public final List<CoreGroup>  cores  = new ArrayList<>(2);
        public final List<GlowGroup>  glows  = new ArrayList<>(2);

        public boolean isEmpty() {
            return strips.isEmpty() && cores.isEmpty() && glows.isEmpty();
        }

        public void clear() {
            for (int i = 0, n = strips.size(); i < n; i++) {
                strips.get(i).instances().clear();
            }
            strips.clear();
            for (int i = 0, n = cores.size(); i < n; i++) {
                cores.get(i).instances().clear();
            }
            cores.clear();
            for (int i = 0, n = glows.size(); i < n; i++) {
                glows.get(i).instances().clear();
            }
            glows.clear();
        }

        @Override
        public void addStrip(final float posX, final float posY, final float angle,
                             final float rotation1, final float rotation2, final float translateX,
                             final float scaleX, final float scaleY, final float halfWidth,
                             final float innerLength, final float stripLength,
                             final float texU, final float texSpan, final float texAdvance,
                             final int red, final int green, final int blue,
                             final int alphaStart, final int alphaMid, final int textureId) {
            final StripInstance instance = new StripInstance(
                    posX, posY, angle, rotation1, rotation2, translateX, scaleX, scaleY,
                    halfWidth, innerLength, stripLength, texU, texSpan, texAdvance,
                    red, green, blue, alphaStart, alphaMid, textureId);
            for (int i = 0, n = strips.size(); i < n; i++) {
                StripGroup group = strips.get(i);
                if (group.textureId() == textureId) {
                    group.instances().add(instance);
                    return;
                }
            }
            List<StripInstance> list = new ArrayList<>(16);
            list.add(instance);
            strips.add(new StripGroup(textureId, list));
        }

        @Override
        public void addCore(final float posX, final float posY, final float angle,
                            final float coreRotation, final float omegaRotation,
                            final float stripLength, final float halfWidth,
                            final int red, final int green, final int blue,
                            final int alpha, final int textureId) {
            final CoreInstance instance = new CoreInstance(
                    posX, posY, angle, coreRotation, omegaRotation, stripLength, halfWidth,
                    red, green, blue, alpha, textureId);
            for (int i = 0, n = cores.size(); i < n; i++) {
                CoreGroup group = cores.get(i);
                if (group.textureId() == textureId) {
                    group.instances().add(instance);
                    return;
                }
            }
            List<CoreInstance> list = new ArrayList<>(16);
            list.add(instance);
            cores.add(new CoreGroup(textureId, list));
        }

        @Override
        public void addGlow(final float posX, final float posY, final float angle,
                            final float coreRotation, final float scaleX, final float size,
                            final float texU0, final float texV0, final float texU1, final float texV1,
                            final int red, final int green, final int blue,
                            final int alpha, final int textureId) {
            final GlowInstance instance = new GlowInstance(
                    posX, posY, angle, coreRotation, scaleX, size,
                    texU0, texV0, texU1, texV1, red, green, blue, alpha, textureId);
            for (int i = 0, n = glows.size(); i < n; i++) {
                GlowGroup group = glows.get(i);
                if (group.textureId() == textureId) {
                    group.instances().add(instance);
                    return;
                }
            }
            List<GlowInstance> list = new ArrayList<>(16);
            list.add(instance);
            glows.add(new GlowGroup(textureId, list));
        }
    }

    /**
     * 扁平线程本地批次：按纹理分组以 primitive 数组保存实例参数，并在组内按需展开为 24 字节顶点字节，
     * 全程不物化 {@link StripInstance}/{@link CoreInstance}/{@link GlowInstance} record 与逐组 ArrayList。
     * 仅由单个线程独占使用（{@code EngineBatch} 的 ThreadLocal scratch），不可跨线程共享。
     */
    public static final class FlatBatch implements Sink {
        static final int STRIP_STRIDE = 19;
        static final int CORE_STRIDE = 11;
        static final int GLOW_STRIDE = 14;

        static final class StripBucket {
            int textureId;
            int count;
            float[] data = new float[16 * STRIP_STRIDE];
            byte[] packed;
            int packedCount;
        }

        static final class CoreBucket {
            int textureId;
            int count;
            float[] data = new float[16 * CORE_STRIDE];
            byte[] packed;
            int packedCount;
        }

        static final class GlowBucket {
            int textureId;
            int count;
            float[] data = new float[8 * GLOW_STRIDE];
            byte[] packed;
            int packedCount;
        }

        final ArrayList<StripBucket> strips = new ArrayList<>(4);
        final ArrayList<CoreBucket> cores = new ArrayList<>(2);
        final ArrayList<GlowBucket> glows = new ArrayList<>(2);

        public boolean isEmpty() {
            for (int i = 0, n = strips.size(); i < n; i++) {
                if (strips.get(i).count > 0) {
                    return false;
                }
            }
            for (int i = 0, n = cores.size(); i < n; i++) {
                if (cores.get(i).count > 0) {
                    return false;
                }
            }
            for (int i = 0, n = glows.size(); i < n; i++) {
                if (glows.get(i).count > 0) {
                    return false;
                }
            }
            return true;
        }

        /** 保留组对象与数组容量以便跨帧复用，仅重置计数。 */
        public void clear() {
            for (int i = 0, n = strips.size(); i < n; i++) {
                strips.get(i).count = 0;
                strips.get(i).packedCount = 0;
            }
            for (int i = 0, n = cores.size(); i < n; i++) {
                cores.get(i).count = 0;
                cores.get(i).packedCount = 0;
            }
            for (int i = 0, n = glows.size(); i < n; i++) {
                glows.get(i).count = 0;
                glows.get(i).packedCount = 0;
            }
        }

        public int stripGroupCount() { return strips.size(); }
        public int coreGroupCount() { return cores.size(); }
        public int glowGroupCount() { return glows.size(); }
        public int stripTextureId(int g) { return strips.get(g).textureId; }
        public int coreTextureId(int g) { return cores.get(g).textureId; }
        public int glowTextureId(int g) { return glows.get(g).textureId; }
        public int stripCount(int g) { return strips.get(g).count; }
        public int coreCount(int g) { return cores.get(g).count; }
        public int glowCount(int g) { return glows.get(g).count; }

        private StripBucket stripBucket(final int textureId) {
            for (int i = 0, n = strips.size(); i < n; i++) {
                StripBucket bucket = strips.get(i);
                if (bucket.textureId == textureId) {
                    return bucket;
                }
            }
            StripBucket bucket = new StripBucket();
            bucket.textureId = textureId;
            strips.add(bucket);
            return bucket;
        }

        private CoreBucket coreBucket(final int textureId) {
            for (int i = 0, n = cores.size(); i < n; i++) {
                CoreBucket bucket = cores.get(i);
                if (bucket.textureId == textureId) {
                    return bucket;
                }
            }
            CoreBucket bucket = new CoreBucket();
            bucket.textureId = textureId;
            cores.add(bucket);
            return bucket;
        }

        private GlowBucket glowBucket(final int textureId) {
            for (int i = 0, n = glows.size(); i < n; i++) {
                GlowBucket bucket = glows.get(i);
                if (bucket.textureId == textureId) {
                    return bucket;
                }
            }
            GlowBucket bucket = new GlowBucket();
            bucket.textureId = textureId;
            glows.add(bucket);
            return bucket;
        }

        @Override
        public void addStrip(final float posX, final float posY, final float angle,
                             final float rotation1, final float rotation2, final float translateX,
                             final float scaleX, final float scaleY, final float halfWidth,
                             final float innerLength, final float stripLength,
                             final float texU, final float texSpan, final float texAdvance,
                             final int red, final int green, final int blue,
                             final int alphaStart, final int alphaMid, final int textureId) {
            final StripBucket bucket = stripBucket(textureId);
            if (bucket.count == bucket.data.length / STRIP_STRIDE) {
                bucket.data = java.util.Arrays.copyOf(bucket.data, bucket.data.length << 1);
                bucket.packed = null;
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
            bucket.count = bucket.count + 1;
        }

        @Override
        public void addCore(final float posX, final float posY, final float angle,
                            final float coreRotation, final float omegaRotation,
                            final float stripLength, final float halfWidth,
                            final int red, final int green, final int blue,
                            final int alpha, final int textureId) {
            final CoreBucket bucket = coreBucket(textureId);
            if (bucket.count == bucket.data.length / CORE_STRIDE) {
                bucket.data = java.util.Arrays.copyOf(bucket.data, bucket.data.length << 1);
                bucket.packed = null;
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
            bucket.count = bucket.count + 1;
        }

        @Override
        public void addGlow(final float posX, final float posY, final float angle,
                            final float coreRotation, final float scaleX, final float size,
                            final float texU0, final float texV0, final float texU1, final float texV1,
                            final int red, final int green, final int blue,
                            final int alpha, final int textureId) {
            final GlowBucket bucket = glowBucket(textureId);
            if (bucket.count == bucket.data.length / GLOW_STRIDE) {
                bucket.data = java.util.Arrays.copyOf(bucket.data, bucket.data.length << 1);
                bucket.packed = null;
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
            bucket.count = bucket.count + 1;
        }

        /** 将指定条带组按 quad 展开为 8 顶点交错字节（与 {@link #writeStripAsQuads} 逐位一致）。 */
        void packStrips(final int g) {
            final StripBucket bucket = strips.get(g);
            if (bucket.packedCount == bucket.count && bucket.packed != null) {
                return;
            }
            final int bytes = bucket.count * 8 * VERTEX_BYTES;
            if (bucket.packed == null || bucket.packed.length < bytes) {
                bucket.packed = new byte[bytes];
            }
            final float[] d = bucket.data;
            int p = 0;
            for (int i = 0, n = bucket.count; i < n; i++) {
                final int off = i * STRIP_STRIDE;
                p = writeStripQuadsFlat(bucket.packed, p,
                        d[off], d[off + 1], d[off + 2], d[off + 3], d[off + 4],
                        d[off + 5], d[off + 6], d[off + 7], d[off + 8], d[off + 9],
                        d[off + 10], d[off + 11], d[off + 12], d[off + 13],
                        (int) d[off + 14], (int) d[off + 15], (int) d[off + 16],
                        (int) d[off + 17], (int) d[off + 18]);
            }
            bucket.packedCount = bucket.count;
        }

        void packCores(final int g) {
            final CoreBucket bucket = cores.get(g);
            if (bucket.packedCount == bucket.count && bucket.packed != null) {
                return;
            }
            final int bytes = bucket.count * 4 * VERTEX_BYTES;
            if (bucket.packed == null || bucket.packed.length < bytes) {
                bucket.packed = new byte[bytes];
            }
            final float[] d = bucket.data;
            int p = 0;
            for (int i = 0, n = bucket.count; i < n; i++) {
                final int off = i * CORE_STRIDE;
                p = writeCoreQuadsFlat(bucket.packed, p,
                        d[off], d[off + 1], d[off + 2], d[off + 3], d[off + 4],
                        d[off + 5], d[off + 6],
                        (int) d[off + 7], (int) d[off + 8], (int) d[off + 9], (int) d[off + 10]);
            }
            bucket.packedCount = bucket.count;
        }

        void packGlows(final int g) {
            final GlowBucket bucket = glows.get(g);
            if (bucket.packedCount == bucket.count && bucket.packed != null) {
                return;
            }
            final int bytes = bucket.count * 4 * VERTEX_BYTES;
            if (bucket.packed == null || bucket.packed.length < bytes) {
                bucket.packed = new byte[bytes];
            }
            final float[] d = bucket.data;
            int p = 0;
            for (int i = 0, n = bucket.count; i < n; i++) {
                final int off = i * GLOW_STRIDE;
                p = writeGlowQuadsFlat(bucket.packed, p,
                        d[off], d[off + 1], d[off + 2], d[off + 3], d[off + 4], d[off + 5],
                        d[off + 6], d[off + 7], d[off + 8], d[off + 9],
                        (int) d[off + 10], (int) d[off + 11], (int) d[off + 12], (int) d[off + 13]);
            }
            bucket.packedCount = bucket.count;
        }
    }

    public static void collect(FrameInput frame, List<SlotInput> slots, CollectedBatch out) {
        collectTo(frame, slots, out);
    }

    public static void collectFlat(FrameInput frame, List<SlotInput> slots, FlatBatch out) {
        collectTo(frame, slots, out);
    }

    /** 零分配帧状态游标：供热路径在单线程内直接写入 FlatBatch，免去 FrameInput / SlotInput / ArrayList 构造。 */
    static final class DirectFrameCursor {
        private float alphaScale;
        private boolean omegaMode;
        private boolean withSpread;
        private boolean fighter;
        private boolean missile;
        private boolean boostedFlameMode;
        private float primaryBrightness;
        private boolean shiftersShifted;
        private float lengthShiftCurr;
        private float widthShiftCurr;
        private float glowShiftCurr;
        private int stripPrimaryTextureId;
        private int stripSecondaryTextureId;
        private int flameTextureId;
        private int glowSpriteTextureId;
        private float glowSpriteUScale;
        private float glowSpriteVScale;
        private float angularRotation;
        private float glowBrightness;

        void set(float alphaScale, float angularVelocity,
                 boolean omegaMode, boolean withSpread, boolean fighter, boolean missile, boolean boostedFlameMode,
                 float primaryBrightness, float secondaryBrightness,
                 boolean shiftersShifted, float lengthShiftCurr, float widthShiftCurr, float glowShiftCurr,
                 int stripPrimaryTextureId, int stripSecondaryTextureId, int flameTextureId,
                 int glowSpriteTextureId, float glowSpriteUScale, float glowSpriteVScale) {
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

        void collectSlot(Sink out,
                         float flameLevel, float adjustedLevel, float texU, float coreRotation, float spread,
                         float posX, float posY, float midArcAngle, float maxSpread,
                         float slotLength, float slotWidth,
                         int colorR, int colorG, int colorB, int colorA,
                         int glowR, int glowG, int glowB, int glowA,
                         float glowSizeMult, boolean primaryGlowType) {
            if (fighter) {
                collectFighterSlotScalar(
                        alphaScale, fighter, missile, boostedFlameMode, primaryBrightness,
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
                        alphaScale, omegaMode, withSpread, fighter, missile, boostedFlameMode, primaryBrightness,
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

    private static float computeAngularRotation(float angularVelocity, boolean omegaMode) {
        float angularRotation = -(angularVelocity * 0.15f);
        if (omegaMode) {
            float sign = Math.signum(-angularVelocity);
            float ratio = Math.min(1.0f, Math.abs(angularVelocity) / 120.0f);
            ratio *= ratio;
            angularRotation = sign * ratio * 10.0f;
        }
        return angularRotation;
    }

    private static float computeGlowBrightness(float secondaryBrightness) {
        float glowBrightness = secondaryBrightness;
        if (glowBrightness > 0.0f) {
            glowBrightness = (float) Math.sqrt(glowBrightness);
        }
        return glowBrightness * 0.75f;
    }

    private static void collectTo(FrameInput frame, List<SlotInput> slots, Sink out) {
        float angularRotation = computeAngularRotation(frame.angularVelocity(), frame.omegaMode());
        float glowBrightness = computeGlowBrightness(frame.secondaryBrightness());

        for (SlotInput slot : slots) {
            Color color = slot.color();
            Color glowColor = slot.glowColor() != null ? slot.glowColor() : color;
            if (frame.fighter()) {
                collectFighterSlotScalar(
                        frame.alphaScale(), frame.fighter(), frame.missile(), frame.boostedFlameMode(),
                        frame.primaryBrightness(), frame.shiftersShifted(),
                        frame.lengthShiftCurr(), frame.widthShiftCurr(), frame.glowShiftCurr(),
                        frame.stripPrimaryTextureId(), frame.stripSecondaryTextureId(),
                        frame.glowSpriteTextureId(), frame.glowSpriteUScale(), frame.glowSpriteVScale(),
                        angularRotation, glowBrightness,
                        slot.flameLevel(), slot.adjustedLevel(), slot.texU(), slot.spread(),
                        slot.posX(), slot.posY(), slot.midArcAngle(), slot.maxSpread(),
                        slot.slotLength(), slot.slotWidth(),
                        color.getRed(), color.getGreen(), color.getBlue(), color.getAlpha(),
                        glowColor.getRed(), glowColor.getGreen(), glowColor.getBlue(), glowColor.getAlpha(),
                        slot.glowSizeMult(), slot.primaryGlowType(), out);
            } else {
                collectShipSlotScalar(
                        frame.alphaScale(), frame.omegaMode(), frame.withSpread(), frame.fighter(), frame.missile(),
                        frame.boostedFlameMode(), frame.primaryBrightness(), frame.shiftersShifted(),
                        frame.lengthShiftCurr(), frame.widthShiftCurr(), frame.glowShiftCurr(),
                        frame.stripPrimaryTextureId(), frame.stripSecondaryTextureId(), frame.flameTextureId(),
                        frame.glowSpriteTextureId(), frame.glowSpriteUScale(), frame.glowSpriteVScale(),
                        angularRotation, glowBrightness,
                        slot.flameLevel(), slot.adjustedLevel(), slot.texU(), slot.coreRotation(), slot.spread(),
                        slot.posX(), slot.posY(), slot.midArcAngle(), slot.maxSpread(),
                        slot.slotLength(), slot.slotWidth(),
                        color.getRed(), color.getGreen(), color.getBlue(), color.getAlpha(),
                        glowColor.getRed(), glowColor.getGreen(), glowColor.getBlue(), glowColor.getAlpha(),
                        slot.glowSizeMult(), slot.primaryGlowType(), out);
            }
        }
    }

    private static void collectShipSlotScalar(float alphaScale, boolean omegaMode, boolean withSpread,
                                              boolean fighter, boolean missile, boolean boostedFlameMode,
                                              float primaryBrightness, boolean shiftersShifted,
                                              float lengthShiftCurr, float widthShiftCurr, float glowShiftCurr,
                                              int stripPrimaryTextureId, int stripSecondaryTextureId, int flameTextureId,
                                              int glowSpriteTextureId, float glowSpriteUScale, float glowSpriteVScale,
                                              float angularRotation, float glowBrightness,
                                              float flameLevel, float adjustedLevel, float texU, float coreRotation, float spread,
                                              float posX, float posY, float midArcAngle, float maxSpread,
                                              float slotLength, float slotWidth,
                                              int colorR, int colorG, int colorB, int colorAlpha,
                                              int glowR, int glowG, int glowB, int glowA,
                                              float glowSizeMult, boolean primaryGlowType,
                                              Sink out) {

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
        float innerWidth = slotWidth * (0.1f + widthFactor * 0.9f);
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
        float textureAdvance = flameLevel * 1.0f;
        float passCount = 6.0f;
        if (omegaMode) {
            passCount = 1.0f;
            spreadRotation = 0.0f;
        }

        float innerLength = Math.min(innerWidth / 2.0f, stripLength / 4.0f);
        float texSpan = innerLength / stripLength;

        int stripTextureId = primaryGlowType
                ? stripPrimaryTextureId
                : stripSecondaryTextureId;
        int layerCount = omegaMode ? 2 : 1;

        for (int layer = 0; layer < layerCount; layer++) {
            for (int pass = 0; pass < (int) passCount; pass++) {
                float passF = pass;
                float rotation1 = (passCount - passF - 1.0f) / passCount * angularRotation;
                if (omegaMode) {
                    rotation1 = angularRotation;
                }
                float direction = 1.0f;
                if (passF % 2.0f == 0.0f) {
                    direction = -1.0f;
                }
                float phase = (passF + 1.0f) / 2.0f;
                float rotation2 = (passCount / 2.0f - phase - 1.0f) / (passCount / 2.0f)
                        * direction * 2.0f * spreadRotation;
                float translateX = (passCount - passF - 1.0f) * innerLength / (passCount * 2.0f);
                float scaleX = 0.5f + 0.5f * (passF + 1.0f) / passCount;
                float scaleY = 1.0f * (passCount - passF) / passCount;

                int alphaStart = glColorByte(passF * 5.0f * colorAlpha / 255.0f
                        * alphaScale * edgeAlpha);
                int alphaMid = glColorByte(100.0f * 1.0f * colorAlpha / 255.0f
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

        float omegaRotation = omegaMode ? angularRotation : 0.0f;
        int coreAlpha = glColorByte(flameLevel * 50.0f * colorAlpha / 255.0f
                * alphaScale * edgeAlpha);
        out.addCore(
                posX, posY, midArcAngle,
                coreRotation, omegaRotation,
                stripLength, stripWidth * 0.5f,
                colorR, colorG, colorB,
                coreAlpha, flameTextureId);

        // 舰船辉光继承核心 pass 的旋转和 0.9 横向缩放。
        collectGlowScalar(alphaScale, fighter, missile, shiftersShifted, widthShiftCurr, glowShiftCurr,
                glowSpriteTextureId, glowSpriteUScale, glowSpriteVScale,
                posX, posY, midArcAngle, glowR, glowG, glowB, glowA, glowSizeMult,
                glowBrightness, primaryBrightness, edgeAlpha,
                spread, maxSpread, innerWidth, stripWidth,
                coreRotation, 0.9f, out);
    }

    private static void collectFighterSlotScalar(float alphaScale, boolean fighter, boolean missile,
                                                 boolean boostedFlameMode, float primaryBrightness,
                                                 boolean shiftersShifted, float lengthShiftCurr, float widthShiftCurr, float glowShiftCurr,
                                                 int stripPrimaryTextureId, int stripSecondaryTextureId,
                                                 int glowSpriteTextureId, float glowSpriteUScale, float glowSpriteVScale,
                                                 float angularRotation, float glowBrightness,
                                                 float flameLevel, float adjustedLevel, float texU, float spread,
                                                 float posX, float posY, float midArcAngle, float maxSpread,
                                                 float slotLength, float slotWidth,
                                                 int colorR, int colorG, int colorB, int colorAlpha,
                                                 int glowR, int glowG, int glowB, int glowA,
                                                 float glowSizeMult, boolean primaryGlowType,
                                                 Sink out) {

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

        float stripLength = length * (0.2f + lengthFactor * 0.8f);
        float innerWidth = slotWidth * (0.1f + widthFactor * 0.9f);
        float stripWidth = width * (0.1f + widthFactor * 0.9f);

        float textureAdvance = flameLevel * 1.0f;
        float passCount = 3.0f;
        float innerLength = Math.min(innerWidth / 2.0f, stripLength / 4.0f);
        float texSpan = innerLength / stripLength;

        int stripTextureId = primaryGlowType
                ? stripPrimaryTextureId
                : stripSecondaryTextureId;

        for (int pass = 0; pass < (int) passCount; pass++) {
            float passF = pass;
            float rotation1 = (passCount - passF - 1.0f) / passCount * angularRotation;
            float translateX = (passCount - passF - 1.0f) * innerLength / (passCount * 2.0f);
            float scaleX = 0.5f + 0.5f * (passF + 1.0f) / passCount;
            float scaleY = 1.0f * (passCount - passF) / passCount;

            int alphaStart = glColorByte(passF * 5.0f * colorAlpha / 255.0f
                    * alphaScale * edgeAlpha);
            int alphaMid = glColorByte(255.0f * 1.0f * colorAlpha / 255.0f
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

        collectGlowScalar(alphaScale, fighter, missile, shiftersShifted, widthShiftCurr, glowShiftCurr,
                glowSpriteTextureId, glowSpriteUScale, glowSpriteVScale,
                posX, posY, midArcAngle, glowR, glowG, glowB, glowA, glowSizeMult,
                glowBrightness, primaryBrightness, edgeAlpha,
                spread, maxSpread, innerWidth, stripWidth,
                0.0f, 1.0f, out);
    }

    private static void collectGlowScalar(float alphaScale, boolean fighter, boolean missile,
                                          boolean shiftersShifted, float widthShiftCurr, float glowShiftCurr,
                                          int glowSpriteTextureId, float glowSpriteUScale, float glowSpriteVScale,
                                          float posX, float posY, float midArcAngle,
                                          int glowR, int glowG, int glowB, int glowA, float glowSizeMult,
                                          float glowBrightness, float primaryBrightness,
                                          float edgeAlpha,
                                          float spread, float maxSpread,
                                          float innerWidth, float stripWidth,
                                          float glowRotation, float glowScaleX,
                                          Sink out) {
        if (glowSpriteTextureId < 0) {
            return;
        }

        float glowSize;
        if (!shiftersShifted) {
            glowSize = stripWidth * (2.0f + 1.0f * primaryBrightness);
        } else {
            float extra = (stripWidth - innerWidth * widthShiftCurr) * 2.0f;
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

        float outerSize = glowSizeMult * (glowSize * 2.0f + pulseSize);
        int outerAlpha = ((byte) (glowA * glowAlpha)) & 0xFF;
        out.addGlow(
                posX, posY, midArcAngle, glowRotation, glowScaleX,
                outerSize,
                0.0f, 0.0f, glowSpriteUScale, glowSpriteVScale,
                glowR, glowG, glowB,
                outerAlpha, glowSpriteTextureId);

        float innerSize = glowSizeMult * glowSize * 0.75f;
        int innerAlpha = ((byte) (255 * glowAlpha)) & 0xFF;
        out.addGlow(
                posX, posY, midArcAngle, glowRotation, glowScaleX,
                innerSize,
                0.0f, 0.0f, glowSpriteUScale, glowSpriteVScale,
                255, 255, 255,
                innerAlpha, glowSpriteTextureId);
    }

    /** 保持 setGlColor 先截断再取低 8 位的语义，不做钳制。 */
    public static int glColorByte(float value) {
        return ((byte) (int) value) & 0xFF;
    }

    public static void expandStripVertices(StripInstance in, ByteBuffer out) {
        out.position(writeStripVertices(in, out, out.position()));
    }

    public static int writeStripVertices(StripInstance in, ByteBuffer out, int offset) {
        float halfWidth = in.halfWidth();
        float rad2 = in.rotation2() * DEG_TO_RAD;
        float sin2 = (float) Math.sin(rad2);
        float cos2 = (float) Math.cos(rad2);
        float rad1 = in.rotation1() * DEG_TO_RAD;
        float sin1 = (float) Math.sin(rad1);
        float cos1 = (float) Math.cos(rad1);
        float radA = in.angle() * DEG_TO_RAD;
        float sinA = (float) Math.sin(radA);
        float cosA = (float) Math.cos(radA);

        int pos = offset;
        for (int vi = 0; vi < STRIP_VERTICES; vi++) {
            float px = vi < 2 ? 0.0f : (vi < 4 ? in.innerLength() : in.stripLength());
            float py = (vi & 1) == 0 ? -halfWidth : halfWidth;
            float u = vi < 2 ? in.texU() : (vi < 4 ? in.texU() + in.texSpan() : in.texU() + in.texAdvance());
            float v = (vi & 1) == 0 ? TEX_MIN : TEX_MAX;
            int alpha = vi < 2 ? in.alphaStart() : (vi < 4 ? in.alphaMid() : 0);

            float x = px * in.scaleX() + in.translateX();
            float y = py * in.scaleY();
            float rx = x * cos2 - y * sin2;
            float ry = x * sin2 + y * cos2;
            x = rx * cos1 - ry * sin1;
            y = rx * sin1 + ry * cos1;
            rx = x * cosA - y * sinA;
            ry = x * sinA + y * cosA;

            putVertex(out, pos, in.posX() + rx, in.posY() + ry, u, v, in.red(), in.green(), in.blue(), alpha);
            pos += VERTEX_BYTES;
        }
        return pos;
    }

    /** 直接以标量参数写入一个条带 quad（vertex 顺序与 {@link #writeStripAsQuads} 相同），返回新偏移。 */
    static int writeStripQuadsFlat(final byte[] out, final int offset,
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
                case 0 -> putVertexBytes(out, offset, wx, wy, u, v, red, green, blue, alpha);
                case 1 -> putVertexBytes(out, offset + VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                case 2 -> {
                    putVertexBytes(out, offset + 3 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                    putVertexBytes(out, offset + 4 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                }
                case 3 -> {
                    putVertexBytes(out, offset + 2 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                    putVertexBytes(out, offset + 5 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                }
                case 4 -> putVertexBytes(out, offset + 7 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                case 5 -> putVertexBytes(out, offset + 6 * VERTEX_BYTES, wx, wy, u, v, red, green, blue, alpha);
                default -> throw new IllegalStateException("Unexpected strip vertex index: " + vi);
            }
        }
        return offset + 8 * VERTEX_BYTES;
    }

    /** 直接以标量参数写入一个核心 quad，返回新偏移（与 {@link #writeCoreAsQuads} 逐位一致）。 */
    static int writeCoreQuadsFlat(final byte[] out, final int offset,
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
            putVertexBytes(out, offset + slot * VERTEX_BYTES,
                    posX + x, posY + y, u, v, red, green, blue, alpha);
        }
        return offset + 4 * VERTEX_BYTES;
    }

    /** 直接以标量参数写入一个辉光 quad，返回新偏移（与 {@link #writeGlowVertices} 逐位一致）。 */
    static int writeGlowQuadsFlat(final byte[] out, final int offset,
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

            putVertexBytes(out, offset + vi * VERTEX_BYTES,
                    posX + x, posY + y, u, v, red, green, blue, alpha);
        }
        return offset + 4 * VERTEX_BYTES;
    }

    private static void putVertexBytes(final byte[] out, final int offset,
                                       final float x, final float y, final float u, final float v,
                                       final int r, final int g, final int b, final int a) {
        final int abgr = (r & 0xFF) | ((g & 0xFF) << 8) | ((b & 0xFF) << 16) | ((a & 0xFF) << 24);
        Standard2DPipelines.putPosUvColorSlot0(out, offset, x, y, u, v, abgr);
    }

    public static int writeStripAsQuads(StripInstance in, ByteBuffer out, int offset) {
        float halfWidth = in.halfWidth();
        float rad2 = in.rotation2() * DEG_TO_RAD;
        float sin2 = (float) Math.sin(rad2);
        float cos2 = (float) Math.cos(rad2);
        float rad1 = in.rotation1() * DEG_TO_RAD;
        float sin1 = (float) Math.sin(rad1);
        float cos1 = (float) Math.cos(rad1);
        float radA = in.angle() * DEG_TO_RAD;
        float sinA = (float) Math.sin(radA);
        float cosA = (float) Math.cos(radA);

        for (int vi = 0; vi < STRIP_VERTICES; vi++) {
            float px = vi < 2 ? 0.0f : (vi < 4 ? in.innerLength() : in.stripLength());
            float py = (vi & 1) == 0 ? -halfWidth : halfWidth;
            float u = vi < 2 ? in.texU() : (vi < 4 ? in.texU() + in.texSpan() : in.texU() + in.texAdvance());
            float v = (vi & 1) == 0 ? TEX_MIN : TEX_MAX;
            int alpha = vi < 2 ? in.alphaStart() : (vi < 4 ? in.alphaMid() : 0);

            float x = px * in.scaleX() + in.translateX();
            float y = py * in.scaleY();
            float rx = x * cos2 - y * sin2;
            float ry = x * sin2 + y * cos2;
            x = rx * cos1 - ry * sin1;
            y = rx * sin1 + ry * cos1;
            rx = x * cosA - y * sinA;
            ry = x * sinA + y * cosA;

            float wx = in.posX() + rx;
            float wy = in.posY() + ry;
            switch (vi) {
                case 0 -> putVertex(out, offset, wx, wy, u, v, in.red(), in.green(), in.blue(), alpha);
                case 1 -> putVertex(out, offset + VERTEX_BYTES, wx, wy, u, v, in.red(), in.green(), in.blue(), alpha);
                case 2 -> {
                    putVertex(out, offset + 3 * VERTEX_BYTES, wx, wy, u, v, in.red(), in.green(), in.blue(), alpha);
                    putVertex(out, offset + 4 * VERTEX_BYTES, wx, wy, u, v, in.red(), in.green(), in.blue(), alpha);
                }
                case 3 -> {
                    putVertex(out, offset + 2 * VERTEX_BYTES, wx, wy, u, v, in.red(), in.green(), in.blue(), alpha);
                    putVertex(out, offset + 5 * VERTEX_BYTES, wx, wy, u, v, in.red(), in.green(), in.blue(), alpha);
                }
                case 4 -> putVertex(out, offset + 7 * VERTEX_BYTES, wx, wy, u, v, in.red(), in.green(), in.blue(), alpha);
                case 5 -> putVertex(out, offset + 6 * VERTEX_BYTES, wx, wy, u, v, in.red(), in.green(), in.blue(), alpha);
                default -> throw new IllegalStateException("Unexpected strip vertex index: " + vi);
            }
        }
        return offset + 8 * VERTEX_BYTES;
    }

    public static void expandCoreVertices(CoreInstance in, ByteBuffer out) {
        out.position(writeCoreVertices(in, out, out.position()));
    }

    public static int writeCoreVertices(CoreInstance in, ByteBuffer out, int offset) {
        float radOmega = in.omegaRotation() * DEG_TO_RAD;
        float sinOmega = (float) Math.sin(radOmega);
        float cosOmega = (float) Math.cos(radOmega);
        float radCore = in.coreRotation() * DEG_TO_RAD;
        float sinCore = (float) Math.sin(radCore);
        float cosCore = (float) Math.cos(radCore);
        float radA = in.angle() * DEG_TO_RAD;
        float sinA = (float) Math.sin(radA);
        float cosA = (float) Math.cos(radA);

        int pos = offset;
        for (int vi = 0; vi < CORE_VERTICES; vi++) {
            float px = vi < 2 ? 0.0f : in.stripLength();
            float py = (vi & 1) == 0 ? -in.halfWidth() : in.halfWidth();
            float u = vi < 2 ? TEX_PAD : 1.0f - TEX_PAD;
            float v = (vi & 1) == 0 ? TEX_MIN : TEX_MAX;

            float x = (px * cosOmega - py * sinOmega) * 0.9f;
            float y = px * sinOmega + py * cosOmega;
            float rx = x * cosCore - y * sinCore;
            float ry = x * sinCore + y * cosCore;
            x = rx * cosA - ry * sinA;
            y = rx * sinA + ry * cosA;

            putVertex(out, pos, in.posX() + x, in.posY() + y, u, v, in.red(), in.green(), in.blue(), in.alpha());
            pos += VERTEX_BYTES;
        }
        return pos;
    }

    public static int writeCoreAsQuads(CoreInstance in, ByteBuffer out, int offset) {
        float radOmega = in.omegaRotation() * DEG_TO_RAD;
        float sinOmega = (float) Math.sin(radOmega);
        float cosOmega = (float) Math.cos(radOmega);
        float radCore = in.coreRotation() * DEG_TO_RAD;
        float sinCore = (float) Math.sin(radCore);
        float cosCore = (float) Math.cos(radCore);
        float radA = in.angle() * DEG_TO_RAD;
        float sinA = (float) Math.sin(radA);
        float cosA = (float) Math.cos(radA);

        for (int vi = 0; vi < CORE_VERTICES; vi++) {
            float px = vi < 2 ? 0.0f : in.stripLength();
            float py = (vi & 1) == 0 ? -in.halfWidth() : in.halfWidth();
            float u = vi < 2 ? TEX_PAD : 1.0f - TEX_PAD;
            float v = (vi & 1) == 0 ? TEX_MIN : TEX_MAX;

            float x = (px * cosOmega - py * sinOmega) * 0.9f;
            float y = px * sinOmega + py * cosOmega;
            float rx = x * cosCore - y * sinCore;
            float ry = x * sinCore + y * cosCore;
            x = rx * cosA - ry * sinA;
            y = rx * sinA + ry * cosA;

            int slot = vi == 2 ? 3 : (vi == 3 ? 2 : vi);
            putVertex(out, offset + slot * VERTEX_BYTES,
                    in.posX() + x, in.posY() + y, u, v, in.red(), in.green(), in.blue(), in.alpha());
        }
        return offset + 4 * VERTEX_BYTES;
    }

    public static void expandGlowVertices(GlowInstance in, ByteBuffer out) {
        out.position(writeGlowVertices(in, out, out.position()));
    }

    public static int writeGlowVertices(GlowInstance in, ByteBuffer out, int offset) {
        float half = in.size() / 2.0f;
        float radCore = in.coreRotation() * DEG_TO_RAD;
        float sinCore = (float) Math.sin(radCore);
        float cosCore = (float) Math.cos(radCore);
        float radA = in.angle() * DEG_TO_RAD;
        float sinA = (float) Math.sin(radA);
        float cosA = (float) Math.cos(radA);

        int pos = offset;
        for (int vi = 0; vi < GLOW_VERTICES; vi++) {
            float cx = vi == 2 || vi == 3 ? in.size() : 0.0f;
            float cy = vi == 1 || vi == 2 ? in.size() : 0.0f;
            float u = vi == 2 || vi == 3 ? in.texU1() : in.texU0();
            float v = vi == 1 || vi == 2 ? in.texV1() : in.texV0();

            float qx = (cx - half) * in.scaleX();
            float qy = cy - half;
            float rx = qx * cosCore - qy * sinCore;
            float ry = qx * sinCore + qy * cosCore;
            float x = rx * cosA - ry * sinA;
            float y = rx * sinA + ry * cosA;

            putVertex(out, pos, in.posX() + x, in.posY() + y, u, v, in.red(), in.green(), in.blue(), in.alpha());
            pos += VERTEX_BYTES;
        }
        return pos;
    }

    public static int writeBatchVertices(CollectedBatch batch, ByteBuffer out, int offset) {
        int pos = offset;
        for (int g = 0; g < batch.strips.size(); g++) {
            List<StripInstance> list = batch.strips.get(g).instances();
            for (int i = 0; i < list.size(); i++) {
                pos = writeStripVertices(list.get(i), out, pos);
            }
        }
        for (int g = 0; g < batch.cores.size(); g++) {
            List<CoreInstance> list = batch.cores.get(g).instances();
            for (int i = 0; i < list.size(); i++) {
                pos = writeCoreVertices(list.get(i), out, pos);
            }
        }
        for (int g = 0; g < batch.glows.size(); g++) {
            List<GlowInstance> list = batch.glows.get(g).instances();
            for (int i = 0; i < list.size(); i++) {
                pos = writeGlowVertices(list.get(i), out, pos);
            }
        }
        return pos;
    }

    public static int totalVertexCount(CollectedBatch batch) {
        return instanceCount(batch.strips) * STRIP_VERTICES
                + instanceCount(batch.cores) * CORE_VERTICES
                + instanceCount(batch.glows) * GLOW_VERTICES;
    }

    public static int expandedVertexBytes(CollectedBatch batch) {
        return totalVertexCount(batch) * VERTEX_BYTES;
    }

    private static int instanceCount(List<? extends EngineGroup> groups) {
        int total = 0;
        for (int i = 0; i < groups.size(); i++) {
            total += groups.get(i).instanceCount();
        }
        return total;
    }

    public static void fillStripIndices(ByteBuffer out, int instanceCount) {
        for (int i = 0; i < instanceCount; i++) {
            appendStripIndices(out, i * STRIP_VERTICES);
        }
    }

    public static void fillCoreIndices(ByteBuffer out, int instanceCount) {
        for (int i = 0; i < instanceCount; i++) {
            appendCoreIndices(out, i * CORE_VERTICES);
        }
    }

    public static void fillGlowIndices(ByteBuffer out, int instanceCount) {
        for (int i = 0; i < instanceCount; i++) {
            appendGlowIndices(out, i * GLOW_VERTICES);
        }
    }

    public static void appendStripIndices(ByteBuffer out, int baseVertex) {
        putIndex(out, baseVertex);
        putIndex(out, baseVertex + 1);
        putIndex(out, baseVertex + 3);
        putIndex(out, baseVertex);
        putIndex(out, baseVertex + 3);
        putIndex(out, baseVertex + 2);
        putIndex(out, baseVertex + 2);
        putIndex(out, baseVertex + 3);
        putIndex(out, baseVertex + 5);
        putIndex(out, baseVertex + 2);
        putIndex(out, baseVertex + 5);
        putIndex(out, baseVertex + 4);
    }

    public static void appendCoreIndices(ByteBuffer out, int baseVertex) {
        putIndex(out, baseVertex);
        putIndex(out, baseVertex + 1);
        putIndex(out, baseVertex + 3);
        putIndex(out, baseVertex);
        putIndex(out, baseVertex + 3);
        putIndex(out, baseVertex + 2);
    }

    public static void appendGlowIndices(ByteBuffer out, int baseVertex) {
        putIndex(out, baseVertex);
        putIndex(out, baseVertex + 1);
        putIndex(out, baseVertex + 2);
        putIndex(out, baseVertex);
        putIndex(out, baseVertex + 2);
        putIndex(out, baseVertex + 3);
    }

    private static void putIndex(ByteBuffer out, int index) {
        out.putShort((short) index);
    }

    private static void putVertex(ByteBuffer out, int offset,
                                  float x, float y, float u, float v,
                                  int r, int g, int b, int a) {
        if (LittleEndianBytes.isLittleEndianHeap(out)) {
            final int base = LittleEndianBytes.checkHeapSliceBounds(out, offset, VERTEX_BYTES);
            final int abgr = (r & 0xFF) | ((g & 0xFF) << 8) | ((b & 0xFF) << 16) | ((a & 0xFF) << 24);
            Standard2DPipelines.putPosUvColorSlot0(out.array(), base, x, y, u, v, abgr);
            return;
        }
        out.putFloat(offset, x);
        out.putFloat(offset + 4, y);
        out.putFloat(offset + 8, u);
        out.putFloat(offset + 12, v);
        out.put(offset + 16, (byte) r);
        out.put(offset + 17, (byte) g);
        out.put(offset + 18, (byte) b);
        out.put(offset + 19, (byte) a);
        out.putFloat(offset + 20, 0.0f);
    }
}

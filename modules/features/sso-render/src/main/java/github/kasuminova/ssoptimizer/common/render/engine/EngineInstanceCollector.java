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

    public static final class CollectedBatch {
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

        void add(StripInstance instance) {
            for (int i = 0, n = strips.size(); i < n; i++) {
                StripGroup group = strips.get(i);
                if (group.textureId() == instance.textureId()) {
                    group.instances().add(instance);
                    return;
                }
            }
            List<StripInstance> list = new ArrayList<>(16);
            list.add(instance);
            strips.add(new StripGroup(instance.textureId(), list));
        }

        void add(CoreInstance instance) {
            for (int i = 0, n = cores.size(); i < n; i++) {
                CoreGroup group = cores.get(i);
                if (group.textureId() == instance.textureId()) {
                    group.instances().add(instance);
                    return;
                }
            }
            List<CoreInstance> list = new ArrayList<>(16);
            list.add(instance);
            cores.add(new CoreGroup(instance.textureId(), list));
        }

        void add(GlowInstance instance) {
            for (int i = 0, n = glows.size(); i < n; i++) {
                GlowGroup group = glows.get(i);
                if (group.textureId() == instance.textureId()) {
                    group.instances().add(instance);
                    return;
                }
            }
            List<GlowInstance> list = new ArrayList<>(16);
            list.add(instance);
            glows.add(new GlowGroup(instance.textureId(), list));
        }
    }

    public static void collect(FrameInput frame, List<SlotInput> slots, CollectedBatch out) {
        float angularRotation = -(frame.angularVelocity() * 0.15f);
        if (frame.omegaMode()) {
            float sign = Math.signum(-frame.angularVelocity());
            float ratio = Math.min(1.0f, Math.abs(frame.angularVelocity()) / 120.0f);
            ratio *= ratio;
            angularRotation = sign * ratio * 10.0f;
        }

        float glowBrightness = frame.secondaryBrightness();
        if (glowBrightness > 0.0f) {
            glowBrightness = (float) Math.sqrt(glowBrightness);
        }
        glowBrightness *= 0.75f;

        for (SlotInput slot : slots) {
            if (frame.fighter()) {
                collectFighterSlot(frame, slot, angularRotation, glowBrightness, out);
            } else {
                collectShipSlot(frame, slot, angularRotation, glowBrightness, out);
            }
        }
    }

    private static void collectShipSlot(FrameInput frame, SlotInput slot,
                                        float angularRotation, float glowBrightness,
                                        CollectedBatch out) {
        float flameLevel = slot.flameLevel();
        float adjustedLevel = slot.adjustedLevel();
        float spread = slot.spread();
        float maxSpread = slot.maxSpread();
        Color color = slot.color();

        float edgeAlpha = flameLevel / 0.4f;
        if (edgeAlpha > 1.0f) {
            edgeAlpha = 1.0f;
        }

        float widthFactor;
        float lengthFactor;
        if (frame.boostedFlameMode()) {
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
        if (frame.omegaMode()) {
            widthFactor *= (spread * 2.0f + maxSpread) / maxSpread;
        } else {
            widthFactor *= (spread + maxSpread) / maxSpread;
        }

        float primaryBrightness = frame.primaryBrightness();
        float length = slot.slotLength() + slot.slotLength() * 0.25f * primaryBrightness;
        length += slot.slotLength() * frame.lengthShiftCurr();
        float width = slot.slotWidth();
        width += slot.slotWidth() * frame.widthShiftCurr();

        float stripLength = length * (0.2f + lengthFactor * 0.8f);
        float innerWidth = slot.slotWidth() * (0.1f + widthFactor * 0.9f);
        float stripWidth = width * (0.1f + widthFactor * 0.9f);

        if (!frame.withSpread()) {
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
        if (frame.omegaMode()) {
            passCount = 1.0f;
            spreadRotation = 0.0f;
        }

        float texU = slot.texU();
        float innerLength = Math.min(innerWidth / 2.0f, stripLength / 4.0f);
        float texSpan = innerLength / stripLength;

        int stripTextureId = slot.primaryGlowType()
                ? frame.stripPrimaryTextureId()
                : frame.stripSecondaryTextureId();
        int layerCount = frame.omegaMode() ? 2 : 1;
        int colorAlpha = color.getAlpha();

        for (int layer = 0; layer < layerCount; layer++) {
            for (int pass = 0; pass < (int) passCount; pass++) {
                float passF = pass;
                float rotation1 = (passCount - passF - 1.0f) / passCount * angularRotation;
                if (frame.omegaMode()) {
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
                        * frame.alphaScale() * edgeAlpha);
                int alphaMid = glColorByte(100.0f * 1.0f * colorAlpha / 255.0f
                        * frame.alphaScale() * edgeAlpha);

                out.add(new StripInstance(
                        slot.posX(), slot.posY(), slot.midArcAngle(),
                        rotation1, rotation2, translateX, scaleX, scaleY,
                        stripWidth * 0.5f, innerLength, stripLength,
                        texU, texSpan, textureAdvance,
                        color.getRed(), color.getGreen(), color.getBlue(),
                        alphaStart, alphaMid, stripTextureId));

                texU += 1.0f / passCount;
            }
        }

        float omegaRotation = frame.omegaMode() ? angularRotation : 0.0f;
        int coreAlpha = glColorByte(flameLevel * 50.0f * colorAlpha / 255.0f
                * frame.alphaScale() * edgeAlpha);
        out.add(new CoreInstance(
                slot.posX(), slot.posY(), slot.midArcAngle(),
                slot.coreRotation(), omegaRotation,
                stripLength, stripWidth * 0.5f,
                color.getRed(), color.getGreen(), color.getBlue(),
                coreAlpha, frame.flameTextureId()));

        // 舰船辉光继承核心 pass 的旋转和 0.9 横向缩放。
        collectGlow(frame, slot, glowBrightness, primaryBrightness, edgeAlpha,
                spread, maxSpread, innerWidth, stripWidth,
                slot.coreRotation(), 0.9f, out);
    }

    private static void collectFighterSlot(FrameInput frame, SlotInput slot,
                                           float angularRotation, float glowBrightness,
                                           CollectedBatch out) {
        float flameLevel = slot.flameLevel();
        float adjustedLevel = slot.adjustedLevel();
        float spread = slot.spread();
        float maxSpread = slot.maxSpread();
        Color color = slot.color();

        float edgeAlpha = flameLevel / 0.4f;
        if (edgeAlpha > 1.0f) {
            edgeAlpha = 1.0f;
        }

        float widthFactor;
        float lengthFactor;
        if (frame.boostedFlameMode()) {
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

        float primaryBrightness = frame.primaryBrightness();
        float length = slot.slotLength() + slot.slotLength() * 0.25f * primaryBrightness;
        length += slot.slotLength() * frame.lengthShiftCurr();
        float width = slot.slotWidth();
        width += slot.slotWidth() * frame.widthShiftCurr();

        float stripLength = length * (0.2f + lengthFactor * 0.8f);
        float innerWidth = slot.slotWidth() * (0.1f + widthFactor * 0.9f);
        float stripWidth = width * (0.1f + widthFactor * 0.9f);

        float textureAdvance = flameLevel * 1.0f;
        float passCount = 3.0f;
        float texU = slot.texU();
        float innerLength = Math.min(innerWidth / 2.0f, stripLength / 4.0f);
        float texSpan = innerLength / stripLength;

        int stripTextureId = slot.primaryGlowType()
                ? frame.stripPrimaryTextureId()
                : frame.stripSecondaryTextureId();
        int colorAlpha = color.getAlpha();

        for (int pass = 0; pass < (int) passCount; pass++) {
            float passF = pass;
            float rotation1 = (passCount - passF - 1.0f) / passCount * angularRotation;
            float translateX = (passCount - passF - 1.0f) * innerLength / (passCount * 2.0f);
            float scaleX = 0.5f + 0.5f * (passF + 1.0f) / passCount;
            float scaleY = 1.0f * (passCount - passF) / passCount;

            int alphaStart = glColorByte(passF * 5.0f * colorAlpha / 255.0f
                    * frame.alphaScale() * edgeAlpha);
            int alphaMid = glColorByte(255.0f * 1.0f * colorAlpha / 255.0f
                    * frame.alphaScale() * edgeAlpha);

            out.add(new StripInstance(
                    slot.posX(), slot.posY(), slot.midArcAngle(),
                    rotation1, 0.0f, translateX, scaleX, scaleY,
                    stripWidth * 0.5f, innerLength, stripLength,
                    texU, texSpan, textureAdvance,
                    color.getRed(), color.getGreen(), color.getBlue(),
                    alphaStart, alphaMid, stripTextureId));

            texU += 1.0f / passCount;
        }

        collectGlow(frame, slot, glowBrightness, primaryBrightness, edgeAlpha,
                spread, maxSpread, innerWidth, stripWidth,
                0.0f, 1.0f, out);
    }

    private static void collectGlow(FrameInput frame, SlotInput slot,
                                    float glowBrightness, float primaryBrightness,
                                    float edgeAlpha,
                                    float spread, float maxSpread,
                                    float innerWidth, float stripWidth,
                                    float glowRotation, float glowScaleX,
                                    CollectedBatch out) {
        if (frame.glowSpriteTextureId() < 0) {
            return;
        }

        float glowSize;
        if (!frame.shiftersShifted()) {
            glowSize = stripWidth * (2.0f + 1.0f * primaryBrightness);
        } else {
            float extra = (stripWidth - innerWidth * frame.widthShiftCurr()) * 2.0f;
            glowSize = extra + extra * 0.5f * primaryBrightness;
            glowSize += extra * frame.glowShiftCurr();
        }

        float glowAlphaBase = Math.max(primaryBrightness * 0.25f, spread / maxSpread * 0.5f);
        glowAlphaBase = Math.max(glowAlphaBase, glowBrightness);
        float glowAlpha = Math.max(glowAlphaBase, 1.0f - 0.4f) * 0.75f * frame.alphaScale();
        glowAlpha = Math.min(edgeAlpha, glowAlpha);

        if (frame.missile()) {
            glowSize *= 2.0f;
        } else if (frame.fighter()) {
            glowSize *= 0.66f;
        }

        if (glowAlpha < 0.5f) {
            glowSize *= 0.15f + 0.85f * (glowAlpha / 0.5f);
        }

        // NaN 必须走不发射分支。
        if (!(glowAlpha > 0.0f)) {
            return;
        }

        Color glowColor = slot.glowColor() != null ? slot.glowColor() : slot.color();
        float glowSizeMult = slot.glowSizeMult();
        float pulseSize = Math.min(glowSize, 15.0f) * 1.0f * primaryBrightness;
        pulseSize *= 1.0f + glowBrightness;

        float outerSize = glowSizeMult * (glowSize * 2.0f + pulseSize);
        int outerAlpha = ((byte) (glowColor.getAlpha() * glowAlpha)) & 0xFF;
        out.add(new GlowInstance(
                slot.posX(), slot.posY(), slot.midArcAngle(), glowRotation, glowScaleX,
                outerSize,
                0.0f, 0.0f, frame.glowSpriteUScale(), frame.glowSpriteVScale(),
                glowColor.getRed(), glowColor.getGreen(), glowColor.getBlue(),
                outerAlpha, frame.glowSpriteTextureId()));

        float innerSize = glowSizeMult * glowSize * 0.75f;
        int innerAlpha = ((byte) (255 * glowAlpha)) & 0xFF;
        out.add(new GlowInstance(
                slot.posX(), slot.posY(), slot.midArcAngle(), glowRotation, glowScaleX,
                innerSize,
                0.0f, 0.0f, frame.glowSpriteUScale(), frame.glowSpriteVScale(),
                255, 255, 255,
                innerAlpha, frame.glowSpriteTextureId()));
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

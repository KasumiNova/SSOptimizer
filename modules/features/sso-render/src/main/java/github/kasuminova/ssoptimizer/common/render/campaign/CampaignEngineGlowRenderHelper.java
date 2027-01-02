package github.kasuminova.ssoptimizer.common.render.campaign;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.campaign.fleet.CampaignFleetMemberView;
import com.fs.starfarer.prototype.Utils;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.state.BlendEquation;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.mixin.render.accessor.EngineGlowSlotAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.SpriteUvAccessor;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.List;
import java.util.function.Consumer;

public final class CampaignEngineGlowRenderHelper {

    private static final Logger LOGGER = Logger.getLogger(CampaignEngineGlowRenderHelper.class);

    public static final float HIT_GLOW_LOD_MARGIN = 3000.0f;

    private static final int   MAX_VERTICES = 8192;
    private static final float HEAD_BACKOFF = 3.0f;

    private CampaignEngineGlowRenderHelper() {
    }

    public record GlowScales(
            float sizeScale,
            float lengthScale
    ) {
    }

    public static GlowScales computeScales(float fullBrightness, float accelBrightness) {
        float sizeScale = 1.0f + 0.75f * (1.0f - accelBrightness);
        float lengthScale = 1.0f + (accelBrightness - 0.75f);
        sizeScale *= 0.5f + 0.5f * fullBrightness;
        lengthScale *= 0.5f + 0.5f * fullBrightness;
        return new GlowScales(sizeScale, lengthScale);
    }

    public static boolean shouldSkipHitGlow(boolean fleetInCurrentLocation, Vector2f fleetLocation, ViewportAPI viewport) {
        return fleetInCurrentLocation && !viewport.isNearViewport(fleetLocation, HIT_GLOW_LOD_MARGIN);
    }

    public static void render(CampaignFleetMemberView view, List<?> slots, TextureObject glowTexture, Sprite hitGlow,
                              Fader accelFader, Fader fullFader, float facing, float alphaMult,
                              @Nullable CampaignFleetAPI fleet,
                              @Nullable ViewportAPI viewport, GlowGeometryCache geometryCache) {
        float fullBrightness = fullFader.getBrightness();
        GlowScales scales = computeScales(fullBrightness, accelFader.getBrightness());
        boolean drawHitGlow = fleet == null || viewport == null
                || !shouldSkipHitGlow(fleet.isInCurrentLocation(), fleet.getLocation(), viewport);

        hitGlow.setAlphaMult(alphaMult);
        BridgeSupport.recordLegacyTextureBlend(true, true, BlendFactor.SRC_ALPHA, BlendFactor.ONE, BlendEquation.INHERIT);
        glowTexture.bind();
        if (slots.isEmpty()) {
            return;
        }

        final Consumer<CampaignArrayMesh> submitter = createMeshSubmitter(facing);
        boolean drewTexturedHitGlow = false;
        Color engineColor = view.getEngineColor().getCurr();
        byte er = (byte) engineColor.getRed();
        byte eg = (byte) engineColor.getGreen();
        byte eb = (byte) engineColor.getBlue();
        byte eZero = (byte) (engineColor.getAlpha() * 0.0f);
        byte eFull = (byte) (engineColor.getAlpha() * alphaMult);
        encodeSlots(slots, geometryCache,
                view.getEngineWidthMult().getCurr(), view.getEngineHeightMult().getCurr(),
                fullBrightness, scales.lengthScale(), er, eg, eb, eZero, eFull,
                submitter);
        BridgeSupport.recordColor4ub(er, eg, eb, eZero);

        if (drawHitGlow) {
            Color hitColor = view.getEngineGlowColor().getCurr();
            hitGlow.setColor(hitColor);
            byte hr = (byte) hitColor.getRed();
            byte hg = (byte) hitColor.getGreen();
            byte hb = (byte) hitColor.getBlue();
            byte ha = (byte) (int) (hitColor.getAlpha() * alphaMult);
            TextureObject hitTexture = hitGlow.getTexture();
            if (hitTexture == null) {
                encodeHitGlowQuads(hitGlow, slots, scales.sizeScale(),
                        view.getEngineGlowSizeMult().getCurr(), false, hr, hg, hb, ha,
                        submitter);
            } else {
                hitTexture.bind();
                applySpriteBlend(hitGlow.getBlendSrc(), hitGlow.getBlendDest());
                encodeHitGlowQuads(hitGlow, slots, scales.sizeScale(),
                        view.getEngineGlowSizeMult().getCurr(), true, hr, hg, hb, ha,
                        submitter);
                BridgeSupport.recordColor4ub(hr, hg, hb, ha);
                drewTexturedHitGlow = true;
            }
        }
        if (drewTexturedHitGlow) {
            Standard2DPipelines.recordLegacyTextureBlend(true, false, null, null, BlendEquation.INHERIT);
        }
    }

    private static Consumer<CampaignArrayMesh> createMeshSubmitter(final float facing) {
        if (facing == 0.0f) {
            return CampaignArrayDraw::submit;
        }
        final float radians = facing * Utils.degreesToRadians;
        final float cos = (float) Math.cos(radians);
        final float sin = (float) Math.sin(radians);
        return mesh -> CampaignArrayDraw.submit(new RotatedMesh(mesh, cos, sin));
    }

    private static void applySpriteBlend(final int glSrc, final int glDst) {
        final BlendFactor src = resolveBlendFactor(glSrc);
        final BlendFactor dst = resolveBlendFactor(glDst);
        if (src == null || dst == null) {
            LOGGER.warn("[SSOptimizer] 战役引擎光晕遇到未识别的 Sprite 混合因子: src=" + glSrc + ", dst=" + glDst);
            return;
        }
        BridgeSupport.recordLegacyTextureBlend(true, true, src, dst, BlendEquation.INHERIT);
    }

    private static @Nullable BlendFactor resolveBlendFactor(final int glFactor) {
        for (final BlendFactor factor : BlendFactor.values()) {
            if (factor.glFactor() == glFactor) {
                return factor;
            }
        }
        return null;
    }

    static void encodeSlots(List<?> slots, GlowGeometryCache cache, float widthMult, float heightMult,
                            float fullBrightness, float lengthScale, byte r, byte g, byte b,
                            byte alphaZero, byte alphaFull, Consumer<CampaignArrayMesh> output) {
        if (slots.isEmpty()) {
            return;
        }
        if (widthMult > 1.0f) {
            widthMult = 1.0f + (widthMult - 1.0f) * fullBrightness;
        }
        int rgb = (r & 255) << 24 | (g & 255) << 16 | (b & 255) << 8;
        int zero = rgb | alphaZero & 255;
        int full = rgb | alphaFull & 255;
        int chunk = MAX_VERTICES / 8;
        int index = 0;
        int count = 0;
        GlowSlot[] group = new GlowSlot[Math.min(chunk, slots.size())];
        for (Object slot : slots) {
            if (count == group.length) {
                output.accept(new GlowQuads(group, count, zero, full));
                group = new GlowSlot[Math.min(chunk, slots.size() - index)];
                count = 0;
            }
            group[count++] = cache.capture(index++, (EngineGlowSlotAccessor) slot,
                    widthMult, lengthScale, heightMult, fullBrightness);
        }
        output.accept(new GlowQuads(group, count, zero, full));
    }

    record GlowSlot(
            float x,
            float y,
            float dirX,
            float dirY,
            float halfWidth,
            float length
    ) {

        void expand(CampaignArrayMesh.Vertex out, int zero, int full) {
            float tailX = dirX * length + x;
            float tailY = dirY * length + y;
            float headX = dirX * -HEAD_BACKOFF + x;
            float headY = dirY * -HEAD_BACKOFF + y;
            float halfHead = halfWidth / 2.0f;
            out.put(headX, headY + halfHead, 1, 1, zero);
            out.put(headX, headY - halfHead, 1, 0, zero);
            out.put(x, y - halfWidth, 0, 0, full);
            out.put(x, y + halfWidth, 0, 1, full);
            out.put(x, y - halfWidth, 0, 0, full);
            out.put(x, y + halfWidth, 0, 1, full);
            out.put(tailX, tailY + halfHead, 1, 1, zero);
            out.put(tailX, tailY - halfHead, 1, 0, zero);
        }

    }

    private record GlowQuads(
            GlowSlot[] slots,
            int count,
            int zero,
            int full
    ) implements CampaignArrayMesh {

        @Override
        public MeshKind kind() {
            return MeshKind.QUADS;
        }

        @Override
        public int vertexCount() {
            return count * 8;
        }

        @Override
        public void expand(Vertex out) {
            for (int i = 0; i < count; i++) {
                slots[i].expand(out, zero, full);
            }
        }

    }

    static void encodeHitGlowQuads(Sprite hitGlow, List<?> slots, float sizeScale, float glowSizeMult,
                                   boolean hasTexture, byte r, byte g, byte b, byte a, Consumer<CampaignArrayMesh> output) {
        SpriteUvAccessor uv = (SpriteUvAccessor) hitGlow;
        float u0 = uv.ssoptimizer$getTexX();
        float v0 = uv.ssoptimizer$getTexY();
        float u1 = u0 + uv.ssoptimizer$getTexWidth();
        float v1 = v0 + uv.ssoptimizer$getTexHeight();
        int offsetX = hitGlow.getOffsetX();
        int offsetY = hitGlow.getOffsetY();
        int chunk = MAX_VERTICES / 4;
        int index = 0;
        int used = 0;
        int rgba = (r & 255) << 24 | (g & 255) << 16 | (b & 255) << 8 | a & 255;
        float @Nullable [] points = hasTexture ? new float[Math.min(chunk, slots.size()) * 3] : null;
        for (Object o : slots) {
            EngineGlowSlotAccessor slot = (EngineGlowSlotAccessor) o;
            float size = slot.ssoptimizer$getGlowSize() * sizeScale * glowSizeMult;
            hitGlow.setSize(size, size);
            if (points == null) {
                continue;
            }
            if (used == points.length) {
                output.accept(new HitQuads(points, used, offsetX, offsetY, u0, v0, u1, v1, rgba));
                points = new float[Math.min(chunk, slots.size() - index) * 3];
                used = 0;
            }
            Vector2f offset = slot.ssoptimizer$getOffset();
            points[used++] = offset.x;
            points[used++] = offset.y;
            points[used++] = size;
            index++;
        }
        if (used > 0 && points != null) {
            output.accept(new HitQuads(points, used, offsetX, offsetY, u0, v0, u1, v1, rgba));
        }
    }

    private record HitQuads(
            float[] points,
            int used,
            int offsetX,
            int offsetY,
            float u0,
            float v0,
            float u1,
            float v1,
            int rgba
    ) implements CampaignArrayMesh {

        @Override
        public MeshKind kind() {
            return MeshKind.QUADS;
        }

        @Override
        public int vertexCount() {
            return used / 3 * 4;
        }

        @Override
        public void expand(Vertex out) {
            for (int i = 0; i < used; i += 3) {
                float size = points[i + 2];
                float x = points[i] - size / 2.0f + offsetX;
                float y = points[i + 1] - size / 2.0f + offsetY;
                out.put(x, y, u0, v0, rgba);
                out.put(x, y + size, u0, v1, rgba);
                out.put(x + size, y + size, u1, v1, rgba);
                out.put(x + size, y, u1, v0, rgba);
            }
        }

    }

    private record RotatedMesh(
            CampaignArrayMesh delegate,
            float cos,
            float sin
    ) implements CampaignArrayMesh {

        @Override
        public MeshKind kind() {
            return delegate.kind();
        }

        @Override
        public int vertexCount() {
            return delegate.vertexCount();
        }

        @Override
        public void expand(final Vertex out) {
            delegate.expand((x, y, u, v, rgba) -> out.put(x * cos - y * sin, x * sin + y * cos, u, v, rgba));
        }

    }

    public static final class GlowGeometryCache {

        private final int[] keys;

        private final @Nullable GlowSlot[] slots;

        public GlowGeometryCache(int slotCount) {
            keys = new int[slotCount * 4];
            slots = new GlowSlot[slotCount];
        }

        public int slotCount() {
            return slots.length;
        }

        GlowSlot capture(int index, EngineGlowSlotAccessor slot, float widthMult,
                         float lengthScale, float heightMult, float fullBrightness) {
            int width = Float.floatToRawIntBits(widthMult);
            int length = Float.floatToRawIntBits(lengthScale);
            int height = Float.floatToRawIntBits(heightMult);
            int brightness = Float.floatToRawIntBits(fullBrightness);
            int base = index * 4;
            GlowSlot cached = slots[index];
            if (cached != null && keys[base] == width && keys[base + 1] == length
                    && keys[base + 2] == height && keys[base + 3] == brightness) {
                return cached;
            }
            float dirX;
            float dirY;
            if (cached == null) {
                float radians = (slot.ssoptimizer$getAngle() - 90.0f) * Utils.degreesToRadians;
                float cos = (float) Math.cos(radians);
                float sin = (float) Math.sin(radians);
                dirX = 0.0f * cos - 1.0f * sin;
                dirY = 0.0f * sin + 1.0f * cos;
            } else {
                dirX = cached.dirX();
                dirY = cached.dirY();
            }
            float halfWidth = slot.ssoptimizer$getWidth() / 2.0f * widthMult;
            float len = slot.ssoptimizer$getBaseLength() * lengthScale * heightMult;
            Vector2f offset = slot.ssoptimizer$getOffset();
            GlowSlot result = new GlowSlot(offset.x, offset.y, dirX, dirY, halfWidth, len);
            keys[base] = width;
            keys[base + 1] = length;
            keys[base + 2] = height;
            keys[base + 3] = brightness;
            slots[index] = result;
            return result;
        }

    }

}

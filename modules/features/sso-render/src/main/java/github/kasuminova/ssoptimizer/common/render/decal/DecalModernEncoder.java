package github.kasuminova.ssoptimizer.common.render.decal;

import com.fs.graphics.FrameBufferObject;
import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import com.fs.starfarer.combat.Bounds;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.renderers.damage.ShipDamageDecal;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvState;
import github.kasuminova.ssoptimizer.common.render.entity.ModernRenderOutcome;
import github.kasuminova.ssoptimizer.common.render.entity.ModernSpriteGeometry;
import github.kasuminova.ssoptimizer.common.render.tessellation.ShipMaskMeshCache;
import github.kasuminova.ssoptimizer.mixin.render.accessor.BatchQuadAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.SpriteUvAccessor;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.List;

/**
 * 舰船受损贴花的无副作用 Flare2D 顶点编码器。
 * 被主线程 {@code DecalRendererMixin} 与并行舰船渲染共同复用，保证模板裁剪与贴花顶点计算保持单一实现。
 */
public final class DecalModernEncoder {

    private static final int MAX_QUADS_PER_DRAW = 4096;
    private static final int TEX_VERTEX_BYTES   = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    private static final int TEX_QUAD_BYTES     = TEX_VERTEX_BYTES * 4;

    @FunctionalInterface
    public interface SlotCoverStencilEmitter { ModernRenderOutcome emitToStencil(CommandEncoder encoder, float originX, float originY); }

    private static final ThreadLocal<Writers> WRITERS = ThreadLocal.withInitial(Writers::new);

    /**
     * 同线程复用的无捕获四边形写入器集合；inUse 守卫保证重入时退化为独立局部实例。
     */
    private static final class Writers {

        boolean                    inUse;
        final SolidClearQuadWriter solidClear = new SolidClearQuadWriter();
        final BaseQuadWriter       base       = new BaseQuadWriter();
        final GlowQuadWriter       glow       = new GlowQuadWriter();

    }

    private static final class SolidClearQuadWriter implements CommandEncoder.InstanceWriter {

        float x0;
        float y0;
        float x1;
        float y1;
        float x2;
        float y2;
        float x3;
        float y3;
        int   abgr;

        @Override
        public void write(final ByteBuffer dst, final int off) {
            ModernSpriteGeometry.writeSolidQuad(dst, off, x0, y0, x1, y1, x2, y2, x3, y3, abgr);
        }

    }

    private static final class BaseQuadWriter implements CommandEncoder.InstanceWriter {

        @Nullable
        List<ShipDamageDecal> decals;

        int   count;
        int   startIndex;
        int   batchQuads;
        int   nextIndex;
        float alphaMult;
        float originX;
        float originY;
        float outerAngleDeg;
        float outerCos;
        float outerSin;

        @Override
        public void write(final ByteBuffer dst, final int off) {
            final List<ShipDamageDecal> decals = this.decals;
            if (decals == null) {
                nextIndex = startIndex;
                return;
            }
            int written = 0;
            int idx = startIndex;
            while (written < batchQuads && idx < count) {
                final ShipDamageDecal decal = decals.get(idx++);
                final ShipDamageDecalState ds = (ShipDamageDecalState) decal;
                if (0.9f + 0.1f * ds.ssoptimizer$getFlickerValue() < 0.0f) {
                    continue;
                }
                final BatchQuadAccessor qa = (BatchQuadAccessor) decal.getQuad1();
                final float baseAlpha = ds.ssoptimizer$getAlpha() * DecalMath.INV_255 * alphaMult;
                final int abgr = Standard2DPipelines.rgbaToAbgr(
                        DecalMath.packPremultRgba(qa.ssoptimizer$getColor(), baseAlpha));
                writeRotatedQuad(dst, off + written * TEX_QUAD_BYTES, qa,
                        originX, originY, outerAngleDeg, outerCos, outerSin, abgr);
                written++;
            }
            nextIndex = idx;
        }

        void clearRefs() {
            decals = null;
        }

    }

    private static final class GlowQuadWriter implements CommandEncoder.InstanceWriter {

        @Nullable
        List<ShipDamageDecal> decals;

        int   count;
        int   startIndex;
        int   batchQuads;
        int   nextIndex;
        float alphaMult;
        float originX;
        float originY;
        float outerAngleDeg;
        float outerCos;
        float outerSin;

        @Override
        public void write(final ByteBuffer dst, final int off) {
            final List<ShipDamageDecal> decals = this.decals;
            if (decals == null) {
                nextIndex = startIndex;
                return;
            }
            int written = 0;
            int idx = startIndex;
            while (written < batchQuads && idx < count) {
                final ShipDamageDecal decal = decals.get(idx++);
                final ShipDamageDecalState ds = (ShipDamageDecalState) decal;
                final float flicker = 0.9f + 0.1f * ds.ssoptimizer$getFlickerValue();
                if (flicker < 0.0f) {
                    continue;
                }
                final int glowLevel = ds.ssoptimizer$computeGlowLevel(alphaMult, flicker);
                if (glowLevel <= 0) {
                    continue;
                }
                final BatchQuadAccessor qa = (BatchQuadAccessor) decal.getQuad2();
                final int abgr = Standard2DPipelines.rgbaToAbgr(
                        DecalMath.packGlowRgba(glowLevel, qa.ssoptimizer$getAlpha()));
                writeRotatedQuad(dst, off + written * TEX_QUAD_BYTES, qa,
                        originX, originY, outerAngleDeg, outerCos, outerSin, abgr);
                written++;
            }
            nextIndex = idx;
        }

        void clearRefs() {
            decals = null;
        }

    }

    private DecalModernEncoder() {
    }

    /**
     * 在世界坐标 {@code (worldX, worldY)} 处完整编码舰船受损贴花（含声明式模板清空、轮廓写 1 与贴花绘制）。
     * 本方法为纯只读，不会修改 {@code BatchQuad} 或触发延迟纹理上传。
     */
    public static ModernRenderOutcome encodeWorldSpace(final CommandEncoder encoder,
                                                       final DecalRendererState state,
                                                       final Ship ship,
                                                       final Sprite hullSprite,
                                                       final float worldX,
                                                       final float worldY,
                                                       final float facingDeg,
                                                       final float hullWidth,
                                                       final float hullHeight,
                                                       final float alphaMult,
                                                       final long readyTexGen,
                                                       final SlotCoverStencilEmitter slotCoverStencilEmitter) {
        if (state == null || hullSprite == null || alphaMult <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final List<ShipDamageDecal> decals = state.ssoptimizer$getDecals();
        final int count = decals.size();
        if (count == 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        if (FrameBufferObject.renderingToFbo) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }

        final boolean renderGlow = !ship.isFighter() || ship.isHulk();
        int baseVisible = 0;
        int glowVisible = 0;
        for (int i = 0; i < count; i++) {
            final ShipDamageDecalState ds = (ShipDamageDecalState) decals.get(i);
            final float flicker = 0.9f + 0.1f * ds.ssoptimizer$getFlickerValue();
            if (flicker < 0.0f) {
                continue;
            }
            baseVisible++;
            if (renderGlow && ds.ssoptimizer$computeGlowLevel(alphaMult, flicker) > 0) {
                glowVisible++;
            }
        }
        if (baseVisible == 0 && glowVisible == 0) {
            return ModernRenderOutcome.SKIPPED;
        }

        final TextureObject baseTexture = state.ssoptimizer$getBaseTexture();
        final int baseTexId = baseVisible > 0
                ? ModernSpriteGeometry.peekRawTextureId(baseTexture, readyTexGen)
                : 0;
        if (baseTexId < 0) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final TextureObject glowTexture = glowVisible > 0 ? state.ssoptimizer$getGlowTexture() : null;
        final int glowTexId = glowVisible > 0
                ? ModernSpriteGeometry.peekRawTextureId(glowTexture, readyTexGen)
                : 0;
        if (glowTexId < 0) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final boolean drawBase = baseVisible > 0 && baseTexId > 0;
        final boolean drawGlow = glowVisible > 0 && glowTexId > 0;
        if (!drawBase && !drawGlow) {
            return ModernRenderOutcome.SKIPPED;
        }

        final float shipAngleDeg = facingDeg - 90.0f;
        final Bounds visualBounds = ship.getVisualBounds();
        final Bounds decalBounds = ship.getDecalBounds();
        final boolean useBoundsClip = visualBounds != null && decalBounds != null;

        if (useBoundsClip) {
            final float[] triangles = ShipMaskMeshCache.resolveTriangles(decalBounds);
            if (triangles == null) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encoder.nextStencilRef();
            if (slotCoverStencilEmitter != null) {
                final ModernRenderOutcome coverOutcome = slotCoverStencilEmitter.emitToStencil(encoder, worldX, worldY);
                if (coverOutcome == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
            }
            ShipMaskMeshCache.encodeTrianglesTransformed(
                    encoder, Standard2DPipelines.solidWorldStencilWriteRef(), BlendMode.DISABLED,
                    triangles, worldX, worldY, facingDeg, 0xFFFFFFFF);
        } else {
            final int hullTexId = ModernSpriteGeometry.peekSpriteTextureId(hullSprite, readyTexGen);
            if (hullTexId < 0) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encoder.nextStencilRef();
            encodeHullSpriteStencilWrite(encoder, Standard2DPipelines.texturedWorldStencilWriteRefAlphaDiscard(),
                    hullSprite, hullTexId, worldX, worldY, hullWidth, hullHeight, shipAngleDeg);
            if (slotCoverStencilEmitter != null) {
                final ModernRenderOutcome coverOutcome = slotCoverStencilEmitter.emitToStencil(encoder, worldX, worldY);
                if (coverOutcome == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
            }
        }

        final float outerCos;
        final float outerSin;
        if (shipAngleDeg == 0.0f) {
            outerCos = 1.0f;
            outerSin = 0.0f;
        } else {
            final double rad = Math.toRadians(shipAngleDeg);
            outerCos = (float) Math.cos(rad);
            outerSin = (float) Math.sin(rad);
        }

        final RenderPipeline decalPipeline = Standard2DPipelines.texturedWorldStencilEqualRef();
        if (drawBase) {
            encodeBaseQuads(encoder, decalPipeline, state.ssoptimizer$getBaseBlendMode(), baseTexId,
                    decals, count, alphaMult, worldX, worldY, shipAngleDeg, outerCos, outerSin, baseVisible);
        }
        if (drawGlow) {
            encodeGlowQuads(encoder, decalPipeline, glowTexId,
                    decals, count, alphaMult, worldX, worldY, shipAngleDeg, outerCos, outerSin, glowVisible);
        }
        return ModernRenderOutcome.ENCODED;
    }

    public static void encodeStencilClearSquare(final CommandEncoder encoder,
                                                final float centerX,
                                                final float centerY,
                                                final float halfSize) {
        final Writers pooled = WRITERS.get();
        final Writers writers;
        final boolean pooledUsed;
        if (pooled.inUse) {
            writers = new Writers();
            pooledUsed = false;
        } else {
            pooled.inUse = true;
            pooledUsed = true;
            writers = pooled;
        }
        try {
            final SolidClearQuadWriter writer = writers.solidClear;
            writer.x0 = centerX - halfSize;
            writer.y0 = centerY - halfSize;
            writer.x1 = centerX - halfSize;
            writer.y1 = centerY + halfSize;
            writer.x2 = centerX + halfSize;
            writer.y2 = centerY + halfSize;
            writer.x3 = centerX + halfSize;
            writer.y3 = centerY - halfSize;
            writer.abgr = 0xFFFFFFFF;
            encoder.drawQuads(Standard2DPipelines.solidWorldStencilClearZero(), BlendMode.DISABLED, 0, 1, writer);
        } finally {
            if (pooledUsed) {
                pooled.inUse = false;
            }
        }
    }

    public static void encodeHullSpriteStencilWriteOne(final CommandEncoder encoder,
                                                       final Sprite hullSprite,
                                                       final int hullTexId,
                                                       final float centerX,
                                                       final float centerY,
                                                       final float hullWidth,
                                                       final float hullHeight,
                                                       final float angleDeg) {
        encodeHullSpriteStencilWrite(encoder, Standard2DPipelines.texturedWorldStencilWriteOneAlphaDiscard(),
                hullSprite, hullTexId, centerX, centerY, hullWidth, hullHeight, angleDeg);
    }

    private static void encodeHullSpriteStencilWrite(final CommandEncoder encoder,
                                                     final RenderPipeline stencilWritePipeline,
                                                     final Sprite hullSprite,
                                                     final int hullTexId,
                                                     final float centerX,
                                                     final float centerY,
                                                     final float hullWidth,
                                                     final float hullHeight,
                                                     final float angleDeg) {
        final float w = Math.max(0.0f, hullWidth - 2.0f);
        final float h = Math.max(0.0f, hullHeight - 2.0f);
        if (hullTexId <= 0 || w <= 0.0f || h <= 0.0f) {
            return;
        }
        final SpriteUvAccessor hullAcc = (SpriteUvAccessor) hullSprite;
        final float rawCx = hullAcc.ssoptimizer$getCenterX();
        final float rawCy = hullAcc.ssoptimizer$getCenterY();
        final float cx = resolveHullStencilCenter(rawCx, rawCy, w, true);
        final float cy = resolveHullStencilCenter(rawCx, rawCy, h, false);
        final float pivotX = centerX + hullAcc.ssoptimizer$getOffsetX();
        final float pivotY = centerY + hullAcc.ssoptimizer$getOffsetY();
        final AtlasUvState hullUv = (AtlasUvState) hullSprite;
        final float u0 = hullUv.ssoptimizer$rawTexX();
        final float v0 = hullUv.ssoptimizer$rawTexY();
        final float u1 = u0 + hullUv.ssoptimizer$rawTexWidth();
        final float v1 = v0 + hullUv.ssoptimizer$rawTexHeight();
        ModernSpriteGeometry.emitRotatedQuad(
                encoder, stencilWritePipeline, BlendMode.DISABLED, hullTexId,
                pivotX, pivotY, -cx, -cy, w - cx, h - cy, angleDeg,
                u0, v0, u1, v1,
                0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF);
    }

    static float resolveHullStencilCenter(final float rawCenterX,
                                          final float rawCenterY,
                                          final float shrunkDimension,
                                          final boolean xAxis) {
        if (rawCenterX != -1.0f && rawCenterY != -1.0f) {
            return xAxis ? rawCenterX : rawCenterY;
        }
        return shrunkDimension * 0.5f;
    }

    public static void encodeBaseQuads(final CommandEncoder encoder,
                                       final RenderPipeline pipeline,
                                       final BlendMode blendMode,
                                       final int texId,
                                       final List<ShipDamageDecal> decals,
                                       final int count,
                                       final float alphaMult,
                                       final float originX,
                                       final float originY,
                                       final float outerAngleDeg,
                                       final float outerCos,
                                       final float outerSin,
                                       final int totalVisible) {
        if (totalVisible <= 0) {
            return;
        }
        final Writers pooled = WRITERS.get();
        final Writers writers;
        final boolean pooledUsed;
        if (pooled.inUse) {
            writers = new Writers();
            pooledUsed = false;
        } else {
            pooled.inUse = true;
            pooledUsed = true;
            writers = pooled;
        }
        try {
            final BaseQuadWriter writer = writers.base;
            writer.decals = decals;
            writer.count = count;
            writer.alphaMult = alphaMult;
            writer.originX = originX;
            writer.originY = originY;
            writer.outerAngleDeg = outerAngleDeg;
            writer.outerCos = outerCos;
            writer.outerSin = outerSin;
            int remaining = totalVisible;
            int cursor = 0;
            while (remaining > 0) {
                final int batchQuads = Math.min(remaining, MAX_QUADS_PER_DRAW);
                writer.startIndex = cursor;
                writer.batchQuads = batchQuads;
                writer.nextIndex = cursor;
                encoder.drawQuads(pipeline, blendMode, texId, batchQuads, writer);
                cursor = writer.nextIndex;
                remaining -= batchQuads;
            }
        } finally {
            if (pooledUsed) {
                pooled.base.clearRefs();
                pooled.inUse = false;
            }
        }
    }

    public static void encodeGlowQuads(final CommandEncoder encoder,
                                       final RenderPipeline pipeline,
                                       final int texId,
                                       final List<ShipDamageDecal> decals,
                                       final int count,
                                       final float alphaMult,
                                       final float originX,
                                       final float originY,
                                       final float outerAngleDeg,
                                       final float outerCos,
                                       final float outerSin,
                                       final int totalVisible) {
        if (totalVisible <= 0) {
            return;
        }
        final Writers pooled = WRITERS.get();
        final Writers writers;
        final boolean pooledUsed;
        if (pooled.inUse) {
            writers = new Writers();
            pooledUsed = false;
        } else {
            pooled.inUse = true;
            pooledUsed = true;
            writers = pooled;
        }
        try {
            final GlowQuadWriter writer = writers.glow;
            writer.decals = decals;
            writer.count = count;
            writer.alphaMult = alphaMult;
            writer.originX = originX;
            writer.originY = originY;
            writer.outerAngleDeg = outerAngleDeg;
            writer.outerCos = outerCos;
            writer.outerSin = outerSin;
            int remaining = totalVisible;
            int cursor = 0;
            while (remaining > 0) {
                final int batchQuads = Math.min(remaining, MAX_QUADS_PER_DRAW);
                writer.startIndex = cursor;
                writer.batchQuads = batchQuads;
                writer.nextIndex = cursor;
                encoder.drawQuads(pipeline, BlendMode.ADDITIVE, texId, batchQuads, writer);
                cursor = writer.nextIndex;
                remaining -= batchQuads;
            }
        } finally {
            if (pooledUsed) {
                pooled.glow.clearRefs();
                pooled.inUse = false;
            }
        }
    }

    public static int fillLegacyBaseQuads(final FloatBuffer positions,
                                          final FloatBuffer texCoords,
                                          final ByteBuffer colors,
                                          final List<ShipDamageDecal> decals,
                                          final int count,
                                          final float alphaMult,
                                          final float outerAngleDeg,
                                          final float outerCos,
                                          final float outerSin) {
        int written = 0;
        for (int i = 0; i < count; i++) {
            final ShipDamageDecal decal = decals.get(i);
            final ShipDamageDecalState ds = (ShipDamageDecalState) decal;
            if (0.9f + 0.1f * ds.ssoptimizer$getFlickerValue() < 0.0f) {
                continue;
            }
            final BatchQuadAccessor qa = (BatchQuadAccessor) decal.getQuad1();
            final float baseAlpha = ds.ssoptimizer$getAlpha() * DecalMath.INV_255 * alphaMult;
            final int rgba = DecalMath.packPremultRgba(qa.ssoptimizer$getColor(), baseAlpha);
            writeRotatedQuadLegacy(positions, texCoords, colors, written, qa, outerAngleDeg, outerCos, outerSin, rgba);
            written++;
        }
        return written;
    }

    public static int fillLegacyGlowQuads(final FloatBuffer positions,
                                          final FloatBuffer texCoords,
                                          final ByteBuffer colors,
                                          final List<ShipDamageDecal> decals,
                                          final int count,
                                          final float alphaMult,
                                          final float outerAngleDeg,
                                          final float outerCos,
                                          final float outerSin) {
        int written = 0;
        for (int i = 0; i < count; i++) {
            final ShipDamageDecal decal = decals.get(i);
            final ShipDamageDecalState ds = (ShipDamageDecalState) decal;
            final float flicker = 0.9f + 0.1f * ds.ssoptimizer$getFlickerValue();
            if (flicker < 0.0f) {
                continue;
            }
            final int glowLevel = ds.ssoptimizer$computeGlowLevel(alphaMult, flicker);
            if (glowLevel <= 0) {
                continue;
            }
            final BatchQuadAccessor qa = (BatchQuadAccessor) decal.getQuad2();
            final int rgba = DecalMath.packGlowRgba(glowLevel, qa.ssoptimizer$getAlpha());
            writeRotatedQuadLegacy(positions, texCoords, colors, written, qa, outerAngleDeg, outerCos, outerSin, rgba);
            written++;
        }
        return written;
    }

    private static void writeRotatedQuadLegacy(final FloatBuffer positions,
                                               final FloatBuffer texCoords,
                                               final ByteBuffer colors,
                                               final int quadIndex,
                                               final BatchQuadAccessor qa,
                                               final float outerAngleDeg,
                                               final float outerCos,
                                               final float outerSin,
                                               final int rgba) {
        final float qw = qa.ssoptimizer$getWidth();
        final float qh = qa.ssoptimizer$getHeight();
        final float lx = qa.ssoptimizer$getCenterX();
        final float ly = qa.ssoptimizer$getCenterY();
        final float cx = lx * outerCos - ly * outerSin;
        final float cy = lx * outerSin + ly * outerCos;

        final float totalAngle = qa.ssoptimizer$getRotation() + outerAngleDeg;
        final float cos;
        final float sin;
        if (totalAngle == 0.0f) {
            cos = 1.0f;
            sin = 0.0f;
        } else {
            final double rad = Math.toRadians(totalAngle);
            cos = (float) Math.cos(rad);
            sin = (float) Math.sin(rad);
        }
        final float ux = qw * cos;
        final float uy = qw * sin;
        final float vx = -qh * sin;
        final float vy = qh * cos;
        final float ox = cx - (ux * 0.5f + vx * 0.5f);
        final float oy = cy - (uy * 0.5f + vy * 0.5f);

        final float u0 = qa.ssoptimizer$getU();
        final float v0 = qa.ssoptimizer$getV();
        final float u1 = u0 + qa.ssoptimizer$getUWidth();
        final float v1 = v0 + qa.ssoptimizer$getVHeight();

        final int pBase = quadIndex << 3;
        positions.put(pBase, ox);
        positions.put(pBase + 1, oy);
        positions.put(pBase + 2, ox + vx);
        positions.put(pBase + 3, oy + vy);
        positions.put(pBase + 4, ox + ux + vx);
        positions.put(pBase + 5, oy + uy + vy);
        positions.put(pBase + 6, ox + ux);
        positions.put(pBase + 7, oy + uy);

        texCoords.put(pBase, u0);
        texCoords.put(pBase + 1, v0);
        texCoords.put(pBase + 2, u0);
        texCoords.put(pBase + 3, v1);
        texCoords.put(pBase + 4, u1);
        texCoords.put(pBase + 5, v1);
        texCoords.put(pBase + 6, u1);
        texCoords.put(pBase + 7, v0);

        final byte r = (byte) ((rgba >>> 24) & 0xFF);
        final byte g = (byte) ((rgba >>> 16) & 0xFF);
        final byte b = (byte) ((rgba >>> 8) & 0xFF);
        final byte a = (byte) (rgba & 0xFF);
        final int cBase = quadIndex << 4;
        for (int v = 0; v < 4; v++) {
            final int off = cBase + (v << 2);
            colors.put(off, r);
            colors.put(off + 1, g);
            colors.put(off + 2, b);
            colors.put(off + 3, a);
        }
    }

    private static void writeRotatedQuad(final ByteBuffer dst,
                                         final int offset,
                                         final BatchQuadAccessor qa,
                                         final float originX,
                                         final float originY,
                                         final float outerAngleDeg,
                                         final float outerCos,
                                         final float outerSin,
                                         final int abgr) {
        final float qw = qa.ssoptimizer$getWidth();
        final float qh = qa.ssoptimizer$getHeight();
        final float lx = qa.ssoptimizer$getCenterX();
        final float ly = qa.ssoptimizer$getCenterY();
        final float cx = originX + lx * outerCos - ly * outerSin;
        final float cy = originY + lx * outerSin + ly * outerCos;

        final float totalAngle = qa.ssoptimizer$getRotation() + outerAngleDeg;
        final float cos;
        final float sin;
        if (totalAngle == 0.0f) {
            cos = 1.0f;
            sin = 0.0f;
        } else {
            final double rad = Math.toRadians(totalAngle);
            cos = (float) Math.cos(rad);
            sin = (float) Math.sin(rad);
        }
        final float ux = qw * cos;
        final float uy = qw * sin;
        final float vx = -qh * sin;
        final float vy = qh * cos;
        final float ox = cx - (ux * 0.5f + vx * 0.5f);
        final float oy = cy - (uy * 0.5f + vy * 0.5f);

        final float u0 = qa.ssoptimizer$getU();
        final float v0 = qa.ssoptimizer$getV();
        final float u1 = u0 + qa.ssoptimizer$getUWidth();
        final float v1 = v0 + qa.ssoptimizer$getVHeight();

        ModernSpriteGeometry.writeTexVertex(dst, offset, ox, oy, u0, v0, abgr);
        ModernSpriteGeometry.writeTexVertex(dst, offset + TEX_VERTEX_BYTES, ox + vx, oy + vy, u0, v1, abgr);
        ModernSpriteGeometry.writeTexVertex(dst, offset + TEX_VERTEX_BYTES * 2, ox + ux + vx, oy + uy + vy, u1, v1, abgr);
        ModernSpriteGeometry.writeTexVertex(dst, offset + TEX_VERTEX_BYTES * 3, ox + ux, oy + uy, u1, v0, abgr);
    }

}

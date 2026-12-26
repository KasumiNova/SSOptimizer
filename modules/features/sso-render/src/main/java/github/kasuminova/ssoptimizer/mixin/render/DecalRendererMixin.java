package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.FrameBufferObject;
import com.fs.graphics.Sprite;
import com.fs.graphics.SpriteBatch;
import com.fs.graphics.TextureObject;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.renderers.damage.ShipDamageDecal;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvState;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMath;
import github.kasuminova.ssoptimizer.common.render.decal.DecalRendererState;
import github.kasuminova.ssoptimizer.common.render.decal.ShipDamageDecalState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mixin.render.accessor.BatchQuadAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.nio.ByteBuffer;
import java.util.List;

/** 基于 Flare2D 声明式颜色掩码与模板状态实现的 DecalRenderer 批处理渲染。 */
@Mixin(targets = GameClassNames.DECAL_RENDERER_DOTTED)
public abstract class DecalRendererMixin {
    @Unique
    private static final int MAX_QUADS_PER_DRAW = 4096;

    @Shadow(remap = false)
    private Ship ship;

    @Overwrite(remap = false)
    public void render(final Sprite hullSprite, final float alphaMult) {
        final DecalRendererState state = (DecalRendererState) this;
        final List<ShipDamageDecal> decals = state.ssoptimizer$getDecals();
        final int count = decals.size();
        if (count == 0 || alphaMult <= 0.0f) {
            return;
        }
        state.ssoptimizer$prepareForRender();

        final TextureObject baseTexture = state.ssoptimizer$getBaseTexture();
        final BlendMode baseBlend = ssoptimizer$resolveBlendMode(
                state.ssoptimizer$getBaseBlendSrc(), state.ssoptimizer$getBaseBlendDst());

        if (FrameBufferObject.renderingToFbo) {
            ssoptimizer$submitDecals(
                    Standard2DPipelines.texturedWorldRgbOnly(),
                    decals, count, alphaMult, hullSprite.getAngle(),
                    baseTexture, baseBlend, null, false);
            return;
        }

        final float shipAngleDeg = this.ship.getFacing() - 90.0f;
        final boolean renderGlow = !this.ship.isFighter() || this.ship.isHulk();
        final TextureObject glowTexture = renderGlow ? state.ssoptimizer$getGlowTexture() : null;
        final boolean useBoundsClip = this.ship.getVisualBounds() != null && this.ship.getDecalBounds() != null;

        if (useBoundsClip) {
            this.ship.clipToBounds(0.0f, 0.0f, true);
            ssoptimizer$submitDecals(
                    Standard2DPipelines.texturedWorldTriangles(),
                    decals, count, alphaMult, shipAngleDeg,
                    baseTexture, baseBlend, glowTexture, renderGlow);
            BridgeSupport.recordDisableStencilTest();
            return;
        }

        // 无几何边界裁剪时，用声明式模板管线清空船体周边模板并写入船体轮廓。
        ssoptimizer$submitHullStencilMask(hullSprite, this.ship.getCollisionRadius() + 25.0f);

        // 武器槽盖走游戏本体方法，临时开启兼容域模板写 1，退出后由 Flare2D 声明式管线继续裁剪贴花。
        BridgeSupport.recordStencilWriteOneBegin();
        this.ship.renderSlotCovers(null, false, 1.0f);
        BridgeSupport.recordStencilWriteOneEnd();

        ssoptimizer$submitDecals(
                Standard2DPipelines.texturedWorldStencilEqualOne(),
                decals, count, alphaMult, shipAngleDeg,
                baseTexture, baseBlend, glowTexture, renderGlow);
    }

    @Unique
    private static void ssoptimizer$submitHullStencilMask(final Sprite hullSprite, final float clearRadius) {
        final int hullTexId = ssoptimizer$resolveSpriteTextureId(hullSprite);
        final AtlasUvState hullUv = (AtlasUvState) hullSprite;
        final float w = Math.max(0.0f, hullSprite.getWidth() - 2.0f);
        final float h = Math.max(0.0f, hullSprite.getHeight() - 2.0f);
        final float angleDeg = hullSprite.getAngle();

        final CommandEncoder encoder = Standard2DPipelines.encoderPool().acquire();
        boolean sealed = false;
        final CommandSegment segment;
        try {
            encoder.drawQuads(Standard2DPipelines.solidWorldStencilClearZero(), BlendMode.DISABLED, 0, 1,
                    (dst, off) -> {
                        ssoptimizer$writeSolidVertex(dst, off, -clearRadius, -clearRadius, 0xFFFFFFFF);
                        ssoptimizer$writeSolidVertex(dst, off + 12, -clearRadius, clearRadius, 0xFFFFFFFF);
                        ssoptimizer$writeSolidVertex(dst, off + 24, clearRadius, clearRadius, 0xFFFFFFFF);
                        ssoptimizer$writeSolidVertex(dst, off + 36, clearRadius, -clearRadius, 0xFFFFFFFF);
                    });
            if (hullTexId > 0 && w > 0.0f && h > 0.0f) {
                final float u0 = hullUv.ssoptimizer$rawTexX();
                final float v0 = hullUv.ssoptimizer$rawTexY();
                final float u1 = u0 + hullUv.ssoptimizer$rawTexWidth();
                final float v1 = v0 + hullUv.ssoptimizer$rawTexHeight();
                final float cos;
                final float sin;
                if (angleDeg == 0.0f) {
                    cos = 1.0f;
                    sin = 0.0f;
                } else {
                    final double rad = Math.toRadians(angleDeg);
                    cos = (float) Math.cos(rad);
                    sin = (float) Math.sin(rad);
                }
                final float ux = w * cos;
                final float uy = w * sin;
                final float vx = -h * sin;
                final float vy = h * cos;
                final float ox = -(ux * 0.5f + vx * 0.5f);
                final float oy = -(uy * 0.5f + vy * 0.5f);
                encoder.drawQuads(Standard2DPipelines.texturedWorldStencilWriteOneAlphaDiscard(),
                        BlendMode.DISABLED, hullTexId, 1, (dst, off) -> {
                            ssoptimizer$writeTexturedVertex(dst, off, ox, oy, u0, v0, 0xFFFFFFFF);
                            ssoptimizer$writeTexturedVertex(dst, off + 20, ox + vx, oy + vy, u0, v1, 0xFFFFFFFF);
                            ssoptimizer$writeTexturedVertex(dst, off + 40, ox + ux + vx, oy + uy + vy, u1, v1, 0xFFFFFFFF);
                            ssoptimizer$writeTexturedVertex(dst, off + 60, ox + ux, oy + uy, u1, v0, 0xFFFFFFFF);
                        });
            }
            segment = Standard2DPipelines.encoderPool().sealToPool(encoder);
            sealed = true;
        } finally {
            if (!sealed) {
                Standard2DPipelines.encoderPool().releaseUnused(encoder);
            }
        }
        Standard2DPipelines.submitSegment(segment);
    }

    @Unique
    private static void ssoptimizer$submitDecals(final RenderPipeline pipeline,
                                                 final List<ShipDamageDecal> decals,
                                                 final int count,
                                                 final float alphaMult,
                                                 final float outerAngleDeg,
                                                 final TextureObject baseTexture,
                                                 final BlendMode baseBlend,
                                                 final TextureObject glowTexture,
                                                 final boolean renderGlow) {
        final int baseTexId = ssoptimizer$resolveTextureId(baseTexture);
        final float outerCos;
        final float outerSin;
        if (outerAngleDeg == 0.0f) {
            outerCos = 1.0f;
            outerSin = 0.0f;
        } else {
            final double rad = Math.toRadians(outerAngleDeg);
            outerCos = (float) Math.cos(rad);
            outerSin = (float) Math.sin(rad);
        }

        int baseVisible = 0;
        int glowVisible = 0;
        for (int i = 0; i < count; i++) {
            final ShipDamageDecal decal = decals.get(i);
            final ShipDamageDecalState ds = (ShipDamageDecalState) decal;
            final float flicker = 0.9f + 0.1f * ds.ssoptimizer$getFlickerValue();
            if (flicker < 0.0f) {
                continue;
            }
            final SpriteBatch.BatchQuad q1 = decal.getQuad1();
            final float baseAlpha = ds.ssoptimizer$getAlpha() * DecalMath.INV_255 * alphaMult;
            if (q1.getAlpha() != baseAlpha) {
                q1.setAlpha(baseAlpha);
            }
            baseVisible++;
            if (renderGlow) {
                final int glowLevel = ds.ssoptimizer$computeGlowLevel(alphaMult, flicker);
                ds.ssoptimizer$syncQuad2Glow(glowLevel);
                if (glowLevel > 0) {
                    glowVisible++;
                }
            }
        }
        if (baseVisible == 0 && glowVisible == 0) {
            return;
        }

        final int glowTexId = glowVisible > 0 ? ssoptimizer$resolveTextureId(glowTexture) : 0;
        final boolean drawBase = baseVisible > 0 && baseTexId > 0;
        final boolean drawGlow = glowVisible > 0 && glowTexId > 0;
        if (!drawBase && !drawGlow) {
            return;
        }
        final CommandEncoder encoder = Standard2DPipelines.encoderPool().acquire();
        boolean sealed = false;
        final CommandSegment segment;
        try {
            if (drawBase) {
                ssoptimizer$encodeBaseQuads(encoder, pipeline, baseBlend, baseTexId,
                        decals, count, alphaMult, outerAngleDeg, outerCos, outerSin, baseVisible);
            }
            if (drawGlow) {
                ssoptimizer$encodeGlowQuads(encoder, pipeline, glowTexId,
                        decals, count, alphaMult, outerAngleDeg, outerCos, outerSin, glowVisible);
            }
            segment = Standard2DPipelines.encoderPool().sealToPool(encoder);
            sealed = true;
        } finally {
            if (!sealed) {
                Standard2DPipelines.encoderPool().releaseUnused(encoder);
            }
        }
        Standard2DPipelines.submitSegment(segment);
    }

    @Unique
    private static void ssoptimizer$encodeBaseQuads(final CommandEncoder encoder,
                                                    final RenderPipeline pipeline,
                                                    final BlendMode blendMode,
                                                    final int texId,
                                                    final List<ShipDamageDecal> decals,
                                                    final int count,
                                                    final float alphaMult,
                                                    final float outerAngleDeg,
                                                    final float outerCos,
                                                    final float outerSin,
                                                    final int totalVisible) {
        int remaining = totalVisible;
        int cursor = 0;
        while (remaining > 0) {
            final int batchQuads = Math.min(remaining, MAX_QUADS_PER_DRAW);
            final int startIndex = cursor;
            final int[] nextCursor = {cursor};
            encoder.drawQuads(pipeline, blendMode, texId, batchQuads, (dst, off) -> {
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
                    ssoptimizer$writeRotatedQuad(dst, off + written * 80, qa, outerAngleDeg, outerCos, outerSin, abgr);
                    written++;
                }
                nextCursor[0] = idx;
            });
            cursor = nextCursor[0];
            remaining -= batchQuads;
        }
    }

    @Unique
    private static void ssoptimizer$encodeGlowQuads(final CommandEncoder encoder,
                                                    final RenderPipeline pipeline,
                                                    final int texId,
                                                    final List<ShipDamageDecal> decals,
                                                    final int count,
                                                    final float alphaMult,
                                                    final float outerAngleDeg,
                                                    final float outerCos,
                                                    final float outerSin,
                                                    final int totalVisible) {
        int remaining = totalVisible;
        int cursor = 0;
        while (remaining > 0) {
            final int batchQuads = Math.min(remaining, MAX_QUADS_PER_DRAW);
            final int startIndex = cursor;
            final int[] nextCursor = {cursor};
            encoder.drawQuads(pipeline, BlendMode.ADDITIVE, texId, batchQuads, (dst, off) -> {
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
                    ssoptimizer$writeRotatedQuad(dst, off + written * 80, qa, outerAngleDeg, outerCos, outerSin, abgr);
                    written++;
                }
                nextCursor[0] = idx;
            });
            cursor = nextCursor[0];
            remaining -= batchQuads;
        }
    }

    @Unique
    private static void ssoptimizer$writeRotatedQuad(final ByteBuffer dst,
                                                     final int offset,
                                                     final BatchQuadAccessor qa,
                                                     final float outerAngleDeg,
                                                     final float outerCos,
                                                     final float outerSin,
                                                     final int abgr) {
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

        ssoptimizer$writeTexturedVertex(dst, offset, ox, oy, u0, v0, abgr);
        ssoptimizer$writeTexturedVertex(dst, offset + 20, ox + vx, oy + vy, u0, v1, abgr);
        ssoptimizer$writeTexturedVertex(dst, offset + 40, ox + ux + vx, oy + uy + vy, u1, v1, abgr);
        ssoptimizer$writeTexturedVertex(dst, offset + 60, ox + ux, oy + uy, u1, v0, abgr);
    }

    @Unique
    private static void ssoptimizer$writeTexturedVertex(final ByteBuffer dst, final int offset,
                                                        final float x, final float y,
                                                        final float u, final float v,
                                                        final int abgr) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.putInt(offset + 16, abgr);
    }

    @Unique
    private static void ssoptimizer$writeSolidVertex(final ByteBuffer dst, final int offset,
                                                     final float x, final float y,
                                                     final int abgr) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putInt(offset + 8, abgr);
    }

    @Unique
    private static int ssoptimizer$resolveTextureId(final TextureObject texture) {
        if (texture == null) {
            return 0;
        }
        if (texture.getClass() == TextureObject.class) {
            return texture.getTextureId();
        }
        texture.bind();
        return BridgeSupport.currentRecordingTexture2d();
    }

    @Unique
    private static int ssoptimizer$resolveSpriteTextureId(final Sprite sprite) {
        if (sprite == null) {
            return 0;
        }
        final AtlasUvState atlas = (AtlasUvState) sprite;
        final TextureObject rawTex = atlas.ssoptimizer$rawTexture();
        if (rawTex == null) {
            return 0;
        }
        if (rawTex.getClass() == TextureObject.class) {
            return atlas.ssoptimizer$resolveSpriteTextureId();
        }
        atlas.ssoptimizer$ensureAtlasRemapped("decalHullMask");
        rawTex.bind();
        return BridgeSupport.currentRecordingTexture2d();
    }

    @Unique
    private static BlendMode ssoptimizer$resolveBlendMode(final int src, final int dst) {
        if (src == BlendFactor.SRC_ALPHA.glFactor()) {
            if (dst == BlendFactor.ONE_MINUS_SRC_ALPHA.glFactor()) {
                return BlendMode.ALPHA;
            }
            if (dst == BlendFactor.ONE.glFactor()) {
                return BlendMode.ADDITIVE;
            }
        }
        return BlendMode.of(src, dst);
    }
}

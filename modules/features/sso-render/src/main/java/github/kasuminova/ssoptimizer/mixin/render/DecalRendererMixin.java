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
import github.kasuminova.flare2d.state.BlendEquation;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvState;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMath;
import github.kasuminova.ssoptimizer.common.render.decal.DecalModernEncoder;
import github.kasuminova.ssoptimizer.common.render.decal.DecalRendererState;
import github.kasuminova.ssoptimizer.common.render.decal.ShipDamageDecalState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.List;

/**
 * 基于 Flare2D 声明式颜色掩码与模板状态实现的 DecalRenderer 批处理渲染。
 */
@Mixin(targets = GameClassNames.DECAL_RENDERER_DOTTED)
public abstract class DecalRendererMixin {

    @Shadow(remap = false)
    private Ship ship;

    @Inject(method = "render(Lcom/fs/graphics/Sprite;F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$renderModern(final Sprite hullSprite, final float alphaMult, final CallbackInfo ci) {
        final DecalRendererState state = (DecalRendererState) this;
        final List<ShipDamageDecal> decals = state.ssoptimizer$getDecals();
        final int count = decals.size();
        if (count == 0 || alphaMult <= 0.0f) {
            ci.cancel();
            return;
        }
        state.ssoptimizer$prepareForRender();

        final TextureObject baseTexture = state.ssoptimizer$getBaseTexture();
        final BlendMode baseBlend = state.ssoptimizer$getBaseBlendMode();
        final boolean offscreenRgbOnly = FrameBufferObject.renderingToFbo
                || BridgeSupport.isRecordingNonDefaultFramebufferWithAlphaMaskDisabled();

        // DecalRendererCommonMixin 已接管贴花列表，原版 spriteBatches 为空；门禁不满足时走兼容顶点流提交，不放行空批原版破坏模板或颜色掩码。
        if (BridgeSupport.resolveRecordingBlendMode(true) == null) {
            BridgeSupport.recordLegacyDecalAttribPush();
            try {
                if (offscreenRgbOnly) {
                    if (FrameBufferObject.renderingToFbo
                            && !BridgeSupport.isRecordingNonDefaultFramebufferWithAlphaMaskDisabled()) {
                        BridgeSupport.recordColorMask(true, true, true, false);
                    }
                    ssoptimizer$submitDecalsLegacy(
                            decals, count, alphaMult, hullSprite.getAngle(),
                            baseTexture, baseBlend, null, false);
                } else {
                    final float shipAngleDeg = this.ship.getFacing() - 90.0f;
                    final boolean renderGlow = !this.ship.isFighter() || this.ship.isHulk();
                    final TextureObject glowTexture = renderGlow ? state.ssoptimizer$getGlowTexture() : null;
                    final boolean useBoundsClip = this.ship.getVisualBounds() != null && this.ship.getDecalBounds() != null;
                    if (useBoundsClip) {
                        this.ship.clipToBounds(0.0f, 0.0f, true);
                        ssoptimizer$submitDecalsLegacy(
                                decals, count, alphaMult, shipAngleDeg,
                                baseTexture, baseBlend, glowTexture, renderGlow);
                        BridgeSupport.recordDisableStencilTest();
                    } else {
                        BridgeSupport.recordLegacyStencilClearSquare(this.ship.getCollisionRadius() + 25.0f);
                        BridgeSupport.recordColorMask(false, false, false, false);
                        BridgeSupport.recordStencilWriteOneBegin();
                        hullSprite.renderAtCenter(0.0f, 0.0f);
                        this.ship.renderSlotCovers(null, false, 1.0f);
                        BridgeSupport.recordStencilWriteOneEnd();
                        BridgeSupport.recordColorMask(true, true, true, true);
                        BridgeSupport.recordStencilTestEqualOne();
                        ssoptimizer$submitDecalsLegacy(
                                decals, count, alphaMult, shipAngleDeg,
                                baseTexture, baseBlend, glowTexture, renderGlow);
                        BridgeSupport.recordDisableStencilTest();
                    }
                }
            } finally {
                BridgeSupport.recordLegacyDecalAttribPop();
            }
            ci.cancel();
            return;
        }

        if (offscreenRgbOnly) {
            ssoptimizer$submitDecals(
                    Standard2DPipelines.texturedWorldRgbOnly(),
                    decals, count, alphaMult, hullSprite.getAngle(),
                    baseTexture, baseBlend, null, false);
            ci.cancel();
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
            ci.cancel();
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
        ci.cancel();
    }

    @Unique
    private static void ssoptimizer$submitHullStencilMask(final Sprite hullSprite, final float clearRadius) {
        final int hullTexId = ssoptimizer$resolveSpriteTextureId(hullSprite);
        final CommandEncoder encoder = Standard2DPipelines.encoderPool().acquire();
        boolean sealed = false;
        final CommandSegment segment;
        try {
            DecalModernEncoder.encodeStencilClearSquare(encoder, 0.0f, 0.0f, clearRadius);
            DecalModernEncoder.encodeHullSpriteStencilWriteOne(encoder, hullSprite, hullTexId,
                    0.0f, 0.0f, hullSprite.getWidth(), hullSprite.getHeight(), hullSprite.getAngle());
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
                                                 final @Nullable TextureObject baseTexture,
                                                 final BlendMode baseBlend,
                                                 final @Nullable TextureObject glowTexture,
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
                DecalModernEncoder.encodeBaseQuads(encoder, pipeline, baseBlend, baseTexId,
                        decals, count, alphaMult, 0.0f, 0.0f, outerAngleDeg, outerCos, outerSin, baseVisible);
            }
            if (drawGlow) {
                DecalModernEncoder.encodeGlowQuads(encoder, pipeline, glowTexId,
                        decals, count, alphaMult, 0.0f, 0.0f, outerAngleDeg, outerCos, outerSin, glowVisible);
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
    private static void ssoptimizer$submitDecalsLegacy(final List<ShipDamageDecal> decals,
                                                       final int count,
                                                       final float alphaMult,
                                                       final float outerAngleDeg,
                                                       final @Nullable TextureObject baseTexture,
                                                       final BlendMode baseBlend,
                                                       final @Nullable TextureObject glowTexture,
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
        final int glowTexId = glowVisible > 0 ? ssoptimizer$resolveTextureId(glowTexture) : 0;
        final boolean drawBase = baseVisible > 0 && baseTexId > 0;
        final boolean drawGlow = glowVisible > 0 && glowTexId > 0;
        if (!drawBase && !drawGlow) {
            return;
        }

        final int maxQuads = Math.max(drawBase ? baseVisible : 0, drawGlow ? glowVisible : 0);
        final FloatBuffer positions = FloatBuffer.allocate(maxQuads << 3);
        final FloatBuffer texCoords = FloatBuffer.allocate(maxQuads << 3);
        final ByteBuffer colors = ByteBuffer.allocate(maxQuads << 4);

        if (drawBase) {
            final int written = DecalModernEncoder.fillLegacyBaseQuads(
                    positions, texCoords, colors, decals, count, alphaMult, outerAngleDeg, outerCos, outerSin);
            if (written > 0) {
                Standard2DPipelines.recordLegacyTextureBlend(true, true, null, null, BlendEquation.INHERIT);
                BridgeSupport.recordBindTexture2d(baseTexId);
                BridgeSupport.recordLegacyBlendFunc(baseBlend.srcRgb(), baseBlend.dstRgb());
                BridgeSupport.recordLegacyTexturedQuads(positions, texCoords, colors, written);
            }
        }
        if (drawGlow) {
            final int written = DecalModernEncoder.fillLegacyGlowQuads(
                    positions, texCoords, colors, decals, count, alphaMult, outerAngleDeg, outerCos, outerSin);
            if (written > 0) {
                Standard2DPipelines.recordLegacyTextureBlend(true, true, null, null, BlendEquation.INHERIT);
                BridgeSupport.recordBindTexture2d(glowTexId);
                BridgeSupport.recordLegacyBlendFunc(BlendFactor.SRC_ALPHA.glFactor(), BlendFactor.ONE.glFactor());
                BridgeSupport.recordLegacyTexturedQuads(positions, texCoords, colors, written);
            }
        }
    }

    @Unique
    private static int ssoptimizer$resolveTextureId(final @Nullable TextureObject texture) {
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
    private static int ssoptimizer$resolveSpriteTextureId(final @Nullable Sprite sprite) {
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

}

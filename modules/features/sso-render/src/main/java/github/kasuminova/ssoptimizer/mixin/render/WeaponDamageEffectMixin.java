package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.Sprite;
import com.fs.starfarer.combat.entities.ship.WeaponDamageEffect;
import com.fs.starfarer.renderers.damage.DamageDecal;
import github.kasuminova.flare2d.bridge.opengl.sprite.SpriteBatchBridge;
import github.kasuminova.flare2d.bridge.opengl.sprite.SpriteStreamEmitter;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.ssoptimizer.common.render.decal.DamageDecalState;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMath;
import github.kasuminova.ssoptimizer.common.render.list.RetainedListManager;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameClassNames.WEAPON_DAMAGE_EFFECT_DOTTED)
public abstract class WeaponDamageEffectMixin {

    @Unique
    private static final DamageDecal[] EMPTY_DECALS = new DamageDecal[0];

    @Shadow(remap = false)
    private DamageDecal[] decals;

    @Shadow(remap = false)
    private float decalSize;

    @Inject(method = "beginDamageRender(FFF)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$skipBeginDamageDuringListCapture(final float x, final float y, final float alphaMult, final CallbackInfo ci) {
        if (RetainedListManager.isRecordingList()) {
            ci.cancel();
        }
    }

    @Inject(method = "renderDamageDecals(FFFF)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$skipRenderDecalsDuringListCapture(final float facing, final float x, final float y, final float alphaMult,
                                                               final CallbackInfo ci) {
        if (RetainedListManager.isRecordingList()) {
            ci.cancel();
        }
    }

    /**
     * 拦截 renderDamageDecals 循环条件处对 decals 的读取：先集中流式提交全部 baseSprite，
     * 再仅对活跃辉光贴花流式提交 glowSprite，最后返回空数组跳过原版交替切换 BlendFunc 的循环。
     */
    @Redirect(
            method = "renderDamageDecals(FFFF)V",
            at = @At(
                    value = "FIELD",
                    target = "Lcom/fs/starfarer/combat/entities/ship/WeaponDamageEffect;decals:[Lcom/fs/starfarer/renderers/damage/DamageDecal;",
                    opcode = Opcodes.GETFIELD,
                    ordinal = 1
            ),
            remap = false
    )
    private DamageDecal[] ssoptimizer$renderDecalsBatched(final WeaponDamageEffect instance,
                                                          final float facing, final float x, final float y, final float alphaMult) {
        final DamageDecal[] arr = this.decals;
        final int len = arr.length;
        if (len == 0) {
            return EMPTY_DECALS;
        }
        final float stepX = this.decalSize / 3.0f;
        final float stepY = this.decalSize * 1.75f;
        final RecordingContext batchCtx = SpriteBatchBridge.tryBeginBatch();

        float xOff = -stepX;
        float yOff = 0.0f;
        int activeGlowMask = 0;
        boolean hasOverflowActiveGlow = false;
        int lastBaseTexId = SpriteStreamEmitter.UNTRACKED_TEX_ID;
        for (int i = 0; i < len; i++) {
            final DamageDecalState state = (DamageDecalState) arr[i];
            final Sprite base = state.ssoptimizer$getBaseSprite();
            if (base != null) {
                final float baseAlpha = state.ssoptimizer$getInverseAlpha() * DecalMath.INV_255 * alphaMult * 0.75f;
                if (batchCtx == null) {
                    base.setAlphaMult(baseAlpha);
                    base.setBlendFunc(BlendFactor.SRC_ALPHA.glFactor(), BlendFactor.ONE_MINUS_SRC_ALPHA.glFactor());
                    base.renderAtCenter(xOff, yOff);
                    lastBaseTexId = SpriteStreamEmitter.UNTRACKED_TEX_ID;
                } else {
                    lastBaseTexId = ((SpriteStreamEmitter) base).ssoptimizer$emitCenterWithAlpha(
                            batchCtx, baseAlpha,
                            BlendFactor.SRC_ALPHA.glFactor(), BlendFactor.ONE_MINUS_SRC_ALPHA.glFactor(),
                            xOff, yOff, lastBaseTexId);
                }
            }

            final int glowLevel = state.ssoptimizer$computeGlowLevel(alphaMult);
            if (glowLevel > 0) {
                if (i < 32) {
                    activeGlowMask |= (1 << i);
                } else {
                    hasOverflowActiveGlow = true;
                }
            }

            if ((i & 1) == 0) {
                xOff += stepX;
                yOff = 0.0f;
            } else {
                yOff += stepY;
            }
        }

        if (activeGlowMask != 0 || hasOverflowActiveGlow) {
            xOff = -stepX;
            yOff = 0.0f;
            int lastGlowTexId = SpriteStreamEmitter.UNTRACKED_TEX_ID;
            for (int i = 0; i < len; i++) {
                final boolean active = i < 32
                        ? (activeGlowMask & (1 << i)) != 0
                        : ((DamageDecalState) arr[i]).ssoptimizer$computeGlowLevel(alphaMult) > 0;
                if (active) {
                    final DamageDecalState state = (DamageDecalState) arr[i];
                    final int glowLevel = state.ssoptimizer$computeGlowLevel(alphaMult);
                    if (glowLevel > 0) {
                        final Sprite glow = state.ssoptimizer$getGlowSprite();
                        if (glow != null) {
                            if (batchCtx == null) {
                                glow.setColor(DecalMath.glowColor(glowLevel));
                                glow.setBlendFunc(BlendFactor.SRC_ALPHA.glFactor(), BlendFactor.ONE.glFactor());
                                glow.renderAtCenter(xOff, yOff);
                                lastGlowTexId = SpriteStreamEmitter.UNTRACKED_TEX_ID;
                            } else {
                                lastGlowTexId = ((SpriteStreamEmitter) glow).ssoptimizer$emitCenterWithGlow(
                                        batchCtx, glowLevel,
                                        BlendFactor.SRC_ALPHA.glFactor(), BlendFactor.ONE.glFactor(),
                                        xOff, yOff, lastGlowTexId);
                            }
                        }
                    }
                }
                if ((i & 1) == 0) {
                    xOff += stepX;
                    yOff = 0.0f;
                } else {
                    yOff += stepY;
                }
            }
        }

        return EMPTY_DECALS;
    }

}

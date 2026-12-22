package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.Sprite;
import com.fs.starfarer.combat.entities.ship.WeaponDamageEffect;
import com.fs.starfarer.renderers.damage.DamageDecal;
import github.kasuminova.ssoptimizer.common.render.decal.DamageDecalState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(targets = GameClassNames.WEAPON_DAMAGE_EFFECT_DOTTED)
public abstract class WeaponDamageEffectMixin {
    @Unique
    private static final DamageDecal[] EMPTY_DECALS = new DamageDecal[0];

    @Shadow(remap = false)
    private DamageDecal[] decals;

    @Shadow(remap = false)
    private float decalSize;

    /**
     * 拦截 renderDamageDecals 循环条件处对 decals 的读取：先集中绘制全部 baseSprite，
     * 再仅对活跃辉光贴花绘制 glowSprite，最后返回空数组跳过原版交替切换 BlendFunc 的循环。
     */
    @Redirect(
            method = "renderDamageDecals(FFFF)V",
            at = @At(
                    value = "FIELD",
                    target = "Lcom/fs/starfarer/combat/entities/ship/WeaponDamageEffect;decals:[Lcom/fs/starfarer/renderers/damage/DamageDecal;",
                    opcode = Opcodes.GETFIELD,
                    ordinal = 1),
            remap = false)
    private DamageDecal[] ssoptimizer$renderDecalsBatched(
            final WeaponDamageEffect instance,
            final float facing, final float x, final float y, final float alphaMult) {
        final DamageDecal[] arr = this.decals;
        final int len = arr.length;
        if (len == 0) {
            return EMPTY_DECALS;
        }
        final float stepX = this.decalSize / 3.0f;
        final float stepY = this.decalSize * 1.75f;

        float xOff = -stepX;
        float yOff = 0.0f;
        int activeGlowMask = 0;
        boolean hasOverflowActiveGlow = false;
        for (int i = 0; i < len; i++) {
            final DamageDecal decal = arr[i];
            final Sprite base = decal.getBaseSprite(alphaMult);
            base.setAlphaMult(base.getAlphaMult() * 0.75f);
            base.setBlendFunc(770, 771);
            base.renderAtCenter(xOff, yOff);

            final int glowLevel = ((DamageDecalState) decal).ssoptimizer$computeGlowLevel(alphaMult);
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
            for (int i = 0; i < len; i++) {
                final boolean active = i < 32
                        ? (activeGlowMask & (1 << i)) != 0
                        : ((DamageDecalState) arr[i]).ssoptimizer$computeGlowLevel(alphaMult) > 0;
                if (active) {
                    final DamageDecalState state = (DamageDecalState) arr[i];
                    final int glowLevel = state.ssoptimizer$computeGlowLevel(alphaMult);
                    if (glowLevel > 0) {
                        final Sprite glow = state.ssoptimizer$prepareGlowSprite(glowLevel);
                        glow.setBlendFunc(770, 1);
                        glow.renderAtCenter(xOff, yOff);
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

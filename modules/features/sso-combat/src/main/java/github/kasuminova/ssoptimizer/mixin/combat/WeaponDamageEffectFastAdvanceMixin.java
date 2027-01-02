package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.graphics.util.Fader;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.ArmorGrid;
import com.fs.starfarer.combat.entities.ship.ComponentHealthTracker;
import com.fs.starfarer.combat.systems.Weapon;
import com.fs.starfarer.renderers.fx.HitGlowEmitter;
import com.fs.util.IntPair;
import github.kasuminova.ssoptimizer.common.runtime.WeaponDamageEffectGlowState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 对满血满甲且无活跃贴花、闪光或烟雾发射器的武器走 O(1) 快退路径；
 * 仅跳过 {@code WeaponDamageEffect.advance}，不影响武器本体的 {@code EveryFrameWeaponEffect} 推进。
 */
@Mixin(targets = GameClassNames.WEAPON_DAMAGE_EFFECT_DOTTED, remap = false)
public abstract class WeaponDamageEffectFastAdvanceMixin implements WeaponDamageEffectGlowState {

    @Shadow
    private ArmorGrid armorGrid;

    @Shadow
    private IntPair cell;

    @Shadow
    private ComponentHealthTracker healthTracker;

    @Shadow
    private Fader fader;

    @Shadow
    private Weapon weapon;

    @Shadow
    private Ship ship;

    @Shadow
    private HitGlowEmitter hitGlowEmitter;

    @Shadow
    private boolean constantAlpha;

    @Shadow
    private float decalAlpha;

    @Shadow
    private float lastArmorFraction;

    @Shadow
    private float timeAccumulator;

    @Shadow
    private boolean forceShowDamage;

    /**
     * DamageStage 为私有内部类，通过拦截两处 PUTFIELD 精准追踪 glowEffect 是否活跃。
     */
    @Unique
    private boolean ssoptimizer$glowActive;

    @Override
    public boolean ssoptimizer$isGlowActive() {
        return this.ssoptimizer$glowActive;
    }

    @Inject(method = "advance(FF)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$fastAdvancePristineWeapon(final float amount, final float facing, final CallbackInfo ci) {
        if (this.constantAlpha
                || this.forceShowDamage
                || this.decalAlpha < 1.0f
                || this.lastArmorFraction < 1.0f
                || this.ssoptimizer$glowActive
                || this.hitGlowEmitter != null
                || this.healthTracker == null
                || this.armorGrid == null
                || this.cell == null
                || (this.ship != null && this.ship.isHulk())) {
            return;
        }
        if (!this.healthTracker.isFullHealth()) {
            return;
        }
        if (this.weapon != null && this.weapon.isDisabled()) {
            return;
        }
        if (this.fader != null && this.fader.getBrightness() > 0.0f) {
            return;
        }
        if (this.armorGrid.getArmorFraction(this.cell.x, this.cell.y) < 1.0f) {
            return;
        }
        this.timeAccumulator = 0.0f;
        ci.cancel();
    }

    @Inject(
            method = "advance(FF)V",
            at = @At(
                    value = "FIELD",
                    target = "Lcom/fs/starfarer/combat/entities/ship/WeaponDamageEffect;glowEffect:Lcom/fs/starfarer/combat/entities/ship/WeaponDamageEffect$DamageStage;",
                    opcode = Opcodes.PUTFIELD,
                    ordinal = 0
            )
    )
    private void ssoptimizer$markGlowStarted(final float amount, final float facing, final CallbackInfo ci) {
        this.ssoptimizer$glowActive = true;
    }

    @Inject(
            method = "advance(FF)V",
            at = @At(
                    value = "FIELD",
                    target = "Lcom/fs/starfarer/combat/entities/ship/WeaponDamageEffect;glowEffect:Lcom/fs/starfarer/combat/entities/ship/WeaponDamageEffect$DamageStage;",
                    opcode = Opcodes.PUTFIELD,
                    ordinal = 1
            )
    )
    private void ssoptimizer$markGlowCleared(final float amount, final float facing, final CallbackInfo ci) {
        this.ssoptimizer$glowActive = false;
    }

}

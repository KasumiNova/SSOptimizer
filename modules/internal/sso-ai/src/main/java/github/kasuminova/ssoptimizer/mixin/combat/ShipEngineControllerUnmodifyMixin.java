package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.api.combat.MutableStat;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 跳过 {@code ShipEngineController.computeEffectiveStats(boolean)} 中对未施加来源的重复 {@code unmodify} 调用。
 * 默认按保守态（未确认干净）执行一次清除后置位，反序列化后同样自动回到保守态。
 */
@Mixin(targets = GameClassNames.SHIP_ENGINE_CONTROLLER_DOTTED, remap = false)
public abstract class ShipEngineControllerUnmodifyMixin {

    @Unique
    private static final String SSOPTIMIZER$ZERO_FLUX_BOOST_KEY = "zero_flux_boost";

    @Unique
    private static final String SSOPTIMIZER$ENGINE_DAMAGE_KEY = "engine_damage_penalty";

    @Shadow
    private boolean zeroFluxBoostApplied;

    @Unique
    private transient boolean ssoptimizer$zeroFluxBoostClean;

    @Unique
    private transient boolean ssoptimizer$engineDamageClean;

    @Unique
    private transient boolean ssoptimizer$clearedZeroFluxThisCall;

    @Unique
    private transient boolean ssoptimizer$clearedEngineDamageThisCall;

    @Inject(method = "computeEffectiveStats(Z)V", at = @At("HEAD"))
    private void ssoptimizer$beginComputeEffectiveStats(final boolean showFloaty, final CallbackInfo ci) {
        this.ssoptimizer$clearedZeroFluxThisCall = false;
        this.ssoptimizer$clearedEngineDamageThisCall = false;
    }

    @Redirect(
            method = "computeEffectiveStats(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/api/combat/MutableStat;modifyFlat(Ljava/lang/String;F)V"
            )
    )
    private void ssoptimizer$trackModifyFlat(final MutableStat stat, final String source, final float value) {
        if (SSOPTIMIZER$ZERO_FLUX_BOOST_KEY.equals(source)) {
            this.ssoptimizer$zeroFluxBoostClean = false;
        }
        stat.modifyFlat(source, value);
    }

    @Redirect(
            method = "computeEffectiveStats(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/api/combat/MutableStat;modifyMult(Ljava/lang/String;F)V"
            )
    )
    private void ssoptimizer$trackModifyMult(final MutableStat stat, final String source, final float value) {
        if (SSOPTIMIZER$ENGINE_DAMAGE_KEY.equals(source)) {
            this.ssoptimizer$engineDamageClean = false;
        }
        stat.modifyMult(source, value);
    }

    @Redirect(
            method = "computeEffectiveStats(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/api/combat/MutableStat;unmodify(Ljava/lang/String;)V"
            )
    )
    private void ssoptimizer$skipRedundantUnmodify(final MutableStat stat, final String source) {
        if (SSOPTIMIZER$ZERO_FLUX_BOOST_KEY.equals(source)) {
            if (this.ssoptimizer$zeroFluxBoostClean && !this.zeroFluxBoostApplied) {
                return;
            }
            stat.unmodify(source);
            this.ssoptimizer$clearedZeroFluxThisCall = true;
            return;
        }
        if (SSOPTIMIZER$ENGINE_DAMAGE_KEY.equals(source)) {
            if (this.ssoptimizer$engineDamageClean) {
                return;
            }
            stat.unmodify(source);
            this.ssoptimizer$clearedEngineDamageThisCall = true;
            return;
        }
        stat.unmodify(source);
    }

    @Inject(method = "computeEffectiveStats(Z)V", at = @At("RETURN"))
    private void ssoptimizer$finishComputeEffectiveStats(final boolean showFloaty, final CallbackInfo ci) {
        if (this.ssoptimizer$clearedZeroFluxThisCall) {
            this.ssoptimizer$zeroFluxBoostClean = true;
            this.ssoptimizer$clearedZeroFluxThisCall = false;
        }
        if (this.ssoptimizer$clearedEngineDamageThisCall) {
            this.ssoptimizer$engineDamageClean = true;
            this.ssoptimizer$clearedEngineDamageThisCall = false;
        }
    }
}

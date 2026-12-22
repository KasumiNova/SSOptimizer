package github.kasuminova.ssoptimizer.mixin.combat;

import github.kasuminova.ssoptimizer.common.combat.ai.AiPhaseCacheEpoch;
import github.kasuminova.ssoptimizer.common.combat.ai.ShipFacingTrigCache;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 在 {@code Ship} 实例上缓存当前朝向的 {@code cos/sin} 值，并在只读 AI 窗口内缓存 {@code isNonCombat(boolean)}。
 */
@Mixin(targets = GameClassNames.SHIP_DOTTED, remap = false)
public abstract class ShipOptMixin implements ShipFacingTrigCache {
    @Unique
    private volatile float ssoptimizer$cachedTrigFacing = Float.NaN;

    @Unique
    private float ssoptimizer$cachedFacingCos;

    @Unique
    private float ssoptimizer$cachedFacingSin;

    @Unique
    private boolean ssoptimizer$nonCombatTrue;

    @Unique
    private volatile long ssoptimizer$nonCombatTrueEpoch;

    @Unique
    private boolean ssoptimizer$nonCombatFalse;

    @Unique
    private volatile long ssoptimizer$nonCombatFalseEpoch;

    @Unique
    private void ssoptimizer$ensureFacingTrig(final float facing) {
        if (this.ssoptimizer$cachedTrigFacing == facing) {
            return;
        }
        final double rad = Math.toRadians(facing);
        final float cos = (float) Math.cos(rad);
        final float sin = (float) Math.sin(rad);
        this.ssoptimizer$cachedFacingCos = cos;
        this.ssoptimizer$cachedFacingSin = sin;
        // 先写 cos/sin 再 volatile 写 facing，保证多线程并发读同一朝向时的可见性。
        this.ssoptimizer$cachedTrigFacing = facing;
    }

    @Override
    public float ssoptimizer$getFacingCos(final float facing) {
        ssoptimizer$ensureFacingTrig(facing);
        return this.ssoptimizer$cachedFacingCos;
    }

    @Override
    public float ssoptimizer$getFacingSin(final float facing) {
        ssoptimizer$ensureFacingTrig(facing);
        return this.ssoptimizer$cachedFacingSin;
    }

    @Inject(method = "isNonCombat(Z)Z", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$getCachedNonCombat(final boolean aggressiveCountsAsCombat,
                                                final CallbackInfoReturnable<Boolean> cir) {
        final long epoch = AiPhaseCacheEpoch.currentEpochIfActive();
        if (epoch == 0L) {
            return;
        }
        if (aggressiveCountsAsCombat) {
            if (this.ssoptimizer$nonCombatTrueEpoch == epoch) {
                cir.setReturnValue(this.ssoptimizer$nonCombatTrue);
            }
        } else if (this.ssoptimizer$nonCombatFalseEpoch == epoch) {
            cir.setReturnValue(this.ssoptimizer$nonCombatFalse);
        }
    }

    @Inject(method = "isNonCombat(Z)Z", at = @At("RETURN"))
    private void ssoptimizer$storeCachedNonCombat(final boolean aggressiveCountsAsCombat,
                                                  final CallbackInfoReturnable<Boolean> cir) {
        final long epoch = AiPhaseCacheEpoch.currentEpochIfActive();
        if (epoch == 0L) {
            return;
        }
        if (aggressiveCountsAsCombat) {
            this.ssoptimizer$nonCombatTrue = cir.getReturnValueZ();
            this.ssoptimizer$nonCombatTrueEpoch = epoch;
        } else {
            this.ssoptimizer$nonCombatFalse = cir.getReturnValueZ();
            this.ssoptimizer$nonCombatFalseEpoch = epoch;
        }
    }
}

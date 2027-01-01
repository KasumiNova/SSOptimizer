package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import github.kasuminova.ssoptimizer.common.combat.HullVariantCombatModsBridge;
import github.kasuminova.ssoptimizer.common.combat.ReusableFastHashSet;
import github.kasuminova.ssoptimizer.common.combat.ai.AiPhaseCacheEpoch;
import github.kasuminova.ssoptimizer.common.combat.ai.ShipFacingTrigCache;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashSet;
import java.util.List;

/**
 * {@code Ship} 实例级热路径优化：缓存朝向 {@code cos/sin} 与只读 AI 窗口 {@code isNonCombat(boolean)}，
 * 并复用 {@code advance(float)} 局部去重集合、缓存活跃战斗船插列表以消除每帧每船分配。
 */
@Mixin(targets = GameClassNames.SHIP_DOTTED, remap = false)
public abstract class ShipOptMixin implements ShipFacingTrigCache {
    @Unique
    private static final int ssoptimizer$MAX_RETAINED_CMD_SET_CAPACITY = 32;
    @Unique
    private static final int ssoptimizer$MAX_RETAINED_WEAPON_SET_CAPACITY = 64;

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
    private transient ReusableFastHashSet ssoptimizer$cmdSeenSet;
    @Unique
    private transient ReusableFastHashSet ssoptimizer$groupedWeaponsSet;
    @Unique
    private transient boolean ssoptimizer$cmdSetInUse;
    @Unique
    private transient boolean ssoptimizer$weaponSetInUse;
    @Unique
    private transient int ssoptimizer$advanceDepth;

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

    @Inject(method = "advance(F)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$enterAdvanceScratchScope(final CallbackInfo ci) {
        this.ssoptimizer$advanceDepth++;
    }

    @Redirect(
            method = "advance(F)V",
            at = @At(value = "NEW", target = "()Ljava/util/HashSet;", ordinal = 0),
            remap = false)
    private HashSet<Object> ssoptimizer$reuseCommandSeenSet() {
        if (this.ssoptimizer$advanceDepth != 1 || this.ssoptimizer$cmdSetInUse) {
            return new HashSet<>();
        }
        ReusableFastHashSet set = this.ssoptimizer$cmdSeenSet;
        if (set == null) {
            set = new ReusableFastHashSet(8);
            this.ssoptimizer$cmdSeenSet = set;
        } else {
            set.clear();
        }
        this.ssoptimizer$cmdSetInUse = true;
        return set;
    }

    @Redirect(
            method = "advance(F)V",
            at = @At(value = "NEW", target = "()Ljava/util/HashSet;", ordinal = 1),
            remap = false)
    private HashSet<Object> ssoptimizer$reuseGroupedWeaponsSet() {
        if (this.ssoptimizer$advanceDepth != 1 || this.ssoptimizer$weaponSetInUse) {
            return new HashSet<>();
        }
        ReusableFastHashSet set = this.ssoptimizer$groupedWeaponsSet;
        if (set == null) {
            set = new ReusableFastHashSet(16);
            this.ssoptimizer$groupedWeaponsSet = set;
        } else {
            set.clear();
        }
        this.ssoptimizer$weaponSetInUse = true;
        return set;
    }

    @Redirect(
            method = "advance(F)V",
            at = @At(value = "INVOKE", target = GameMixinSignatures.HullVariantSpec.GET_ALL_MODS_TARGET),
            remap = false)
    private List<HullModSpec> ssoptimizer$getActiveCombatHullMods(final HullVariantSpec variant) {
        if (variant instanceof HullVariantCombatModsBridge bridge) {
            return bridge.ssoptimizer$getCombatAdvanceMods();
        }
        return variant.getAllMods();
    }

    @Inject(method = "advance(F)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$releaseAdvanceScratchSets(final CallbackInfo ci) {
        if (this.ssoptimizer$advanceDepth > 0) {
            this.ssoptimizer$advanceDepth--;
        }
        if (this.ssoptimizer$advanceDepth != 0) {
            return;
        }
        if (this.ssoptimizer$cmdSetInUse) {
            this.ssoptimizer$cmdSetInUse = false;
            if (this.ssoptimizer$cmdSeenSet != null) {
                this.ssoptimizer$cmdSeenSet.clearAndTrim(ssoptimizer$MAX_RETAINED_CMD_SET_CAPACITY);
            }
        }
        if (this.ssoptimizer$weaponSetInUse) {
            this.ssoptimizer$weaponSetInUse = false;
            if (this.ssoptimizer$groupedWeaponsSet != null) {
                this.ssoptimizer$groupedWeaponsSet.clearAndTrim(ssoptimizer$MAX_RETAINED_WEAPON_SET_CAPACITY);
            }
        }
    }
}

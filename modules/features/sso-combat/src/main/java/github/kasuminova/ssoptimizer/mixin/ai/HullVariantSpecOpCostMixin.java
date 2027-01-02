package github.kasuminova.ssoptimizer.mixin.ai;

import com.fs.starfarer.combat.entities.ship.ShipStats;
import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.ShipHullSpec;
import github.kasuminova.ssoptimizer.common.combat.ai.HullVariantOpCostState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 串行化船体变体 OP 开销属性的懒初始化，保护工作线程共享的两个非 volatile 字段；
 * 同时隔离船插回调内的重入修改，防止 {@code hasOpAffectingMods} 被中途置空引发拆箱 NPE，
 * 并记录非常规重入修改的完整调用栈用于定位异常模组逻辑。
 */
@Mixin(targets = GameClassNames.HULL_VARIANT_SPEC_DOTTED)
public abstract class HullVariantSpecOpCostMixin {

    @Shadow(remap = false)
    private @Nullable ShipStats statsForOpCosts;

    @Shadow(remap = false)
    private @Nullable Boolean hasOpAffectingMods;

    @Shadow(remap = false)
    private @Nullable ShipHullSpec hullSpec;

    @Shadow(remap = false)
    public abstract @Nullable Collection<String> getHullMods();

    @Unique
    private transient volatile @Nullable HullVariantOpCostState ssoptimizer$opCostState;

    @Overwrite(remap = false)
    private synchronized void updateStatsForOpCosts() {
        if (this.hasOpAffectingMods != null) {
            return;
        }
        final HullVariantSpec self = (HullVariantSpec) (Object) this;
        HullVariantOpCostState state = this.ssoptimizer$opCostState;
        if (state == null || state.owner != self) {
            state = new HullVariantOpCostState(self);
            this.ssoptimizer$opCostState = state;
        }
        final boolean outerEntry = state.updatingOpCostsDepth == 0;
        state.updatingOpCostsDepth++;
        if (outerEntry) {
            state.updatingOpCostsThread = Thread.currentThread();
        }
        try {
            // 跨线程并发修改时最多重算一次，避免旧快照覆盖新修改或陷入无限循环。
            for (int attempt = 0; attempt < 2; attempt++) {
                final int startEpoch = state.mutationEpoch;
                final ShipStats localStats = ShipStats.create(self);
                this.statsForOpCosts = localStats;
                this.hasOpAffectingMods = Boolean.FALSE;

                final Collection<String> rawMods = this.getHullMods();
                final List<String> modSnapshot = (rawMods == null || rawMods.isEmpty())
                        ? List.of()
                        : new ArrayList<>(rawMods);

                boolean foundOpAffecting = false;
                boolean completed = false;
                boolean sameThreadMutated = false;
                try {
                    for (final String modId : modSnapshot) {
                        final ShipHullSpec currentHull = this.hullSpec;
                        if (currentHull == null) {
                            break;
                        }
                        final HullModSpec spec = SpecStore.getSpec(HullModSpec.class, modId);
                        if (spec == null || spec.getEffect() == null) {
                            continue;
                        }
                        if (spec.getEffect().affectsOPCosts()) {
                            foundOpAffecting = true;
                            this.hasOpAffectingMods = Boolean.TRUE;
                            final String prevModId = state.activeOpCostModId;
                            final String prevModClass = state.activeOpCostModClass;
                            final boolean prevCaught = state.reentrantMutationCaught;
                            state.reentrantMutationCaught = false;
                            state.activeOpCostModId = spec.getId();
                            state.activeOpCostModClass = spec.getEffect().getClass().getName();
                            try {
                                spec.getEffect().applyEffectsBeforeShipCreation(
                                        currentHull.getHullSize(), localStats, spec.getId());
                            } finally {
                                final boolean mutated = this.hasOpAffectingMods == null || this.statsForOpCosts != localStats;
                                if (mutated) {
                                    sameThreadMutated = true;
                                    if (!state.reentrantMutationCaught) {
                                        HullVariantOpCostState.logAbnormalMutation(
                                                self, "callbackReturn", true,
                                                spec.getId(), spec.getEffect().getClass().getName());
                                    }
                                    this.statsForOpCosts = localStats;
                                    this.hasOpAffectingMods = Boolean.TRUE;
                                }
                                state.activeOpCostModId = prevModId;
                                state.activeOpCostModClass = prevModClass;
                                state.reentrantMutationCaught = prevCaught || mutated;
                            }
                        }
                    }
                    completed = true;
                } finally {
                    if (completed) {
                        this.hasOpAffectingMods = foundOpAffecting ? Boolean.TRUE : Boolean.FALSE;
                        this.statsForOpCosts = foundOpAffecting ? localStats : null;
                    } else {
                        this.hasOpAffectingMods = null;
                        this.statsForOpCosts = null;
                    }
                }
                if (state.mutationEpoch == startEpoch || sameThreadMutated) {
                    break;
                }
            }
        } finally {
            state.updatingOpCostsDepth--;
            if (state.updatingOpCostsDepth == 0) {
                state.updatingOpCostsThread = null;
            }
        }
    }

    @Inject(
            method = {
                    "addMod(Ljava/lang/String;)V",
                    "removeMod(Ljava/lang/String;)V",
                    "clearHullMods()V",
                    "addPermaMod(Ljava/lang/String;)V",
                    "addPermaMod(Ljava/lang/String;Z)V",
                    "removePermaMod(Ljava/lang/String;)V",
                    "clearPermaMods()V",
                    "setHullSpec(Lcom/fs/starfarer/loading/specs/ShipHullSpec;)V"
            },
            at = @At("HEAD"),
            remap = false
    )
    private void ssoptimizer$detectReentrantMutationDuringOpCostUpdate(final CallbackInfo ci) {
        final HullVariantOpCostState state = this.ssoptimizer$opCostState;
        if (state == null || state.owner != (Object) this) {
            return;
        }
        final Thread updatingThread = state.updatingOpCostsThread;
        if (updatingThread == null) {
            return;
        }
        state.mutationEpoch++;
        state.reentrantMutationCaught = true;
        HullVariantOpCostState.logAbnormalMutation(
                (HullVariantSpec) (Object) this,
                "variantMutation",
                Thread.currentThread() == updatingThread,
                state.activeOpCostModId,
                state.activeOpCostModClass);
    }

}

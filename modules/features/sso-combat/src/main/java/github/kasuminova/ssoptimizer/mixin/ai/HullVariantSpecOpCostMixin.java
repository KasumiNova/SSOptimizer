package github.kasuminova.ssoptimizer.mixin.ai;

import com.fs.starfarer.combat.entities.ship.ShipStats;
import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.ShipHullSpec;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.apache.log4j.Logger;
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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 串行化船体变体 OP 开销属性的懒初始化，保护工作线程共享的两个非 volatile 字段；
 * 同时隔离船插回调内的重入修改，防止 {@code hasOpAffectingMods} 被中途置空引发拆箱 NPE，
 * 并记录非常规重入修改的完整调用栈用于定位异常模组逻辑。
 */
@Mixin(targets = GameClassNames.HULL_VARIANT_SPEC_DOTTED)
public abstract class HullVariantSpecOpCostMixin {
    @Unique
    private static final Logger ssoptimizer$LOGGER = Logger.getLogger(HullVariantSpecOpCostMixin.class);

    @Unique
    private static final Set<String> ssoptimizer$LOGGED_MUTATIONS = ConcurrentHashMap.newKeySet();

    @Shadow(remap = false)
    private ShipStats statsForOpCosts;

    @Shadow(remap = false)
    private Boolean hasOpAffectingMods;

    @Shadow(remap = false)
    private ShipHullSpec hullSpec;

    @Shadow(remap = false)
    public abstract Collection<String> getHullMods();

    @Unique
    private transient volatile Thread ssoptimizer$updatingOpCostsThread;

    @Unique
    private transient int ssoptimizer$updatingOpCostsDepth;

    @Unique
    private transient volatile int ssoptimizer$mutationEpoch;

    @Unique
    private transient volatile boolean ssoptimizer$reentrantMutationCaught;

    @Unique
    private transient volatile String ssoptimizer$activeOpCostModId;

    @Unique
    private transient volatile String ssoptimizer$activeOpCostModClass;

    @Overwrite(remap = false)
    private synchronized void updateStatsForOpCosts() {
        if (this.hasOpAffectingMods != null) {
            return;
        }
        final HullVariantSpec self = (HullVariantSpec) (Object) this;
        final boolean outerEntry = this.ssoptimizer$updatingOpCostsDepth == 0;
        this.ssoptimizer$updatingOpCostsDepth++;
        if (outerEntry) {
            this.ssoptimizer$updatingOpCostsThread = Thread.currentThread();
        }
        try {
            // 跨线程并发修改时最多重算一次，避免旧快照覆盖新修改或陷入无限循环。
            for (int attempt = 0; attempt < 2; attempt++) {
                final int startEpoch = this.ssoptimizer$mutationEpoch;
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
                            final String prevModId = this.ssoptimizer$activeOpCostModId;
                            final String prevModClass = this.ssoptimizer$activeOpCostModClass;
                            final boolean prevCaught = this.ssoptimizer$reentrantMutationCaught;
                            this.ssoptimizer$reentrantMutationCaught = false;
                            this.ssoptimizer$activeOpCostModId = spec.getId();
                            this.ssoptimizer$activeOpCostModClass = spec.getEffect().getClass().getName();
                            try {
                                spec.getEffect().applyEffectsBeforeShipCreation(
                                        currentHull.getHullSize(), localStats, spec.getId());
                            } finally {
                                final boolean mutated = this.hasOpAffectingMods == null || this.statsForOpCosts != localStats;
                                if (mutated) {
                                    sameThreadMutated = true;
                                    if (!this.ssoptimizer$reentrantMutationCaught) {
                                        ssoptimizer$logAbnormalOpCostMutation(
                                                self, "callbackReturn", true,
                                                spec.getId(), spec.getEffect().getClass().getName());
                                    }
                                    this.statsForOpCosts = localStats;
                                    this.hasOpAffectingMods = Boolean.TRUE;
                                }
                                this.ssoptimizer$activeOpCostModId = prevModId;
                                this.ssoptimizer$activeOpCostModClass = prevModClass;
                                this.ssoptimizer$reentrantMutationCaught = prevCaught || mutated;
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
                if (this.ssoptimizer$mutationEpoch == startEpoch || sameThreadMutated) {
                    break;
                }
            }
        } finally {
            this.ssoptimizer$updatingOpCostsDepth--;
            if (this.ssoptimizer$updatingOpCostsDepth == 0) {
                this.ssoptimizer$updatingOpCostsThread = null;
            }
        }
    }

    @Inject(method = {
            "addMod(Ljava/lang/String;)V",
            "removeMod(Ljava/lang/String;)V",
            "clearHullMods()V",
            "addPermaMod(Ljava/lang/String;)V",
            "addPermaMod(Ljava/lang/String;Z)V",
            "removePermaMod(Ljava/lang/String;)V",
            "clearPermaMods()V",
            "setHullSpec(Lcom/fs/starfarer/loading/specs/ShipHullSpec;)V"
    }, at = @At("HEAD"), remap = false)
    private void ssoptimizer$detectReentrantMutationDuringOpCostUpdate(final CallbackInfo ci) {
        final Thread updatingThread = this.ssoptimizer$updatingOpCostsThread;
        if (updatingThread == null) {
            return;
        }
        this.ssoptimizer$mutationEpoch++;
        this.ssoptimizer$reentrantMutationCaught = true;
        ssoptimizer$logAbnormalOpCostMutation(
                (HullVariantSpec) (Object) this,
                "variantMutation",
                Thread.currentThread() == updatingThread,
                this.ssoptimizer$activeOpCostModId,
                this.ssoptimizer$activeOpCostModClass);
    }

    @Unique
    private static void ssoptimizer$logAbnormalOpCostMutation(final HullVariantSpec variant,
                                                              final String phase,
                                                              final boolean sameThread,
                                                              final String modId,
                                                              final String modClass) {
        final Throwable trace = new Throwable("[SSOptimizer] 捕获到 updateStatsForOpCosts 期间修改 HullVariantSpec");
        final String callerSite = ssoptimizer$firstExternalFrame(trace.getStackTrace());
        final String dedupKey = phase + '|' + sameThread + '|' + modId + '|' + modClass + '|' + callerSite;
        if (!ssoptimizer$LOGGED_MUTATIONS.add(dedupKey)) {
            return;
        }
        final String variantId = variant != null ? variant.getHullVariantId() : "<null>";
        ssoptimizer$LOGGER.warn(
                "[SSOptimizer] 检测到 HullVariantSpec#updateStatsForOpCosts 执行期间的非常规修改（已隔离防止 NPE）"
                        + "：phase=" + phase
                        + ", sameThread=" + sameThread
                        + ", thread=" + Thread.currentThread().getName()
                        + ", variant=" + variantId
                        + ", hullMod=" + modId
                        + ", effectClass=" + modClass
                        + ", caller=" + callerSite,
                trace);
    }

    @Unique
    private static String ssoptimizer$firstExternalFrame(final StackTraceElement[] frames) {
        for (final StackTraceElement frame : frames) {
            final String cls = frame.getClassName();
            if (!cls.startsWith("github.kasuminova.ssoptimizer.")
                    && !cls.equals("com.fs.starfarer.loading.specs.HullVariantSpec")) {
                return cls + '.' + frame.getMethodName() + ':' + frame.getLineNumber();
            }
        }
        return "unknown";
    }
}

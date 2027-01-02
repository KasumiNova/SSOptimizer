package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.loading.specs.HullVariantSpec;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class HullVariantOpCostState {

    private static final Logger      LOGGER           = Logger.getLogger(HullVariantOpCostState.class);
    private static final Set<String> LOGGED_MUTATIONS = ConcurrentHashMap.newKeySet();

    // 绑定宿主实例，防止 HullVariantSpec 浅拷贝后与原实例共享更新态。
    public final HullVariantSpec owner;

    public volatile @Nullable Thread updatingOpCostsThread;

    public int          updatingOpCostsDepth;
    public volatile int mutationEpoch;

    public volatile boolean          reentrantMutationCaught;
    public volatile @Nullable String activeOpCostModId;
    public volatile @Nullable String activeOpCostModClass;

    public HullVariantOpCostState(final HullVariantSpec owner) {
        this.owner = owner;
    }

    public static void logAbnormalMutation(final @Nullable HullVariantSpec variant,
                                           final String phase,
                                           final boolean sameThread,
                                           final @Nullable String modId,
                                           final @Nullable String modClass) {
        final Throwable trace = new Throwable("[SSOptimizer] 捕获到 updateStatsForOpCosts 期间修改 HullVariantSpec");
        final String callerSite = firstExternalFrame(trace.getStackTrace());
        final String dedupKey = phase + '|' + sameThread + '|' + modId + '|' + modClass + '|' + callerSite;
        if (!LOGGED_MUTATIONS.add(dedupKey)) {
            return;
        }
        final String variantId = variant != null ? variant.getHullVariantId() : "<null>";
        LOGGER.warn(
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

    private static String firstExternalFrame(final StackTraceElement[] frames) {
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

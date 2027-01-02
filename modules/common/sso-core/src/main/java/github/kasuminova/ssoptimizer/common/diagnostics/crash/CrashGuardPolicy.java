package github.kasuminova.ssoptimizer.common.diagnostics.crash;

import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * 崩溃保护状态机：负责判定当前异常是否可恢复、区分崩溃场景，并跟踪恢复次数上限与战斗中止后的稳定性观察窗口。
 */
public final class CrashGuardPolicy {

    public static final int DEFAULT_MAX_RECOVERIES = 20;

    public static final int DEFAULT_COMBAT_ABORT_SETTLE_FRAMES = 5;

    private final int maxRecoveries;
    private final int combatAbortSettleFrames;

    private int     recoveryCount;
    private boolean pendingCombatAbortRecovery;
    private int     stableCampaignFramesSinceAbort;

    public enum StateKind {
        STARTUP,
        TITLE_SCREEN,
        CAMPAIGN,
        CAMPAIGN_COMBAT,
        MISSION_COMBAT,
        OTHER
    }

    public record Classification(
            CrashScenario scenario,
            boolean recoverable,
            String unrecoverableReason
    ) {
    }

    public CrashGuardPolicy() {
        this(DEFAULT_MAX_RECOVERIES, DEFAULT_COMBAT_ABORT_SETTLE_FRAMES);
    }

    public CrashGuardPolicy(final int maxRecoveries, final int combatAbortSettleFrames) {
        if (maxRecoveries < 0) {
            throw new IllegalArgumentException("maxRecoveries must be >= 0");
        }
        if (combatAbortSettleFrames <= 0) {
            throw new IllegalArgumentException("combatAbortSettleFrames must be > 0");
        }
        this.maxRecoveries = maxRecoveries;
        this.combatAbortSettleFrames = combatAbortSettleFrames;
    }

    public Classification classify(final StateKind stateKind,
                                   final @Nullable Throwable error,
                                   final boolean protectionEnabled,
                                   final boolean renderThreadAlive) {
        if (stateKind == StateKind.STARTUP) {
            return new Classification(CrashScenario.FATAL_STARTUP, false, "启动加载阶段发生不可恢复异常");
        }
        if (stateKind == StateKind.TITLE_SCREEN) {
            return new Classification(CrashScenario.FATAL_TITLE_SCREEN, false, "主菜单阶段发生异常，避免无限循环恢复");
        }
        if (isFatalVmError(error)) {
            return new Classification(CrashScenario.FATAL_UNRECOVERABLE, false, "发生内存耗尽或严重 JVM 内部错误");
        }
        if (!renderThreadAlive) {
            return new Classification(CrashScenario.FATAL_UNRECOVERABLE, false, "独立渲染线程已异常终止，无法维持渲染上下文");
        }
        if (!protectionEnabled) {
            return new Classification(CrashScenario.FATAL_UNRECOVERABLE, false, "崩溃保护开关已关闭");
        }
        if (recoveryCount >= maxRecoveries) {
            return new Classification(CrashScenario.FATAL_UNRECOVERABLE, false,
                    "当前会话崩溃恢复次数已达到上限 (" + maxRecoveries + " 次)");
        }

        return switch (stateKind) {
            case CAMPAIGN -> {
                if (pendingCombatAbortRecovery) {
                    yield new Classification(CrashScenario.CAMPAIGN_COMBAT_ABORT_FAILED, true, "");
                }
                yield new Classification(CrashScenario.CAMPAIGN, true, "");
            }
            case CAMPAIGN_COMBAT -> new Classification(CrashScenario.CAMPAIGN_COMBAT, true, "");
            case MISSION_COMBAT -> new Classification(CrashScenario.MISSION_COMBAT, true, "");
            case STARTUP, TITLE_SCREEN, OTHER ->
                new Classification(CrashScenario.FATAL_UNRECOVERABLE, false, "未知游戏状态，无法安全恢复");
        };
    }

    public void recordRecovery() {
        recoveryCount++;
    }

    public int recoveryCount() {
        return recoveryCount;
    }

    public void markCombatAbortReturnStarted() {
        pendingCombatAbortRecovery = true;
        stableCampaignFramesSinceAbort = 0;
    }

    public void clearCombatAbortReturn() {
        pendingCombatAbortRecovery = false;
        stableCampaignFramesSinceAbort = 0;
    }

    public boolean isPendingCombatAbortRecovery() {
        return pendingCombatAbortRecovery;
    }

    public void onStableCampaignFrame() {
        if (!pendingCombatAbortRecovery) {
            return;
        }
        stableCampaignFramesSinceAbort++;
        if (stableCampaignFramesSinceAbort >= combatAbortSettleFrames) {
            clearCombatAbortReturn();
        }
    }

    public static boolean isFatalVmError(final @Nullable Throwable throwable) {
        if (throwable == null) {
            return false;
        }
        final Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth < 16 && visited.add(current)) {
            if (current instanceof OutOfMemoryError) {
                return true;
            }
            if (current instanceof VirtualMachineError && !(current instanceof StackOverflowError)) {
                return true;
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }

}

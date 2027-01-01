package github.kasuminova.ssoptimizer.common.diagnostics.crash;

/**
 * 供 Mixin 实现的状态复位接口，避免在崩溃恢复路径中使用反射修改游戏状态字段。
 */
public final class CrashRecoveryHooks {
    private CrashRecoveryHooks() {
    }

    public interface ResettableBaseGameState {
        void ssoptimizer$clearNextState();
    }

    public interface ResettableCombatState {
        void ssoptimizer$resetForCrashRecovery();
    }
}

package github.kasuminova.ssoptimizer.common.combat.ai;

/**
 * 由 {@code WeaponGroup} 通过 Mixin 实现，用单字段记录本帧是否已批量预计算自动开火决策。
 */
public interface WeaponGroupBatchMarker {

    long ssoptimizer$getBatchedEpoch();

    void ssoptimizer$setBatchedEpoch(long epoch);

}

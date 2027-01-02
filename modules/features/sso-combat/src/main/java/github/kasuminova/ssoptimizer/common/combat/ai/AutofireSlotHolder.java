package github.kasuminova.ssoptimizer.common.combat.ai;

/**
 * 由具体 {@code Weapon} 实现类通过 Mixin 实现，直接持有每门武器的自动开火决策槽位，
 * 避免经全局并发哈希表按武器查找槽位。
 */
public interface AutofireSlotHolder {

    AutofireBatchRunner.DecisionSlot ssoptimizer$getAutofireSlot();

    AutofireBatchRunner.DecisionSlot ssoptimizer$getOrCreateAutofireSlot();

}

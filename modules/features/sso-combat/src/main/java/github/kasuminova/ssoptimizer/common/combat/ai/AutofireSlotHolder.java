package github.kasuminova.ssoptimizer.common.combat.ai;

import org.jspecify.annotations.Nullable;

/**
 * 由具体 {@code Weapon} 实现类通过 Mixin 实现，直接持有每门武器的自动开火决策槽位，
 * 避免经全局并发哈希表按武器查找槽位。
 */
public interface AutofireSlotHolder {

    AutofireBatchRunner.@Nullable DecisionSlot ssoptimizer$getAutofireSlot();

    AutofireBatchRunner.DecisionSlot ssoptimizer$getOrCreateAutofireSlot();

}

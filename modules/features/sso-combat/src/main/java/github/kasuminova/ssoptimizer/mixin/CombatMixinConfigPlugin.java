package github.kasuminova.ssoptimizer.mixin;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

public final class CombatMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    public CombatMixinConfigPlugin() {
        super();
    }

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        if (mixinClassName.contains(".mixin.ai.") && !SsoConfig.getBoolean(SsoConfigSchema.COMBAT_AI_PARALLEL)) {
            logger.debug("[SSOptimizer] 战斗 AI 并行已通过配置关闭，跳过 Mixin: " + mixinClassName);
            return false;
        }
        return true;
    }
}

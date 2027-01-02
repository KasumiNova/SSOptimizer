package github.kasuminova.ssoptimizer.mixin;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

public final class ImeMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {

    public ImeMixinConfigPlugin() {
        super();
    }

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        if (!SsoConfig.getBoolean(SsoConfigSchema.IME_ENABLE)) {
            logger.debug("[SSOptimizer] 系统输入法已通过配置关闭，跳过 Mixin: " + mixinClassName);
            return false;
        }
        return true;
    }

}

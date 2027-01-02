package github.kasuminova.ssoptimizer.mixin;

import github.kasuminova.ssoptimizer.common.render.engine.ShipEngineRenderToggle;

public final class RenderMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        if (mixinClassName.endsWith(".render.EngineRenderMixin") && !ShipEngineRenderToggle.isEnabled()) {
            logger.debug("[SSOptimizer] 配置已关闭舰船引擎合批渲染，跳过 EngineRenderMixin");
            return false;
        }
        return true;
    }

}

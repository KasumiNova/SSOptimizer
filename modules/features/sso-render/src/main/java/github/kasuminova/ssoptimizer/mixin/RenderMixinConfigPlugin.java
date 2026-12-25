package github.kasuminova.ssoptimizer.mixin;

import github.kasuminova.ssoptimizer.common.render.engine.ShipEngineRenderToggle;

import java.util.Set;

public final class RenderMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    private static final Set<String> BRIDGE_ONLY_MIXINS = Set.of(
            "render.SpriteMixin",
            "render.CombatStateTraversalMixin",
            "render.DecalRendererMixin",
            "render.WeaponDamageEffectMixin",
            "render.ShieldRenderMixin",
            "render.EngineRenderMixin",
            "render.LayeredRendererParallelMixin",
            "render.CombatListenerUtilMixin",
            "render.GLListManagerMixin"
    );

    private static final Set<String> DIRECT_ONLY_MIXINS = Set.of(
            "render.CombatStateTraversalDirectMixin"
    );

    public RenderMixinConfigPlugin() {
        super(BRIDGE_ONLY_MIXINS, DIRECT_ONLY_MIXINS);
    }

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        if (mixinClassName.endsWith(".render.EngineRenderMixin") && !ShipEngineRenderToggle.isEnabled()) {
            logger.debug("[SSOptimizer] 配置已关闭舰船引擎合批渲染，跳过 EngineRenderMixin");
            return false;
        }
        return true;
    }
}

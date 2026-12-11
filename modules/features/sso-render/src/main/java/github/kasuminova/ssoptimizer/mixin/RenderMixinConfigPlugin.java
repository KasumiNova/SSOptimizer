package github.kasuminova.ssoptimizer.mixin;

import github.kasuminova.ssoptimizer.common.render.engine.ShipEngineRenderToggle;

import java.util.Map;
import java.util.Set;

public final class RenderMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    private static final Map<String, String> DISABLE_KEYS = Map.of(
            "render.CampaignFleetMemberViewContrailLodMixin", "contrailadvanceopt",
            "render.CampaignFleetMemberViewRenderOptMixin", "fleetviewrenderopt",
            "render.DynamicParticleGroupMixin", "particlegroupopt",
            "render.SpriteMixin", "spriterender"
    );

    private static final Set<String> BRIDGE_ONLY_MIXINS = Set.of(
            "render.SpriteMixin",
            "render.CombatStateTraversalMixin"
    );

    private static final Set<String> DIRECT_ONLY_MIXINS = Set.of(
            "render.CombatStateTraversalDirectMixin"
    );

    public RenderMixinConfigPlugin() {
        super(DISABLE_KEYS, BRIDGE_ONLY_MIXINS, DIRECT_ONLY_MIXINS);
    }

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        if (mixinClassName.endsWith(".render.EngineRenderMixin") && !ShipEngineRenderToggle.isEnabled()) {
            logger.debug("[SSOptimizer] Ship engine render optimization mixin disabled via -D"
                    + ShipEngineRenderToggle.ENABLE_PROPERTY + "=false");
            return false;
        }
        return true;
    }
}

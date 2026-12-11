package github.kasuminova.ssoptimizer.mixin;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

import java.util.Map;

public final class CombatMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {
    public static final String AI_PARALLEL_DISABLE_PROPERTY = "ssoptimizer.disable.aiparallel";

    private static final Map<String, String> DISABLE_KEYS = Map.of(
            "combat.CombatEngineFastMembershipMixin", "combatmembership",
            "combat.LayeredRendererFastMixin", "layeredrenderer",
            "combat.ObjectRepositoryBatchRemoveMixin", "objectrepobatchremove",
            "combat.MutableStatFastPathMixin", "mutablestatfastpath",
            "combat.ShipEngineControllerUnmodifyMixin", "shipengineunmodify"
    );

    public CombatMixinConfigPlugin() {
        super(DISABLE_KEYS);
    }

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        if (mixinClassName.contains(".mixin.ai.") && !SsoConfig.getBoolean(SsoConfigSchema.COMBAT_AI_PARALLEL)) {
            logger.debug("[SSOptimizer] Parallel AI mixin disabled via config or -D" + AI_PARALLEL_DISABLE_PROPERTY
                    + "=true: " + mixinClassName);
            return false;
        }
        return true;
    }
}

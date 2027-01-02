package github.kasuminova.ssoptimizer.common.campaign;

import github.kasuminova.ssoptimizer.common.util.MethodOverrideClassifier;
import org.jspecify.annotations.Nullable;

public final class CampaignHookClassifier {

    public static final String BASE_HULL_MOD_INTERNAL = "com/fs/starfarer/api/combat/BaseHullMod";
    public static final String HULL_MOD_ADVANCE_NAME  = "advanceInCampaign";
    public static final String HULL_MOD_ADVANCE_DESC  = "(Lcom/fs/starfarer/api/fleet/FleetMemberAPI;F)V";

    public static final String BASE_MARKET_CONDITION_INTERNAL = "com/fs/starfarer/api/impl/campaign/econ/BaseMarketConditionPlugin";
    public static final String MARKET_CONDITION_ADVANCE_NAME  = "advance";
    public static final String MARKET_CONDITION_ADVANCE_DESC  = "(F)V";

    private static final ClassValue<Boolean> HULL_MOD_ACTIVE = new ClassValue<>() {

        @Override
        protected Boolean computeValue(final Class<?> type) {
            return MethodOverrideClassifier.hasNonEmptyOverride(type, BASE_HULL_MOD_INTERNAL,
                    HULL_MOD_ADVANCE_NAME, HULL_MOD_ADVANCE_DESC);
        }

    };

    private static final ClassValue<Boolean> MARKET_CONDITION_ACTIVE = new ClassValue<>() {

        @Override
        protected Boolean computeValue(final Class<?> type) {
            return MethodOverrideClassifier.hasNonEmptyOverride(type, BASE_MARKET_CONDITION_INTERNAL,
                    MARKET_CONDITION_ADVANCE_NAME, MARKET_CONDITION_ADVANCE_DESC);
        }

    };

    private CampaignHookClassifier() {
    }

    public static boolean hasShipCampaignAdvance(final @Nullable Object effect) {
        return effect != null && HULL_MOD_ACTIVE.get(effect.getClass());
    }

    public static boolean hasMarketConditionAdvance(final @Nullable Object plugin) {
        return plugin != null && MARKET_CONDITION_ACTIVE.get(plugin.getClass());
    }

}

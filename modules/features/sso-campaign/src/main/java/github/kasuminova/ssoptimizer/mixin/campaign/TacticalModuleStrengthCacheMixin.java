package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.TimeoutTrackerMap;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import github.kasuminova.ssoptimizer.common.campaign.CampaignFleetStrengthCacheBridge;
import github.kasuminova.ssoptimizer.common.campaign.CampaignFrameClock;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = GameMixinSignatures.TacticalModule.TARGET_CLASS, remap = false)
public abstract class TacticalModuleStrengthCacheMixin {
    @Shadow
    private CampaignFleet fleet;

    @Shadow
    public abstract TimeoutTrackerMap<String, CampaignFleetAIAPI.EncounterOption> getOptionCache();

    @Shadow
    protected abstract boolean allNonPlayerShipsAreCiv();

    @Shadow
    protected abstract boolean allNonPlayerShipsAreMothballed();

    @Inject(method = GameMixinSignatures.TacticalModule.PICK_ENCOUNTER_OPTION,
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$pickEncounterOptionCached(
            final FleetEncounterContextPlugin context,
            final CampaignFleetAPI other,
            final boolean pureCheck,
            final CallbackInfoReturnable<CampaignFleetAIAPI.EncounterOption> cir) {
        if (context != null
                || other == null
                || this.fleet.getBattle() != null
                || other.getBattle() != null
                || !(this.fleet instanceof CampaignFleetStrengthCacheBridge ownBridge)
                || !(other instanceof CampaignFleetStrengthCacheBridge otherBridge)) {
            return;
        }

        final boolean isPlayer = Misc.isPlayerOrCombinedPlayerPrimary(other);
        boolean holdVsStronger = false;
        if (!pureCheck && isPlayer) {
            if (this.fleet.getMemoryWithoutUpdate().is("$cfai_makeAggressive", true)
                    && !this.allNonPlayerShipsAreMothballed()) {
                cir.setReturnValue(CampaignFleetAIAPI.EncounterOption.ENGAGE);
                return;
            }
            if (this.fleet.getMemoryWithoutUpdate().is("$cfai_holdVsStronger", true)
                    && !this.allNonPlayerShipsAreMothballed()) {
                holdVsStronger = true;
            }
        }

        if (!pureCheck && Misc.isTrader(this.fleet) && Misc.isTrader(other)) {
            cir.setReturnValue(CampaignFleetAIAPI.EncounterOption.HOLD_VS_STRONGER);
            return;
        }

        final TimeoutTrackerMap<String, CampaignFleetAIAPI.EncounterOption> optionCache = this.getOptionCache();
        final String otherId = other.getId();
        final float cacheTime = 0.3F;
        if (optionCache.contains(otherId) && !isPlayer) {
            final float dist = Misc.getDistance(this.fleet.getLocation(), other.getLocation())
                    + this.fleet.getRadius() + other.getRadius();
            if (dist > 300.0F && this.fleet.getContainingLocation() == other.getContainingLocation()) {
                cir.setReturnValue(optionCache.getItem(otherId));
                return;
            }
        }

        if (this.allNonPlayerShipsAreCiv()) {
            final CampaignFleetAIAPI.EncounterOption option = holdVsStronger
                    ? CampaignFleetAIAPI.EncounterOption.HOLD_VS_STRONGER
                    : CampaignFleetAIAPI.EncounterOption.DISENGAGE;
            optionCache.add(otherId, option, cacheTime, cacheTime);
            cir.setReturnValue(option);
            return;
        }

        final long frame = CampaignFrameClock.currentFrame();
        ownBridge.ssoptimizer$refreshOwnStrength(frame);
        otherBridge.ssoptimizer$refreshOtherStrength(frame);

        final float ownStrength = ownBridge.ssoptimizer$getCachedOwnStrength();
        final float lowCrStrength = ownBridge.ssoptimizer$getCachedLowCrStrength();
        final float ownFp = ownBridge.ssoptimizer$getCachedOwnFp();
        final boolean allCiv = ownBridge.ssoptimizer$isCachedAllCiv();
        final boolean allNoFighters = ownBridge.ssoptimizer$isCachedAllNoFighters();
        final float otherStrength = otherBridge.ssoptimizer$getCachedOtherStrength();
        final float otherFp = otherBridge.ssoptimizer$getCachedOtherFp();

        if (ownStrength > otherStrength * 1.25F
                && !allNoFighters
                && !allCiv
                && !this.fleet.getMemoryWithoutUpdate().is("$cfai_makeAllowDisengage", true)) {
            final CampaignFleetAIAPI.EncounterOption option = CampaignFleetAIAPI.EncounterOption.ENGAGE;
            optionCache.add(otherId, option, cacheTime, cacheTime);
            cir.setReturnValue(option);
            return;
        }

        if (lowCrStrength > ownStrength * 0.4F
                && !allCiv
                && !allNoFighters
                && this.fleet.getFleetData().getBurnLevel() < other.getFleetData().getBurnLevel()) {
            final CampaignFleetAIAPI.EncounterOption option = CampaignFleetAIAPI.EncounterOption.HOLD_VS_STRONGER;
            optionCache.add(otherId, option, cacheTime, cacheTime);
            cir.setReturnValue(option);
            return;
        }

        final String personalityId = this.fleet.getCommander().getPersonality().getId();
        final boolean reckless = "reckless".equals(personalityId);
        final boolean aggressive = "aggressive".equals(personalityId);
        float ratio = 0.5F;
        if (reckless) {
            ratio = 0.25F;
        }
        if (aggressive) {
            ratio = 0.33F;
        }

        if (ownStrength <= otherStrength * ratio || ownStrength <= 0.0F) {
            final CampaignFleetAIAPI.EncounterOption option = holdVsStronger
                    ? CampaignFleetAIAPI.EncounterOption.HOLD_VS_STRONGER
                    : CampaignFleetAIAPI.EncounterOption.DISENGAGE;
            optionCache.add(otherId, option, cacheTime, cacheTime);
            cir.setReturnValue(option);
            return;
        }

        ratio = 0.75F;
        if (ownStrength <= otherStrength * ratio || ownStrength <= 0.0F) {
            CampaignFleetAIAPI.EncounterOption option = CampaignFleetAIAPI.EncounterOption.HOLD;
            if (isPlayer && ownFp * 1.5F > otherFp && otherFp <= 50.0F) {
                option = CampaignFleetAIAPI.EncounterOption.ENGAGE;
            }
            optionCache.add(otherId, option, cacheTime, cacheTime);
            cir.setReturnValue(option);
            return;
        }

        final boolean cautious = "cautious".equals(personalityId);
        final boolean timid = "timid".equals(personalityId);
        if (this.fleet.getFaction().getCustomBoolean("engageWhenEvenStrength")) {
            final CampaignFleetAIAPI.EncounterOption option = CampaignFleetAIAPI.EncounterOption.ENGAGE;
            optionCache.add(otherId, option, cacheTime, cacheTime);
            cir.setReturnValue(option);
            return;
        }

        if ((aggressive || reckless) && !allNoFighters) {
            final CampaignFleetAIAPI.EncounterOption option = CampaignFleetAIAPI.EncounterOption.ENGAGE;
            optionCache.add(otherId, option, cacheTime, cacheTime);
            cir.setReturnValue(option);
            return;
        }

        if ((timid || cautious) && this.fleet.getBattle() == null) {
            final CampaignFleetAIAPI.EncounterOption option = holdVsStronger
                    ? CampaignFleetAIAPI.EncounterOption.HOLD_VS_STRONGER
                    : CampaignFleetAIAPI.EncounterOption.DISENGAGE;
            optionCache.add(otherId, option, cacheTime, cacheTime);
            cir.setReturnValue(option);
            return;
        }

        final CampaignFleetAIAPI.EncounterOption option = CampaignFleetAIAPI.EncounterOption.HOLD;
        optionCache.add(otherId, option, cacheTime, cacheTime);
        cir.setReturnValue(option);
    }
}

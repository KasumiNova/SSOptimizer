package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.EncounterOption;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.TimeoutTrackerMap;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.common.campaign.CampaignFleetCacheBridge;
import github.kasuminova.ssoptimizer.common.campaign.CampaignFrameClock;
import github.kasuminova.ssoptimizer.common.campaign.TacticalRangeCull;
import github.kasuminova.ssoptimizer.common.campaign.TacticalVisibilityPrefilter;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

@Mixin(targets = GameMixinSignatures.TacticalModule.TARGET_CLASS, remap = false)
public abstract class TacticalModuleOptMixin {
    @Unique
    private static final float OPTION_CACHE_TIME = 0.3F;

    @Shadow
    private CampaignFleet fleet;

    @Shadow
    public abstract TimeoutTrackerMap<String, EncounterOption> getOptionCache();

    @Shadow
    protected abstract boolean allNonPlayerShipsAreCiv();

    @Shadow
    protected abstract boolean allNonPlayerShipsAreMothballed();

    @Redirect(
            method = GameMixinSignatures.TacticalModule.ADVANCE,
            at = @At(value = "INVOKE",
                    target = GameMixinSignatures.TacticalModule.FLEET_GET_FLEET_POINTS_TARGET,
                    ordinal = 0),
            remap = false)
    private int ssoptimizer$cullOutOfSensorRangeBeforeFleetPoints(final CampaignFleet other) {
        if (other.hasSensorProfile()
                && (StarfarerSettings.isCampaignSensorsOn() || !this.fleet.isPlayerFleet())) {
            final LocationAPI selfLoc = this.fleet.getContainingLocation();
            final LocationAPI otherLoc = other.getContainingLocation();
            if (otherLoc != selfLoc) {
                return 0;
            }
            final Vector2f selfPos = this.fleet.getLocation();
            final Vector2f otherPos = other.getLocation();
            if (TacticalRangeCull.isOutOfMaxSensorRange(
                    selfPos.x, selfPos.y, this.fleet.getRadius(),
                    otherPos.x, otherPos.y, other.getRadius(),
                    StarfarerSettings.getSensorRangeMaxForLocation(otherLoc),
                    other.getExtendedDetectedAtRange())) {
                return 0;
            }
        }
        return other.getFleetPoints();
    }

    @Redirect(
            method = GameMixinSignatures.TacticalModule.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.TacticalModule.GET_LIST_TARGET),
            remap = false)
    @SuppressWarnings("unchecked")
    private List<?> ssoptimizer$prefilterScannedFleets(final ObjectRepository objects, final Class<?> type) {
        final List<CampaignFleet> fleets = objects.getList(CampaignFleet.class);
        if (!TacticalVisibilityPrefilter.isEnabled()) {
            return fleets;
        }
        // 玩家舰队在全局传感器关闭时不受距离限制，不能过滤。
        if (this.fleet.isPlayerFleet() && !StarfarerSettings.isCampaignSensorsOn()) {
            return fleets;
        }

        final float viewerX = this.fleet.getLocation().x;
        final float viewerY = this.fleet.getLocation().y;
        final float viewerRadius = this.fleet.getRadius();
        final float sensorRangeMax =
                StarfarerSettings.getSensorRangeMaxForLocation(this.fleet.getContainingLocation());

        final List<CampaignFleet> filtered = new ArrayList<>(fleets.size());
        for (final CampaignFleet target : fleets) {
            if (!target.hasSensorProfile()) {
                filtered.add(target);
                continue;
            }
            final float centerDist = Misc.getDistance(
                    viewerX, viewerY, target.getLocation().x, target.getLocation().y);
            if (!TacticalVisibilityPrefilter.isDefinitelyInvisible(
                    centerDist, target.getRadius(), viewerRadius,
                    sensorRangeMax, target.getExtendedDetectedAtRange())) {
                filtered.add(target);
            }
        }
        return filtered;
    }

    @Inject(method = GameMixinSignatures.TacticalModule.PICK_ENCOUNTER_OPTION,
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$pickEncounterOptionCached(final FleetEncounterContextPlugin context,
                                                       final CampaignFleetAPI other,
                                                       final boolean pureCheck,
                                                       final CallbackInfoReturnable<EncounterOption> cir) {
        if (context != null
                || other == null
                || this.fleet.getBattle() != null
                || other.getBattle() != null
                || !(this.fleet instanceof CampaignFleetCacheBridge ownBridge)
                || !(other instanceof CampaignFleetCacheBridge otherBridge)) {
            return;
        }

        final boolean isPlayer = Misc.isPlayerOrCombinedPlayerPrimary(other);
        boolean holdVsStronger = false;
        if (!pureCheck && isPlayer) {
            if (this.fleet.getMemoryWithoutUpdate().is("$cfai_makeAggressive", true)
                    && !this.allNonPlayerShipsAreMothballed()) {
                cir.setReturnValue(EncounterOption.ENGAGE);
                return;
            }
            if (this.fleet.getMemoryWithoutUpdate().is("$cfai_holdVsStronger", true)
                    && !this.allNonPlayerShipsAreMothballed()) {
                holdVsStronger = true;
            }
        }

        if (!pureCheck && Misc.isTrader(this.fleet) && Misc.isTrader(other)) {
            cir.setReturnValue(EncounterOption.HOLD_VS_STRONGER);
            return;
        }

        final TimeoutTrackerMap<String, EncounterOption> optionCache = this.getOptionCache();
        final String otherId = other.getId();
        if (optionCache.contains(otherId) && !isPlayer) {
            final float dist = Misc.getDistance(this.fleet.getLocation(), other.getLocation())
                    + this.fleet.getRadius() + other.getRadius();
            if (dist > 300.0F && this.fleet.getContainingLocation() == other.getContainingLocation()) {
                cir.setReturnValue(optionCache.getItem(otherId));
                return;
            }
        }

        final EncounterOption option = ssoptimizer$selectEncounterOption(
                other, ownBridge, otherBridge, isPlayer, holdVsStronger);
        optionCache.add(otherId, option, OPTION_CACHE_TIME, OPTION_CACHE_TIME);
        cir.setReturnValue(option);
    }

    @Unique
    private EncounterOption ssoptimizer$selectEncounterOption(final CampaignFleetAPI other,
                                                              final CampaignFleetCacheBridge ownBridge,
                                                              final CampaignFleetCacheBridge otherBridge,
                                                              final boolean isPlayer,
                                                              final boolean holdVsStronger) {
        final EncounterOption retreatOption = holdVsStronger
                ? EncounterOption.HOLD_VS_STRONGER
                : EncounterOption.DISENGAGE;
        if (this.allNonPlayerShipsAreCiv()) {
            return retreatOption;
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
            return EncounterOption.ENGAGE;
        }

        if (lowCrStrength > ownStrength * 0.4F
                && !allCiv
                && !allNoFighters
                && this.fleet.getFleetData().getBurnLevel() < other.getFleetData().getBurnLevel()) {
            return EncounterOption.HOLD_VS_STRONGER;
        }

        final String personalityId = this.fleet.getCommander().getPersonality().getId();
        final boolean reckless = "reckless".equals(personalityId);
        final boolean aggressive = "aggressive".equals(personalityId);
        final float retreatRatio = aggressive ? 0.33F : (reckless ? 0.25F : 0.5F);
        if (ownStrength <= otherStrength * retreatRatio || ownStrength <= 0.0F) {
            return retreatOption;
        }

        if (ownStrength <= otherStrength * 0.75F) {
            return (isPlayer && ownFp * 1.5F > otherFp && otherFp <= 50.0F)
                    ? EncounterOption.ENGAGE
                    : EncounterOption.HOLD;
        }

        if (this.fleet.getFaction().getCustomBoolean("engageWhenEvenStrength")) {
            return EncounterOption.ENGAGE;
        }
        if ((aggressive || reckless) && !allNoFighters) {
            return EncounterOption.ENGAGE;
        }
        if (("timid".equals(personalityId) || "cautious".equals(personalityId))
                && this.fleet.getBattle() == null) {
            return retreatOption;
        }
        return EncounterOption.HOLD;
    }
}

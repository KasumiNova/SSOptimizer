package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.BattleAPI.BattleSide;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.EncounterOption;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.TimeoutTrackerMap;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.Faction;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.common.campaign.CampaignFleetCacheBridge;
import github.kasuminova.ssoptimizer.common.campaign.CampaignFrameClock;
import github.kasuminova.ssoptimizer.common.campaign.MemoryHostilityFlags;
import github.kasuminova.ssoptimizer.common.campaign.MemoryHostilityFlagsBridge;
import github.kasuminova.ssoptimizer.common.campaign.TacticalNearbySnapshot;
import github.kasuminova.ssoptimizer.common.campaign.TacticalRangeCull;
import github.kasuminova.ssoptimizer.common.campaign.TacticalVisibilityPrefilter;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

@Mixin(targets = GameMixinSignatures.TacticalModule.TARGET_CLASS, remap = false)
public abstract class TacticalModuleOptMixin {

    @Unique
    private static final float OPTION_CACHE_TIME = 0.3F;

    @Unique
    private static final ThreadLocal<TacticalNearbySnapshot<CampaignFleet>> NEARBY_SNAPSHOT = ThreadLocal.withInitial(TacticalNearbySnapshot::new);

    @Shadow
    private CampaignFleet fleet;

    @Shadow
    public abstract TimeoutTrackerMap<String, EncounterOption> getOptionCache();

    @Shadow
    protected abstract boolean allNonPlayerShipsAreCiv();

    @Shadow
    protected abstract boolean allNonPlayerShipsAreMothballed();

    @Shadow
    public abstract boolean isHostileTo(CampaignFleetAPI other, boolean ignoreTransponder);

    @Inject(method = GameMixinSignatures.TacticalModule.ADVANCE, at = @At("HEAD"), remap = false)
    private void ssoptimizer$beginAdvanceSnapshot(final float amount, final CallbackInfo ci) {
        NEARBY_SNAPSHOT.get().beginAdvance(this, CampaignFrameClock.currentFrame());
    }

    @Inject(method = GameMixinSignatures.TacticalModule.ADVANCE, at = @At("RETURN"), remap = false)
    private void ssoptimizer$endAdvanceSnapshot(final float amount, final CallbackInfo ci) {
        NEARBY_SNAPSHOT.get().endAdvance(this);
    }

    @Redirect(
            method = GameMixinSignatures.TacticalModule.ADVANCE,
            at = @At(
                    value = "INVOKE",
                    target = GameMixinSignatures.TacticalModule.FLEET_GET_FLEET_POINTS_TARGET,
                    ordinal = 0
            ),
            remap = false
    )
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
            remap = false
    )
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
        final float sensorRangeMax = StarfarerSettings.getSensorRangeMaxForLocation(this.fleet.getContainingLocation());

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

    @Inject(
            method = GameMixinSignatures.TacticalModule.PICK_ENCOUNTER_OPTION,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$pickEncounterOptionCached(final @Nullable FleetEncounterContextPlugin context,
                                                       final @Nullable CampaignFleetAPI other,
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

    @Inject(
            method = GameMixinSignatures.TacticalModule.IS_HOSTILE_TO,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$isHostileToFast(final CampaignFleetAPI other,
                                             final boolean ignoreTransponder,
                                             final CallbackInfoReturnable<Boolean> cir) {
        final MemoryAPI selfMem = this.fleet.getMemoryWithoutUpdate();
        if (Misc.isPlayerOrCombinedPlayerPrimary(other)) {
            if (selfMem.getBoolean("$makeNonHostileTakesPriority")
                    && selfMem.is("$cfai_makeNonHostile", true)) {
                cir.setReturnValue(false);
                return;
            }
            if (selfMem.is("$cfai_makeHostile", true)) {
                cir.setReturnValue(true);
                return;
            }
            if (selfMem.is("$cfai_makeNonHostile", true)) {
                cir.setReturnValue(false);
                return;
            }
            if (selfMem.is("$cfai_makeHostileWhileTOff", true)
                    && !Global.getSector().getPlayerFleet().isTransponderOn()) {
                cir.setReturnValue(true);
                return;
            }
            if (!ignoreTransponder && !other.isTransponderOn() && !this.fleet.knowsWhoPlayerIs()) {
                cir.setReturnValue(false);
                return;
            }
        }

        final FactionAPI otherFaction = other.getFaction();
        if (otherFaction.isPlayerFaction()) {
            if (selfMem.is("$cfai_makeHostile", true)) {
                cir.setReturnValue(true);
                return;
            }
            if (selfMem.is("$cfai_makeHostileToPlayerTradeFleets", true) && Misc.isTrader(other)) {
                cir.setReturnValue(true);
                return;
            }
            if (selfMem.is("$cfai_makeNonHostile", true)) {
                cir.setReturnValue(false);
                return;
            }
        }

        final Faction selfFaction = this.fleet.getFaction();
        final MemoryAPI otherMem = other.getMemoryWithoutUpdate();
        if (selfFaction.isPlayerFaction() && otherMem.is("$cfai_makeHostile", true)) {
            cir.setReturnValue(true);
            return;
        }

        final int selfFlags = (selfMem instanceof MemoryHostilityFlagsBridge bridge)
                ? bridge.ssoptimizer$getCfaiHostilityFlags()
                : MemoryHostilityFlagsBridge.FLAG_ALL;
        final int otherFlags = (otherMem instanceof MemoryHostilityFlagsBridge bridge)
                ? bridge.ssoptimizer$getCfaiHostilityFlags()
                : MemoryHostilityFlagsBridge.FLAG_ALL;

        if ((selfFlags & MemoryHostilityFlagsBridge.FLAG_MAKE_NON_HOSTILE_PREFIX) != 0
                && selfMem.getBoolean(MemoryHostilityFlags.makeNonHostileKey(otherFaction.getId()))) {
            cir.setReturnValue(false);
            return;
        }
        if ((otherFlags & MemoryHostilityFlagsBridge.FLAG_MAKE_NON_HOSTILE_PREFIX) != 0
                && otherMem.getBoolean(MemoryHostilityFlags.makeNonHostileKey(selfFaction.getId()))) {
            cir.setReturnValue(false);
            return;
        }
        if ((selfFlags & MemoryHostilityFlagsBridge.FLAG_MAKE_HOSTILE_TO_ALL_TRADERS) != 0
                && selfMem.is(MemoryHostilityFlags.KEY_MAKE_HOSTILE_TO_ALL_TRADERS, true)
                && Misc.isTrader(other)
                && otherFaction != selfFaction) {
            cir.setReturnValue(true);
            return;
        }
        if ((selfFlags & MemoryHostilityFlagsBridge.FLAG_MAKE_HOSTILE_PREFIX) != 0
                && selfMem.getBoolean(MemoryHostilityFlags.makeHostileKey(otherFaction.getId()))) {
            cir.setReturnValue(true);
            return;
        }
        if ((otherFlags & MemoryHostilityFlagsBridge.FLAG_MAKE_HOSTILE_PREFIX) != 0
                && otherMem.getBoolean(MemoryHostilityFlags.makeHostileKey(selfFaction.getId()))) {
            cir.setReturnValue(true);
            return;
        }
        cir.setReturnValue(selfFaction.isAtBest(otherFaction, RepLevel.HOSTILE));
    }

    @Inject(
            method = GameMixinSignatures.TacticalModule.HAS_ENOUGH_STUFF_AROUND,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$hasEnoughStuffAroundFast(@Nullable SectorEntityToken target,
                                                      final float mult,
                                                      final boolean includeSelf,
                                                      final boolean requireMoreThanSelf,
                                                      final boolean useStrength,
                                                      final @Nullable BattleAPI battle,
                                                      final CallbackInfoReturnable<Boolean> cir) {
        if (useStrength) {
            return;
        }
        final TacticalNearbySnapshot<CampaignFleet> snapshot = NEARBY_SNAPSHOT.get();
        if (!snapshot.isActiveFor(this, CampaignFrameClock.currentFrame())) {
            return;
        }
        final BaseLocation loc = this.fleet.getContainingLocation();
        if (loc == null) {
            return;
        }

        if (target == null) {
            target = this.fleet;
        }
        final boolean targetIsPlayerFaction = (target instanceof CampaignFleetAPI tf) && tf.getFaction().isPlayerFaction();

        float joinRange = Misc.getBattleJoinRange();
        if (battle != null) {
            joinRange += 200.0F;
        }

        float battleFriendly = 0.0F;
        float battleHostile = 0.0F;
        if (battle != null) {
            final BattleSide side = battle.pickSide(this.fleet);
            if (side != null) {
                for (final CampaignFleetAPI other : battle.getSide(side)) {
                    battleFriendly += other.getFleetPoints();
                }
                for (final CampaignFleetAPI other : battle.getOtherSide(side)) {
                    battleHostile += other.getFleetPoints();
                }
            }
        }

        final boolean skipScan = battle != null && (requireMoreThanSelf || !includeSelf || mult > 4.0F);
        final float selfVal = this.fleet.getFleetPoints();
        float friendly = (includeSelf ? selfVal : 0.0F) + battleFriendly;
        float hostile = battleHostile;

        if (!skipScan) {
            final Faction selfFaction = this.fleet.getFaction();
            if (!snapshot.isPopulatedFor(loc)) {
                ssoptimizer$populateNearbySnapshot(snapshot, loc, selfFaction);
            }

            final Vector2f targetLoc = target.getLocation();
            final float targetRadius = target.getRadius();
            final float distSelfToTarget = Misc.getDistance(targetLoc, this.fleet.getLocation()) - targetRadius - this.fleet.getRadius();
            final float maxRange = Math.max(joinRange, distSelfToTarget + 500.0F);
            final boolean skipPlayerFaction = targetIsPlayerFaction && selfFaction.isPlayerFaction();
            final float targetX = targetLoc.x;
            final float targetY = targetLoc.y;

            for (int i = 0, n = snapshot.size(); i < n; i++) {
                if (!snapshot.isWithinRange(i, targetX, targetY, targetRadius, maxRange)) {
                    continue;
                }
                if (skipPlayerFaction && snapshot.isPlayerFactionAt(i)) {
                    continue;
                }
                byte rel = snapshot.relationAt(i);
                if (rel == TacticalNearbySnapshot.RELATION_UNRESOLVED) {
                    final CampaignFleet other = snapshot.fleetAt(i);
                    if (other == null) {
                        continue;
                    }
                    final boolean isHostile = this.isHostileTo(other, true);
                    if (!isHostile && other.isFriendlyTo(this.fleet) && this.fleet.isFriendlyTo(other)) {
                        rel = TacticalNearbySnapshot.RELATION_FRIENDLY;
                    } else if (isHostile || other.isHostileTo(this.fleet) || this.fleet.isHostileTo(other)) {
                        rel = TacticalNearbySnapshot.RELATION_HOSTILE;
                    } else {
                        rel = TacticalNearbySnapshot.RELATION_NEUTRAL;
                    }
                    // advance 循环访问玩家舰队时可能改写自身敌对或应答机标记，因此不缓存玩家舰队的关系结果。
                    if (!Misc.isPlayerOrCombinedPlayerPrimary(other)) {
                        snapshot.setRelationAt(i, rel);
                    }
                }
                if (rel == TacticalNearbySnapshot.RELATION_FRIENDLY) {
                    friendly += snapshot.fleetPointsAt(i);
                } else if (rel == TacticalNearbySnapshot.RELATION_HOSTILE) {
                    hostile += snapshot.fleetPointsAt(i);
                }
            }
        }

        if (requireMoreThanSelf) {
            cir.setReturnValue(friendly > hostile * mult && friendly > selfVal);
        } else {
            cir.setReturnValue(friendly > hostile * mult);
        }
    }

    @Unique
    private void ssoptimizer$populateNearbySnapshot(final TacticalNearbySnapshot<CampaignFleet> snapshot,
                                                    final BaseLocation loc,
                                                    final Faction selfFaction) {
        snapshot.beginPopulate(loc);
        final List<CampaignFleet> allFleets = loc.getObjects().getList(CampaignFleet.class);
        for (int i = 0, n = allFleets.size(); i < n; i++) {
            final CampaignFleet other = allFleets.get(i);
            if (other == this.fleet) {
                continue;
            }
            final int fp = other.getFleetPoints();
            if (fp <= 0) {
                continue;
            }
            if (other.isStationMode()) {
                continue;
            }
            if (other.getMemoryWithoutUpdate().is("$isTradeFleet", true)) {
                continue;
            }
            if (!other.isPlayerFleet() && other.getAI() == null) {
                continue;
            }
            if (other.getBattle() != null) {
                continue;
            }
            if (other.getVisibilityLevelTo(this.fleet) == VisibilityLevel.NONE
                    && other.getFaction() != selfFaction) {
                continue;
            }
            final Vector2f pos = other.getLocation();
            snapshot.add(other, pos.x, pos.y, other.getRadius(), fp, other.getFaction().isPlayerFaction());
        }
    }

}

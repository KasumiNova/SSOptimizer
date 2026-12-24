package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.combat.CombatReadinessPlugin;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.FleetData;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.campaign.fleet.MutableFleetStats;
import com.fs.starfarer.loading.specs.HullModSpec;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.settings.StarfarerSettings;
import github.kasuminova.ssoptimizer.common.campaign.CampaignFleetCacheBridge;
import github.kasuminova.ssoptimizer.common.campaign.FleetMembershipVersionBridge;
import github.kasuminova.ssoptimizer.common.campaign.HullVariantCampaignModsBridge;
import github.kasuminova.ssoptimizer.common.combat.StatMutationBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(targets = GameMixinSignatures.CampaignFleet.TARGET_CLASS, remap = false)
public abstract class CampaignFleetOptMixin implements CampaignFleetCacheBridge {
    @Unique
    private static final long STRENGTH_CACHE_TTL_FRAMES = 12L;

    @Shadow
    private FleetData fleetData;
    @Shadow
    private MutableFleetStats stats;
    @Shadow
    private Boolean forceNoSensorProfileUpdate;
    @Shadow
    private transient ShipAPI.HullSize largestShipSize;

    @Shadow
    public abstract BattleAPI getBattle();

    @Shadow
    public abstract boolean isPlayerFleet();

    @Unique
    private transient long ssoptimizer$ownStrengthFrame = -1L;
    @Unique
    private transient int ssoptimizer$ownStrengthVersion;
    @Unique
    private transient float ssoptimizer$cachedOwnStrength;
    @Unique
    private transient float ssoptimizer$cachedLowCrStrength;
    @Unique
    private transient float ssoptimizer$cachedOwnFp;
    @Unique
    private transient boolean ssoptimizer$cachedAllCiv;
    @Unique
    private transient boolean ssoptimizer$cachedAllNoFighters;

    @Unique
    private transient long ssoptimizer$otherStrengthFrame = -1L;
    @Unique
    private transient int ssoptimizer$otherStrengthVersion;
    @Unique
    private transient float ssoptimizer$cachedOtherStrength;
    @Unique
    private transient float ssoptimizer$cachedOtherFp;

    @Unique
    private transient boolean ssoptimizer$countsCacheValid;
    @Unique
    private transient int ssoptimizer$lastMembershipVersion;
    @Unique
    private transient int ssoptimizer$lastMemberCount = -1;
    @Unique
    private transient long ssoptimizer$lastSensorSignature;
    @Unique
    private transient boolean ssoptimizer$lastIsPlayerFleet;
    @Unique
    private transient float ssoptimizer$cachedBaseProfile;
    @Unique
    private transient float ssoptimizer$cachedBaseStrength;
    @Unique
    private transient ShipAPI.HullSize ssoptimizer$preUpdateLargestShipSize;

    @Redirect(
            method = GameMixinSignatures.CampaignFleet.ADVANCE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.HullVariantSpec.GET_ALL_MODS_TARGET),
            remap = false)
    private List<HullModSpec> ssoptimizer$getActiveCampaignHullMods(final HullVariantSpec variant) {
        if (variant instanceof HullVariantCampaignModsBridge bridge) {
            return bridge.ssoptimizer$getCampaignAdvanceMods();
        }
        return variant.getAllMods();
    }

    @Unique
    private int ssoptimizer$membershipVersion(final FleetData data) {
        return data instanceof FleetMembershipVersionBridge bridge ? bridge.ssoptimizer$getMembershipVersion() : -1;
    }

    @Unique
    private boolean ssoptimizer$isStrengthCacheFresh(final long cachedFrame, final int cachedVersion,
                                                     final long frame, final int version,
                                                     final boolean cacheable) {
        return cacheable
                && cachedFrame >= 0L
                && frame >= cachedFrame
                && (frame - cachedFrame) < STRENGTH_CACHE_TTL_FRAMES
                && cachedVersion == version;
    }

    @Override
    public void ssoptimizer$refreshOwnStrength(final long frame) {
        final FleetData data = this.fleetData;
        final List<FleetMember> members = data == null ? null : data.getMembers();
        final int version = ssoptimizer$membershipVersion(data);
        final boolean cacheable = this.getBattle() == null && version >= 0;
        if (ssoptimizer$isStrengthCacheFresh(
                this.ssoptimizer$ownStrengthFrame, this.ssoptimizer$ownStrengthVersion, frame, version, cacheable)) {
            return;
        }

        float ownStrength = 0.0F;
        float lowCrStrength = 0.0F;
        float ownFp = 0.0F;
        boolean allCiv = true;
        boolean allNoFighters = true;
        if (members != null && !members.isEmpty()) {
            final CombatReadinessPlugin crPlugin = StarfarerSettings.getCRPlugin();
            for (int i = 0, n = members.size(); i < n; i++) {
                final FleetMember member = members.get(i);
                if (!member.canBeDeployedForCombat()) {
                    continue;
                }
                if (!member.isCivilian()) {
                    allCiv = false;
                    ownFp += member.getFleetPointCost();
                }
                final float memberStrength = Misc.getMemberStrength(member, true, true, true);
                ownStrength += memberStrength;
                final float cr = member.getRepairTracker().getCR();
                final float deployCost = member.getDeployCost();
                if (cr < deployCost + crPlugin.getCriticalMalfunctionThreshold(member.getStats())) {
                    lowCrStrength += memberStrength;
                }
                if (!member.isFighterWing() || cr > 0.1F) {
                    allNoFighters = false;
                }
            }
        }

        this.ssoptimizer$cachedOwnStrength = ownStrength;
        this.ssoptimizer$cachedLowCrStrength = lowCrStrength;
        this.ssoptimizer$cachedOwnFp = ownFp;
        this.ssoptimizer$cachedAllCiv = allCiv;
        this.ssoptimizer$cachedAllNoFighters = allNoFighters;
        this.ssoptimizer$ownStrengthFrame = cacheable ? frame : -1L;
        if (cacheable) {
            this.ssoptimizer$ownStrengthVersion = version;
        }
    }

    @Override
    public float ssoptimizer$getCachedOwnStrength() {
        return this.ssoptimizer$cachedOwnStrength;
    }

    @Override
    public float ssoptimizer$getCachedLowCrStrength() {
        return this.ssoptimizer$cachedLowCrStrength;
    }

    @Override
    public float ssoptimizer$getCachedOwnFp() {
        return this.ssoptimizer$cachedOwnFp;
    }

    @Override
    public boolean ssoptimizer$isCachedAllCiv() {
        return this.ssoptimizer$cachedAllCiv;
    }

    @Override
    public boolean ssoptimizer$isCachedAllNoFighters() {
        return this.ssoptimizer$cachedAllNoFighters;
    }

    @Override
    public void ssoptimizer$refreshOtherStrength(final long frame) {
        final FleetData data = this.fleetData;
        final List<FleetMember> members = data == null ? null : data.getMembers();
        final int version = ssoptimizer$membershipVersion(data);
        final boolean cacheable = this.getBattle() == null && version >= 0;
        if (ssoptimizer$isStrengthCacheFresh(
                this.ssoptimizer$otherStrengthFrame, this.ssoptimizer$otherStrengthVersion, frame, version, cacheable)) {
            return;
        }

        float otherStrength = 0.0F;
        float otherFp = 0.0F;
        if (members != null && !members.isEmpty()) {
            for (int i = 0, n = members.size(); i < n; i++) {
                final FleetMember member = members.get(i);
                if (!member.canBeDeployedForCombat()) {
                    continue;
                }
                if (!member.isCivilian()) {
                    otherFp += member.getFleetPointCost();
                }
                otherStrength += Misc.getMemberStrength(member, true, true, false);
            }
        }

        this.ssoptimizer$cachedOtherStrength = otherStrength;
        this.ssoptimizer$cachedOtherFp = otherFp;
        this.ssoptimizer$otherStrengthFrame = cacheable ? frame : -1L;
        if (cacheable) {
            this.ssoptimizer$otherStrengthVersion = version;
        }
    }

    @Override
    public float ssoptimizer$getCachedOtherStrength() {
        return this.ssoptimizer$cachedOtherStrength;
    }

    @Override
    public float ssoptimizer$getCachedOtherFp() {
        return this.ssoptimizer$cachedOtherFp;
    }

    @Override
    public void ssoptimizer$invalidateFleetCaches() {
        this.ssoptimizer$ownStrengthFrame = -1L;
        this.ssoptimizer$otherStrengthFrame = -1L;
        this.ssoptimizer$countsCacheValid = false;
    }

    @Inject(method = GameMixinSignatures.CampaignFleet.UPDATE_COUNTS,
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$reuseCachedMemberCounts(final CallbackInfo ci) {
        final FleetData data = this.fleetData;
        if (data == null) {
            this.ssoptimizer$countsCacheValid = false;
            return;
        }
        // 必须先调用 getMembers() 让内部 syncIfNeeded() 完成同步，再采样版本号。
        final List<FleetMember> members = data.getMembers();
        final int membershipVersion = ssoptimizer$membershipVersion(data);
        final int memberCount = members.size();
        final boolean player = this.isPlayerFleet();
        final long sensorSignature = ssoptimizer$computeSensorSignature(members, player);

        if (this.ssoptimizer$countsCacheValid
                && membershipVersion >= 0
                && this.ssoptimizer$lastMembershipVersion == membershipVersion
                && this.ssoptimizer$lastMemberCount == memberCount
                && this.ssoptimizer$lastSensorSignature == sensorSignature
                && this.ssoptimizer$lastIsPlayerFleet == player) {
            final float profile = this.stats.getSensorProfileMod().computeEffective(this.ssoptimizer$cachedBaseProfile);
            final float strength = this.stats.getSensorStrengthMod().computeEffective(this.ssoptimizer$cachedBaseStrength);
            final SectorEntityToken self = (SectorEntityToken) (Object) this;
            if (this.forceNoSensorProfileUpdate == null || !this.forceNoSensorProfileUpdate) {
                self.setSensorProfile(profile);
            }
            self.setSensorStrength(strength);
            ci.cancel();
            return;
        }

        this.ssoptimizer$preUpdateLargestShipSize = this.largestShipSize;
        this.ssoptimizer$lastMembershipVersion = membershipVersion;
        this.ssoptimizer$lastMemberCount = memberCount;
        this.ssoptimizer$lastSensorSignature = sensorSignature;
        this.ssoptimizer$lastIsPlayerFleet = player;
        this.ssoptimizer$countsCacheValid = false;
    }

    @Redirect(
            method = GameMixinSignatures.CampaignFleet.UPDATE_COUNTS,
            at = @At(value = "INVOKE",
                    target = "Lcom/fs/starfarer/api/combat/StatBonus;computeEffective(F)F",
                    ordinal = 0),
            remap = false)
    private float ssoptimizer$captureBaseSensorProfile(final StatBonus bonus, final float baseValue) {
        this.ssoptimizer$cachedBaseProfile = baseValue;
        return bonus.computeEffective(baseValue);
    }

    @Redirect(
            method = GameMixinSignatures.CampaignFleet.UPDATE_COUNTS,
            at = @At(value = "INVOKE",
                    target = "Lcom/fs/starfarer/api/combat/StatBonus;computeEffective(F)F",
                    ordinal = 1),
            remap = false)
    private float ssoptimizer$captureBaseSensorStrength(final StatBonus bonus, final float baseValue) {
        this.ssoptimizer$cachedBaseStrength = baseValue;
        return bonus.computeEffective(baseValue);
    }

    @Inject(method = GameMixinSignatures.CampaignFleet.UPDATE_COUNTS, at = @At("RETURN"), remap = false)
    private void ssoptimizer$markCountsCacheValid(final CallbackInfo ci) {
        // 原版 mostExpensiveShip 依赖前一次计算的 largestShipSize，尺寸变化时多保留一帧重算以保持一致。
        if (this.largestShipSize == this.ssoptimizer$preUpdateLargestShipSize
                && this.ssoptimizer$lastMembershipVersion >= 0) {
            this.ssoptimizer$countsCacheValid = true;
        }
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateCachesOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        ssoptimizer$invalidateFleetCaches();
    }

    @Inject(method = "clone()Lcom/fs/starfarer/campaign/fleet/CampaignFleet;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateCachesOnClone(final CallbackInfoReturnable<CampaignFleet> cir) {
        final CampaignFleet cloned = cir.getReturnValue();
        if (cloned != null && (Object) cloned != this && cloned instanceof CampaignFleetCacheBridge bridge) {
            bridge.ssoptimizer$invalidateFleetCaches();
        }
    }

    @Unique
    private static long ssoptimizer$computeSensorSignature(final List<FleetMember> members,
                                                           final boolean playerFleet) {
        long hash = 0x9E3779B97F4A7C15L;
        for (int i = 0, n = members.size(); i < n; i++) {
            final FleetMember member = members.get(i);
            final int profileGen = ((StatMutationBridge) member.getStats().getSensorProfile())
                    .ssoptimizer$getMutationGeneration();
            final int strengthGen = ((StatMutationBridge) member.getStats().getSensorStrength())
                    .ssoptimizer$getMutationGeneration();
            final int flags = (member.isMothballed() ? 1 : 0)
                    | (playerFleet && member.getVariant() != null
                    && member.getVariant().hasTag("ship_unique_signature") ? 2 : 0);
            hash = hash * 31L + System.identityHashCode(member);
            hash = hash * 31L + profileGen;
            hash = hash * 31L + strengthGen;
            hash = hash * 31L + flags;
        }
        return hash;
    }
}

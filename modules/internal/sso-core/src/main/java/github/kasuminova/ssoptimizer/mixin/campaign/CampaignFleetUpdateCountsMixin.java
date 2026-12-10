package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.FleetData;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.campaign.fleet.MutableFleetStats;
import github.kasuminova.ssoptimizer.common.campaign.FleetCountsCacheBridge;
import github.kasuminova.ssoptimizer.common.campaign.FleetMembershipVersionBridge;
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
public abstract class CampaignFleetUpdateCountsMixin implements FleetCountsCacheBridge {
    @Shadow
    private FleetData fleetData;
    @Shadow
    private MutableFleetStats stats;
    @Shadow
    private Boolean forceNoSensorProfileUpdate;
    @Shadow
    private transient ShipAPI.HullSize largestShipSize;

    @Shadow
    public abstract boolean isPlayerFleet();

    @Shadow
    public abstract void setSensorProfile(Float value);

    @Shadow
    public abstract void setSensorStrength(Float value);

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
        final int membershipVersion = data instanceof FleetMembershipVersionBridge bridge
                ? bridge.ssoptimizer$getMembershipVersion()
                : -1;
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
            if (this.forceNoSensorProfileUpdate == null || !this.forceNoSensorProfileUpdate) {
                this.setSensorProfile(profile);
            }
            this.setSensorStrength(strength);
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

    @Inject(method = GameMixinSignatures.CampaignFleet.UPDATE_COUNTS,
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$markCountsCacheValid(final CallbackInfo ci) {
        // 原版 mostExpensiveShip 依赖前一次计算的 largestShipSize，尺寸变化时多保留一帧重算以保持一致。
        if (this.largestShipSize == this.ssoptimizer$preUpdateLargestShipSize
                && this.ssoptimizer$lastMembershipVersion >= 0) {
            this.ssoptimizer$countsCacheValid = true;
        }
    }

    @Override
    public void ssoptimizer$invalidateCountsCache() {
        this.ssoptimizer$countsCacheValid = false;
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        this.ssoptimizer$countsCacheValid = false;
    }

    @Inject(method = "clone()Lcom/fs/starfarer/campaign/fleet/CampaignFleet;",
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateOnClone(final CallbackInfoReturnable<CampaignFleet> cir) {
        final CampaignFleet cloned = cir.getReturnValue();
        if (cloned != null && (Object) cloned != this && cloned instanceof FleetCountsCacheBridge bridge) {
            bridge.ssoptimizer$invalidateCountsCache();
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

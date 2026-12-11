package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.combat.CombatReadinessPlugin;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.FleetData;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.settings.StarfarerSettings;
import github.kasuminova.ssoptimizer.common.campaign.CampaignFleetStrengthCacheBridge;
import github.kasuminova.ssoptimizer.common.campaign.FleetMembershipVersionBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

@Mixin(targets = GameMixinSignatures.CampaignFleet.TARGET_CLASS, remap = false)
public abstract class CampaignFleetStrengthCacheMixin implements CampaignFleetStrengthCacheBridge {
    @Unique
    private static final long STRENGTH_CACHE_TTL_FRAMES = 12L;

    @Shadow
    private FleetData fleetData;

    @Shadow
    public abstract BattleAPI getBattle();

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

    @Override
    public void ssoptimizer$refreshOwnStrength(final long frame) {
        final FleetData data = this.fleetData;
        final List<FleetMember> members = data == null ? null : data.getMembers();
        final int version = data instanceof FleetMembershipVersionBridge bridge
                ? bridge.ssoptimizer$getMembershipVersion()
                : -1;
        final boolean cacheable = this.getBattle() == null && version >= 0;
        if (cacheable
                && this.ssoptimizer$ownStrengthFrame >= 0L
                && frame >= this.ssoptimizer$ownStrengthFrame
                && (frame - this.ssoptimizer$ownStrengthFrame) < STRENGTH_CACHE_TTL_FRAMES
                && this.ssoptimizer$ownStrengthVersion == version) {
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
        if (cacheable) {
            this.ssoptimizer$ownStrengthFrame = frame;
            this.ssoptimizer$ownStrengthVersion = version;
        } else {
            this.ssoptimizer$ownStrengthFrame = -1L;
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
        final int version = data instanceof FleetMembershipVersionBridge bridge
                ? bridge.ssoptimizer$getMembershipVersion()
                : -1;
        final boolean cacheable = this.getBattle() == null && version >= 0;
        if (cacheable
                && this.ssoptimizer$otherStrengthFrame >= 0L
                && frame >= this.ssoptimizer$otherStrengthFrame
                && (frame - this.ssoptimizer$otherStrengthFrame) < STRENGTH_CACHE_TTL_FRAMES
                && this.ssoptimizer$otherStrengthVersion == version) {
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
        if (cacheable) {
            this.ssoptimizer$otherStrengthFrame = frame;
            this.ssoptimizer$otherStrengthVersion = version;
        } else {
            this.ssoptimizer$otherStrengthFrame = -1L;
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
    public void ssoptimizer$invalidateStrengthCache() {
        this.ssoptimizer$ownStrengthFrame = -1L;
        this.ssoptimizer$otherStrengthFrame = -1L;
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateStrengthOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        ssoptimizer$invalidateStrengthCache();
    }

    @Inject(method = "clone()Lcom/fs/starfarer/campaign/fleet/CampaignFleet;",
            at = @At("RETURN"), remap = false)
    private void ssoptimizer$invalidateStrengthOnClone(final CallbackInfoReturnable<CampaignFleet> cir) {
        final CampaignFleet cloned = cir.getReturnValue();
        if (cloned != null && (Object) cloned != this && cloned instanceof CampaignFleetStrengthCacheBridge bridge) {
            bridge.ssoptimizer$invalidateStrengthCache();
        }
    }
}

package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.fleet.FleetData;
import github.kasuminova.ssoptimizer.common.campaign.FleetDataSyncGuard;
import github.kasuminova.ssoptimizer.common.campaign.FleetMembershipVersionBridge;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = GameClassNames.FLEET_DATA_DOTTED, remap = false)
public abstract class FleetDataOptMixin implements FleetMembershipVersionBridge {

    @Shadow
    private @Nullable CampaignFleet fleet;

    @Shadow
    private boolean           needsSync;
    @Shadow
    private transient boolean forceNoSync;

    @Unique
    private transient int ssoptimizer$membershipVersion;

    @Override
    public int ssoptimizer$getMembershipVersion() {
        return this.ssoptimizer$membershipVersion;
    }

    @Override
    public void ssoptimizer$bumpMembershipVersion() {
        this.ssoptimizer$membershipVersion++;
    }

    @Inject(
            method = {
                    "addFleetMember(ILcom/fs/starfarer/campaign/fleet/FleetMember;)V",
                    "addFleetMember(Lcom/fs/starfarer/campaign/fleet/FleetMember;)V",
                    "addFleetMember(Lcom/fs/starfarer/api/fleet/FleetMemberAPI;)V",
                    "removeFleetMember(Lcom/fs/starfarer/api/fleet/FleetMemberAPI;)V",
                    "removeFleetMemberAtIndex(I)V",
                    "removeFleetMemberAndCollapseSlot(Lcom/fs/starfarer/campaign/fleet/FleetMember;)V",
                    "removeFleetMemberAndDoNotCollapseSlot(Lcom/fs/starfarer/campaign/fleet/FleetMember;)V",
                    "insertFleetMemberAtIndex(Lcom/fs/starfarer/campaign/fleet/FleetMember;I)V",
                    "setFleetMemberAtIndex(Lcom/fs/starfarer/campaign/fleet/FleetMember;I)V",
                    "swapMembers(Lcom/fs/starfarer/campaign/fleet/FleetMember;Lcom/fs/starfarer/campaign/fleet/FleetMember;)V",
                    "clear()V",
                    "clear(Z)V",
                    "sort()V",
                    "sort(Lcom/fs/starfarer/api/combat/ShipAPI$HullSize;)V",
                    "sortToMatchOrder(Ljava/util/List;)V"
            },
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$bumpOnMemberMutation(final CallbackInfo ci) {
        this.ssoptimizer$membershipVersion++;
    }

    @Inject(method = "syncIfNeeded()V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$beforeSyncIfNeeded(final CallbackInfo ci) {
        FleetDataSyncGuard.detectStuckSync((FleetData) (Object) this, this.forceNoSync);
        if (!this.needsSync || this.forceNoSync) {
            return;
        }
        if (this.fleet != null && this.fleet.getStats() == null) {
            return;
        }
        this.ssoptimizer$membershipVersion++;
    }

    @Redirect(
            method = "syncIfNeeded()V",
            remap = false,
            at = @At(
                    value = "FIELD",
                    opcode = Opcodes.PUTFIELD,
                    target = "Lcom/fs/starfarer/campaign/fleet/FleetData;forceNoSync:Z"
            )
    )
    private void ssoptimizer$guardForceNoSyncWrite(final FleetData self, final boolean value) {
        FleetDataSyncGuard.recordForceNoSyncWrite(self, value);
        self.setForceNoSync(value);
    }

    @Inject(
            method = "addFleetMember(Ljava/lang/String;)Lcom/fs/starfarer/api/fleet/FleetMemberAPI;",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$bumpOnAddByVariantId(final String variantId,
                                                  final CallbackInfoReturnable<FleetMemberAPI> cir) {
        this.ssoptimizer$membershipVersion++;
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$bumpOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        this.ssoptimizer$membershipVersion++;
    }

    @Inject(
            method = "clone()Lcom/fs/starfarer/campaign/fleet/FleetData;",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$bumpOnClone(final CallbackInfoReturnable<FleetData> cir) {
        final FleetData cloned = cir.getReturnValue();
        if (cloned != null && (Object) cloned != this && cloned instanceof FleetMembershipVersionBridge bridge) {
            bridge.ssoptimizer$bumpMembershipVersion();
        }
    }

}

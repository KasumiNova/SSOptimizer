package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.campaign.fleet.CampaignFleetMemberView;
import com.fs.starfarer.campaign.fleet.FleetMember;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignEngineGlowBatcher;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignWeaponRenderHelper;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Color;

@Mixin(CampaignFleetMemberView.class)
public abstract class CampaignFleetMemberViewRenderOptMixin {
    @Inject(method = GameMixinSignatures.CampaignFleetMemberView.RENDER_SINGLE,
            at = @At("HEAD"), remap = false)
    private void ssoptimizer$recordShipRenderOffset(final float x,
                                                    final float y,
                                                    final float lightAngle,
                                                    final Color lightColor,
                                                    final float alphaMult,
                                                    final float lightFactor,
                                                    final CallbackInfo ci) {
        CampaignEngineGlowBatcher.setCurrentShipOffset(x, y);
    }

    @Inject(method = GameMixinSignatures.CampaignFleetMemberView.RENDER_WEAPONS,
            at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$renderWeaponsCached(final FleetMember member,
                                                        final float x,
                                                        final float y,
                                                        final float facing,
                                                        final float scaleMult,
                                                        final float alphaMult,
                                                        final boolean renderAll,
                                                        final CallbackInfo ci) {
        if (CampaignWeaponRenderHelper.tryRenderWeaponsCached(
                member, x, y, facing, scaleMult, alphaMult, renderAll)) {
            ci.cancel();
        }
    }
}

package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.campaign.fleet.CampaignFleetView;
import github.kasuminova.ssoptimizer.common.render.campaign.CampaignEngineGlowBatcher;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CampaignFleetView.class)
public abstract class CampaignFleetViewRenderOptMixin {
    @Unique
    private transient boolean ssoptimizer$reenteringRender;

    @Inject(method = GameMixinSignatures.CampaignFleetView.RENDER,
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$wrapEngineGlowBatch(final float alphaMult, final CallbackInfo ci) {
        if (this.ssoptimizer$reenteringRender) {
            return;
        }
        this.ssoptimizer$reenteringRender = true;
        CampaignEngineGlowBatcher.beginFleetBatch();
        boolean completed = false;
        try {
            ((CampaignFleetView) (Object) this).render(alphaMult);
            completed = true;
        } finally {
            this.ssoptimizer$reenteringRender = false;
            if (completed) {
                CampaignEngineGlowBatcher.endFleetBatch();
            } else {
                CampaignEngineGlowBatcher.abortFleetBatch();
            }
        }
        ci.cancel();
    }
}

package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.common.campaign.CampaignFrameClock;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = GameMixinSignatures.CampaignEngine.TARGET_CLASS, remap = false)
public abstract class CampaignEngineFrameMixin {
    @Inject(method = GameMixinSignatures.CampaignEngine.ADVANCE, at = @At("HEAD"), remap = false)
    private void ssoptimizer$advanceCampaignFrame(final float amount,
                                                  final InputEventList input,
                                                  final CallbackInfo ci) {
        CampaignFrameClock.advanceFrame();
    }

    @Inject(method = GameMixinSignatures.CampaignEngine.READ_RESOLVE, at = @At("RETURN"), remap = false)
    private void ssoptimizer$advanceFrameOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        // 读档后推进大步长，确保所有短帧窗口缓存立即失效。
        CampaignFrameClock.advanceFrameBy(1024L);
    }
}

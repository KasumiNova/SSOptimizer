package github.kasuminova.ssoptimizer.mixin.econ;

import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = GameMixinSignatures.BaseIndustry.TARGET_CLASS, remap = false)
public abstract class BaseIndustryDisruptedMixin {
    @Shadow
    protected MarketAPI market;

    @Inject(method = "isDisrupted()Z", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$shortCircuitEmptyMemory(final CallbackInfoReturnable<Boolean> cir) {
        if (this.market == null) {
            cir.setReturnValue(false);
            return;
        }
        final MemoryAPI memory = this.market.getMemoryWithoutUpdate();
        if (memory == null || memory.isEmpty()) {
            cir.setReturnValue(false);
        }
    }
}

package github.kasuminova.ssoptimizer.mixin.combat;

import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.awt.Color;
import java.util.Map;

@Mixin(targets = GameClassNames.COLOR_SHIFTER_DOTTED, remap = false)
public abstract class ColorShifterFastAdvanceMixin {

    @Shadow
    private Color base;

    @Shadow
    private Color curr;

    @Shadow
    private Map<Object, ?> data;

    @Inject(method = "advance(F)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$skipEmptyAdvance(final float amount, final CallbackInfo ci) {
        if (this.data != null && this.data.isEmpty()) {
            this.curr = this.base;
            ci.cancel();
        }
    }

}

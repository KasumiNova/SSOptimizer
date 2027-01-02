package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.graphics.font.BitmapFontRenderer;
import github.kasuminova.ssoptimizer.common.frame.FpsDisplayState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameClassNames.FPS_DISPLAY_DOTTED, remap = false)
public abstract class FPSDisplayMixin {

    @Shadow
    private BitmapFontRenderer fontRenderer;

    @Shadow
    private int fps;

    @Shadow
    private int idlePercent;

    @Unique
    private @Nullable FpsDisplayState ssoptimizer$state;

    @Unique
    private FpsDisplayState ssoptimizer$state() {
        FpsDisplayState state = this.ssoptimizer$state;
        if (state == null) {
            state = new FpsDisplayState();
            this.ssoptimizer$state = state;
        }
        return state;
    }

    @Inject(method = "<init>()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$initDualIdleHudText(final CallbackInfo ci) {
        final FpsDisplayState state = new FpsDisplayState();
        this.ssoptimizer$state = state;
        if (this.fontRenderer != null) {
            this.fontRenderer.setText(state.hudText());
        }
    }

    @Inject(method = "update(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$updateDualIdleMetrics(final float ignoredVanillaIdleSeconds, final CallbackInfo ci) {
        final FpsDisplayState state = ssoptimizer$state();
        if (state.recordFrameNow()) {
            this.fps = state.fps();
            this.idlePercent = state.logicIdlePercent();
            if (this.fontRenderer != null) {
                this.fontRenderer.setText(state.hudText());
            }
        }
        ci.cancel();
    }

    @Inject(method = "render(FF)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$renderDualIdleHud(final float x, final float y, final CallbackInfo ci) {
        this.fontRenderer.setPosition(x, y);
        this.fontRenderer.setText(ssoptimizer$state().hudText());
        this.fontRenderer.render();
        ci.cancel();
    }

}

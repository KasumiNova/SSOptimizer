package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.graphics.font.BitmapFontRenderer;
import github.kasuminova.ssoptimizer.common.frame.FrameIdleSampler;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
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
    private FrameIdleSampler ssoptimizer$idleSampler;

    @Unique
    private String ssoptimizer$hudText;

    @Inject(method = "<init>()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$initDualIdleHudText(final CallbackInfo ci) {
        this.ssoptimizer$idleSampler = new FrameIdleSampler();
        this.ssoptimizer$hudText = FrameIdleSampler.formatHudText(0, 0, 0);
        if (this.fontRenderer != null) {
            this.fontRenderer.setText(this.ssoptimizer$hudText);
        }
    }

    @Inject(method = "update(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$updateDualIdleMetrics(final float ignoredVanillaIdleSeconds, final CallbackInfo ci) {
        if (this.ssoptimizer$idleSampler.recordFrameNow()) {
            this.fps = this.ssoptimizer$idleSampler.fps();
            this.idlePercent = this.ssoptimizer$idleSampler.logicIdlePercent();
            this.ssoptimizer$hudText = FrameIdleSampler.formatHudText(
                    this.fps,
                    this.idlePercent,
                    this.ssoptimizer$idleSampler.renderIdlePercent()
            );
            if (this.fontRenderer != null) {
                this.fontRenderer.setText(this.ssoptimizer$hudText);
            }
        }
        ci.cancel();
    }

    @Inject(method = "render(FF)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$renderDualIdleHud(final float x, final float y, final CallbackInfo ci) {
        this.fontRenderer.setPosition(x, y);
        this.fontRenderer.setText(this.ssoptimizer$hudText);
        this.fontRenderer.render();
        ci.cancel();
    }
}

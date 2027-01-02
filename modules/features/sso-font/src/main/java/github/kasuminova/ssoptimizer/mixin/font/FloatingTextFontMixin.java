package github.kasuminova.ssoptimizer.mixin.font;

import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.starfarer.renderers.FloatingText;
import github.kasuminova.ssoptimizer.common.font.FloatingTextFont;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = FloatingText.class, remap = false)
public abstract class FloatingTextFontMixin {

    @Shadow
    private BitmapFontRenderer fontRenderer;

    @Shadow
    private float zoom;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void ssoptimizer$markFont(final CallbackInfo ci) {
        ((FloatingTextFont) fontRenderer).ssoptimizer$useFloatingGlyphs();
    }

    @Redirect(
            method = "render(F)V",
            at = @At(value = "INVOKE", target = "Lcom/fs/graphics/font/BitmapFontRenderer;setAlpha(F)V", ordinal = 0),
            remap = false
    )
    private void ssoptimizer$skipOverwrittenWeaponStatusAlpha(final BitmapFontRenderer renderer, final float alpha) {
        if (this.zoom <= 0.0f) {
            renderer.setAlpha(alpha);
        }
    }

    @Redirect(
            method = "render(F)V",
            at = @At(value = "INVOKE", target = "Lcom/fs/graphics/font/BitmapFontRenderer;setAlpha(F)V", ordinal = 2),
            remap = false
    )
    private void ssoptimizer$skipOverwrittenDamageAlpha(final BitmapFontRenderer renderer, final float alpha) {
        if (this.zoom <= 0.0f) {
            renderer.setAlpha(alpha);
        }
    }

}

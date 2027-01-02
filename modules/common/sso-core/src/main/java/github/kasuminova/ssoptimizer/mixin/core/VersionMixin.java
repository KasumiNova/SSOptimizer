package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import github.kasuminova.ssoptimizer.common.runtime.SsoVersion;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameClassNames.VERSION_DOTTED, remap = false)
public abstract class VersionMixin {

    @Shadow
    private static BitmapFontRenderer renderer;

    @Inject(method = "<init>()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$appendSsoVersionText(final CallbackInfo ci) {
        if (renderer == null) {
            return;
        }
        final String baseText = renderer.getText();
        final String resolvedBase;
        if (baseText != null && !baseText.isBlank()) {
            resolvedBase = baseText;
        } else {
            final SettingsAPI settings = Global.getSettings();
            resolvedBase = settings != null ? settings.getVersionString() : "";
        }
        renderer.setText(SsoVersion.formatGameVersion(resolvedBase));
    }

    @ModifyArg(
            method = "render()V",
            at = @At(value = "INVOKE", target = GameMixinSignatures.BitmapFontRenderer.GET_TEXT_WIDTH_TARGET),
            index = 0,
            remap = false
    )
    private static String ssoptimizer$measureExpandedVersionWidth(final String originalText) {
        if (renderer != null) {
            final String currentText = renderer.getText();
            if (currentText != null && !currentText.isBlank()) {
                return currentText;
            }
        }
        return SsoVersion.formatGameVersion(originalText);
    }

}

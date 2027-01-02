package github.kasuminova.ssoglib.mixin;

import github.kasuminova.ssoglib.pipeline.PostProcessTracker;
import org.dark.shaders.post.PostProcessShader;
import org.dark.shaders.util.GraphicsLibSettings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = PostProcessShader.class, remap = false)
public abstract class PostProcessShaderMixin {

    @Unique
    private static final PostProcessTracker ssoGlib$tracker = new PostProcessTracker();

    @Inject(method = "<init>", at = @At("RETURN"))
    private void ssoGlib$onInit(CallbackInfo ci) {
        ssoGlib$tracker.resetDefaults(GraphicsLibSettings.colorBlindnessMode());
    }

    @Inject(method = "setDefaultSettings", at = @At("RETURN"))
    private void ssoGlib$onResetDefaults(CallbackInfo ci) {
        ssoGlib$tracker.resetDefaults(GraphicsLibSettings.colorBlindnessMode());
    }

    @Inject(method = "draw", at = @At("HEAD"), cancellable = true)
    private void ssoGlib$skipIdentityPass(boolean post, CallbackInfo ci) {
        if (ssoGlib$tracker.isIdentity(post)) {
            ci.cancel();
        }
    }

    @Inject(method = "setHueShift", at = @At("RETURN"))
    private static void ssoGlib$trackHueShift(boolean post, float degrees, CallbackInfo ci) {
        ssoGlib$tracker.setHueShift(post, degrees);
    }

    @Inject(method = "setSaturation", at = @At("RETURN"))
    private static void ssoGlib$trackSaturation(boolean post, float amount, CallbackInfo ci) {
        ssoGlib$tracker.setSaturation(post, amount);
    }

    @Inject(method = "setLightness", at = @At("RETURN"))
    private static void ssoGlib$trackLightness(boolean post, float amount, CallbackInfo ci) {
        ssoGlib$tracker.setLightness(post, amount);
    }

    @Inject(method = "setContrast", at = @At("RETURN"))
    private static void ssoGlib$trackContrast(boolean post, float amount, CallbackInfo ci) {
        ssoGlib$tracker.setContrast(post, amount);
    }

    @Inject(method = "setNoise", at = @At("RETURN"))
    private static void ssoGlib$trackNoise(boolean post, float amount, CallbackInfo ci) {
        ssoGlib$tracker.setNoise(post, amount);
    }

    @Inject(method = "setScanLines", at = @At("RETURN"))
    private static void ssoGlib$trackScanLines(boolean post, float amount, int interval, int width, CallbackInfo ci) {
        ssoGlib$tracker.setScanLines(post, amount);
    }

    @Inject(method = "useExponentialDarkness", at = @At("RETURN"))
    private static void ssoGlib$trackExpDarkness(boolean post, boolean value, CallbackInfo ci) {
        ssoGlib$tracker.setExpDarkness(post, value);
    }

    @Inject(method = "useExponentialDesaturation", at = @At("RETURN"))
    private static void ssoGlib$trackExpDesaturation(boolean post, boolean value, CallbackInfo ci) {
        ssoGlib$tracker.setExpDesaturation(post, value);
    }

    @Inject(method = "setRedHSL", at = @At("RETURN"))
    private static void ssoGlib$trackRed(boolean post, float hue, float saturation, float lightness, CallbackInfo ci) {
        ssoGlib$tracker.setColorHsl(post, PostProcessTracker.BAND_RED, hue, saturation, lightness);
    }

    @Inject(method = "setYellowHSL", at = @At("RETURN"))
    private static void ssoGlib$trackYellow(boolean post, float hue, float saturation, float lightness, CallbackInfo ci) {
        ssoGlib$tracker.setColorHsl(post, PostProcessTracker.BAND_YELLOW, hue, saturation, lightness);
    }

    @Inject(method = "setGreenHSL", at = @At("RETURN"))
    private static void ssoGlib$trackGreen(boolean post, float hue, float saturation, float lightness, CallbackInfo ci) {
        ssoGlib$tracker.setColorHsl(post, PostProcessTracker.BAND_GREEN, hue, saturation, lightness);
    }

    @Inject(method = "setTealHSL", at = @At("RETURN"))
    private static void ssoGlib$trackTeal(boolean post, float hue, float saturation, float lightness, CallbackInfo ci) {
        ssoGlib$tracker.setColorHsl(post, PostProcessTracker.BAND_TEAL, hue, saturation, lightness);
    }

    @Inject(method = "setBlueHSL", at = @At("RETURN"))
    private static void ssoGlib$trackBlue(boolean post, float hue, float saturation, float lightness, CallbackInfo ci) {
        ssoGlib$tracker.setColorHsl(post, PostProcessTracker.BAND_BLUE, hue, saturation, lightness);
    }

    @Inject(method = "setMagentaHSL", at = @At("RETURN"))
    private static void ssoGlib$trackMagenta(boolean post, float hue, float saturation, float lightness, CallbackInfo ci) {
        ssoGlib$tracker.setColorHsl(post, PostProcessTracker.BAND_MAGENTA, hue, saturation, lightness);
    }

}

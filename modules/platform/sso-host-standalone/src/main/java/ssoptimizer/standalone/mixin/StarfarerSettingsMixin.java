package ssoptimizer.standalone.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ssoptimizer.standalone.host.StandaloneStage;

@Mixin(targets = "com.fs.starfarer.settings.StarfarerSettings", remap = false)
public abstract class StarfarerSettingsMixin {

    @Inject(method = "setScreenScaleMultAndAASamples(FI)V", at = @At("HEAD"))
    private static void ssoptimizer$recordDisplayPrefs(float screenScaleMult, int aaSamples, CallbackInfo ci) {
        if (StandaloneStage.isLauncherActive()) {
            StandaloneStage.recordDisplayPrefs(screenScaleMult, aaSamples);
        }
    }

}

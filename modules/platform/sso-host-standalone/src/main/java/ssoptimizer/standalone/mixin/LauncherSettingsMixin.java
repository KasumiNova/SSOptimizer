package ssoptimizer.standalone.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ssoptimizer.standalone.host.DisplayPrefsSource;
import ssoptimizer.standalone.host.StandaloneStage;

@Mixin(targets = "com.fs.starfarer.launcher.LauncherSettings", remap = false)
public abstract class LauncherSettingsMixin implements DisplayPrefsSource {

    @Shadow
    public abstract float getScreenScale();

    @Shadow
    public abstract int getNumAASamples();

    @Override
    public float ssoptimizer$readScreenScale() {
        return getScreenScale();
    }

    @Override
    public int ssoptimizer$readAASamples() {
        return getNumAASamples();
    }

    @Inject(method = "<init>()V", at = @At("TAIL"))
    private void ssoptimizer$bindDisplayPrefsSource(CallbackInfo ci) {
        if (StandaloneStage.isLauncherActive()) {
            StandaloneStage.bindDisplayPrefsSource(this);
        }
    }

    @Inject(method = "setString(Ljava/lang/String;Ljava/lang/String;)V", at = @At("TAIL"))
    private void ssoptimizer$syncDisplayPrefs(String key, String value, CallbackInfo ci) {
        if (!StandaloneStage.isLauncherActive()) {
            return;
        }
        if ("screenScale".equals(key)) {
            StandaloneStage.recordScreenScale(getScreenScale());
        } else if ("numAASamples".equals(key)) {
            StandaloneStage.recordAASamples(getNumAASamples());
        }
    }

}

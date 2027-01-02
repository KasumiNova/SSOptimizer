package ssoptimizer.standalone.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ssoptimizer.standalone.host.StandaloneStage;

@Mixin(targets = "com.fs.starfarer.launcher.opengl.GLSettings", remap = false)
public abstract class GLSettingsMixin {

    @Inject(
            method = "shouldRestartOnLaunch(ZLcom/fs/starfarer/launcher/opengl/GLSettings;)Z",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void ssoptimizer$disableSelfRestartOnLaunch(CallbackInfoReturnable<Boolean> cir) {
        if (StandaloneStage.isLauncherActive()) {
            cir.setReturnValue(false);
        }
    }

}

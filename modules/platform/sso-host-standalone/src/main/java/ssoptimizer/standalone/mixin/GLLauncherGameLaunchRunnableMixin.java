package ssoptimizer.standalone.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ssoptimizer.standalone.host.StandaloneStage;

@Mixin(targets = "com.fs.starfarer.launcher.opengl.GLLauncher$GameLaunchRunnable", remap = false)
public abstract class GLLauncherGameLaunchRunnableMixin {

    @Inject(
            method = "run()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/StarfarerLauncher;<init>(Z)V",
                    shift = At.Shift.BEFORE
            )
    )
    private void ssoptimizer$markLauncherRestartPending(CallbackInfo ci) {
        StandaloneStage.markLauncherRestartPending();
    }

    @Inject(method = "run()V", at = @At("TAIL"))
    private void ssoptimizer$exitOnLauncherClose(CallbackInfo ci) {
        if (StandaloneStage.isLauncherActive()
                && !StandaloneStage.isLaunchPending()
                && !StandaloneStage.consumeLauncherRestartPending()) {
            StandaloneStage.exitLauncher();
        }
    }

}

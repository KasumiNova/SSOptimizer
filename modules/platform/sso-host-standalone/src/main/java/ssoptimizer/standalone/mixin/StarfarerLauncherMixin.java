package ssoptimizer.standalone.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ssoptimizer.standalone.host.StandaloneStage;

@Mixin(targets = "com.fs.starfarer.StarfarerLauncher", remap = false)
public abstract class StarfarerLauncherMixin {
    @Inject(method = "actionPerformed(Ljava/awt/event/ActionEvent;)V", at = @At("HEAD"))
    private void ssoptimizer$markLaunchPending(CallbackInfo ci) {
        if (StandaloneStage.isLauncherActive()) {
            StandaloneStage.markLaunchPending();
        }
    }

    @Inject(method = "launchGame(ZZLjava/lang/String;Ljava/lang/String;)V", at = @At("HEAD"), cancellable = true)
    private static void ssoptimizer$handoffLaunch(boolean fullscreen, boolean sound, String width, String height,
                                                  CallbackInfo ci) {
        if (StandaloneStage.isLauncherStage()) {
            StandaloneStage.handoffLaunch(fullscreen, sound, width, height);
            ci.cancel();
            return;
        }
        if (StandaloneStage.isUnifiedStage()) {
            if (StandaloneStage.shouldRestartForModChange()) {
                StandaloneStage.handoffLaunch(fullscreen, sound, width, height);
                ci.cancel();
            } else {
                StandaloneStage.enterInProcessGame();
            }
        }
    }

    @Inject(
            method = "<init>(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/lang/System;setProperty(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                    ordinal = 0
            )
    )
    private void ssoptimizer$handoffRestart(boolean recreate, CallbackInfo ci) {
        if (recreate && StandaloneStage.isLauncherStage()) {
            StandaloneStage.handoffRestart();
        }
    }

    @ModifyExpressionValue(
            method = "<init>(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/settings/StarfarerSettings;getFloatWithDefault(Ljava/lang/String;F)F",
                    ordinal = 0
            )
    )
    private float ssoptimizer$recordForceAspectRatio(float forceAspectRatio) {
        StandaloneStage.recordForceAspectRatio(forceAspectRatio);
        return forceAspectRatio;
    }

    @ModifyExpressionValue(
            method = "<init>(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/launcher/LauncherSettings;isSerialValid()Z",
                    ordinal = 0
            )
    )
    private boolean ssoptimizer$detectUnactivated(boolean valid) {
        if (!valid && (StandaloneStage.isGameStage()
                || (StandaloneStage.isUnifiedStage() && !StandaloneStage.isLauncherActive()))) {
            StandaloneStage.handoffUnactivated();
        }
        return valid;
    }
}

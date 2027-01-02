package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.combat.CombatMain;
import github.kasuminova.ssoptimizer.common.loading.sound.SoundShutdownState;
import github.kasuminova.ssoptimizer.common.loading.sound.StartupSoundLoadScheduler;
import github.kasuminova.ssoptimizer.common.loading.spec.DeferredScriptLoadCoordinator;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.lwjgl.openal.AL;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameMixinSignatures.MusicManager.TARGET_CLASS, remap = false)
public abstract class MusicManagerShutdownMixin {

    @Shadow
    private static Thread musicThread;

    @Inject(method = GameMixinSignatures.MusicManager.STOP_ALL_LOOPS, at = @At("TAIL"), remap = false)
    private static void ssoptimizer$markShuttingDownAndInterruptPoller(CallbackInfo ci) {
        SoundShutdownState.markShuttingDown();
        StartupSoundLoadScheduler.abortStartupSession();
        DeferredScriptLoadCoordinator.abortLoadingSession();
        Thread thread = musicThread;
        if (thread != null) {
            thread.interrupt();
        }
    }

    @Inject(
            method = GameMixinSignatures.MusicManager.RESUME_CURRENT_MUSIC,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private static void ssoptimizer$skipResumeDuringShutdown(CallbackInfo ci) {
        if (CombatMain.AL_DESTROYED || SoundShutdownState.isShuttingDown() || !AL.isCreated()) {
            ci.cancel();
        }
    }

}

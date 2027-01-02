package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.loading.sound.SoundShutdownState;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = GameMixinSignatures.SoundMusicManager.TARGET_CLASS, remap = false)
public abstract class SoundMusicShutdownMixin {

    @Inject(method = GameMixinSignatures.SoundMusicManager.SHUTDOWN, at = @At("HEAD"), remap = false)
    private void ssoptimizer$markSoundShuttingDown(int fadeOutMs, CallbackInfo ci) {
        SoundShutdownState.markShuttingDown();
    }

}

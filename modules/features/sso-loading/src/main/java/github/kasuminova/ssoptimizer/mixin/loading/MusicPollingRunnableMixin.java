package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.combat.CombatMain;
import github.kasuminova.ssoptimizer.common.loading.sound.SoundShutdownState;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 音乐轮询线程在原版实现中捕获 InterruptedException 后会继续死循环；进入停机阶段后立即退出循环。
 */
@Mixin(targets = GameMixinSignatures.MusicPollingRunnable.TARGET_CLASS, remap = false)
public abstract class MusicPollingRunnableMixin {

    @Inject(
            method = GameMixinSignatures.MusicPollingRunnable.RUN,
            at = @At(
                    value = "INVOKE",
                    target = GameMixinSignatures.MusicPollingRunnable.IS_MUSIC_ENABLED_TARGET,
                    ordinal = 0,
                    shift = At.Shift.BEFORE
            ),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$exitPollingLoopOnShutdown(CallbackInfo ci) {
        if (CombatMain.AL_DESTROYED || SoundShutdownState.isShuttingDown()) {
            ci.cancel();
        }
    }

}

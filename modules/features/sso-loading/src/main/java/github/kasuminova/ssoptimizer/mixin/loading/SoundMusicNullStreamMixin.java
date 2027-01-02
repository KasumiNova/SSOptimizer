package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import sound.StreamingAudioSource;

/**
 * 音频停机并发释放 stream 后，拦截 isDone() 对 stream.isFinished() 的调用，使判空与解引用绑定到同一次字段读取。
 */
@Mixin(targets = GameMixinSignatures.SoundMusic.TARGET_CLASS, remap = false)
public abstract class SoundMusicNullStreamMixin {

    @Redirect(
            method = GameMixinSignatures.SoundMusic.IS_DONE,
            at = @At(value = "INVOKE", target = GameMixinSignatures.SoundMusic.STREAM_IS_FINISHED_TARGET),
            remap = false
    )
    private boolean ssoptimizer$guardNullStreamFinished(StreamingAudioSource stream) {
        return stream == null || stream.isFinished();
    }

}

package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.loading.sound.NativeOggDecoder;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import sound.OggData;
import sound.OggDecoder;

import java.io.IOException;
import java.io.InputStream;

@Mixin(targets = GameMixinSignatures.OggDecoder.TARGET_CLASS)
public abstract class OggDecoderMixin {

    @Unique
    private static final ThreadLocal<Boolean> ssoptimizer$bypassNative = ThreadLocal.withInitial(() -> Boolean.FALSE);

    @Inject(method = GameMixinSignatures.OggDecoder.DECODE, at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$decodeWithNativeVorbis(final InputStream inputStream,
                                                    final CallbackInfoReturnable<OggData> cir)
            throws IOException {
        if (inputStream == null
                || Boolean.TRUE.equals(ssoptimizer$bypassNative.get())
                || !SsoConfig.getBoolean(SsoConfigSchema.LOADING_PARALLEL_SOUND)) {
            return;
        }

        if (!NativeOggDecoder.isAvailable()) {
            cir.setReturnValue(NativeOggDecoder.decodeVanillaSynchronized(
                    inputStream, this::ssoptimizer$invokeVanillaDecode));
            return;
        }

        cir.setReturnValue(NativeOggDecoder.decodeWithFallback(inputStream, this::ssoptimizer$invokeVanillaDecode));
    }

    @Unique
    private OggData ssoptimizer$invokeVanillaDecode(final InputStream stream) throws IOException {
        ssoptimizer$bypassNative.set(Boolean.TRUE);
        try {
            return ((OggDecoder) (Object) this).decode(stream);
        } finally {
            ssoptimizer$bypassNative.set(Boolean.FALSE);
        }
    }

}

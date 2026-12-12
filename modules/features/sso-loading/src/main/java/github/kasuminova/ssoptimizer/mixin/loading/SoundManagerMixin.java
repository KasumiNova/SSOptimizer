package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.loading.sound.SynchronizedSoundBufferMap;
import github.kasuminova.ssoptimizer.common.loading.spec.ParallelSoundLoadCoordinator;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.lwjgl.BufferUtils;
import org.lwjgl.openal.AL10;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import sound.Audio;
import sound.OggData;
import sound.OggDecoder;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.HashMap;

@Mixin(targets = GameMixinSignatures.SoundManager.TARGET_CLASS)
public abstract class SoundManagerMixin {
    @Unique
    private final Object ssoptimizer$bufferLock = new Object();

    @Shadow(remap = false)
    private boolean soundWorks;

    @Shadow(remap = false)
    private boolean initialized;

    @Shadow(remap = false)
    private HashMap<String, Integer> soundBufferMap;

    @Inject(method = "<init>()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$wrapSoundBufferMap(final CallbackInfo ci) {
        if (!(this.soundBufferMap instanceof SynchronizedSoundBufferMap)) {
            this.soundBufferMap = new SynchronizedSoundBufferMap(this.soundBufferMap, this.ssoptimizer$bufferLock);
        }
    }

    @Inject(method = GameMixinSignatures.SoundManager.LOAD_OBJECT_FAMILY, at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$reuseObjectFamilyBytes(final String resourcePath,
                                                    final CallbackInfoReturnable<Object> cir) {
        completeIfLoaded(cir, ParallelSoundLoadCoordinator.loadObjectFamily(this, resourcePath));
    }

    @Inject(method = GameMixinSignatures.SoundManager.LOAD_O00000_FAMILY, at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$reuseO00000FamilyBytes(final String resourcePath,
                                                    final CallbackInfoReturnable<Object> cir) {
        completeIfLoaded(cir, ParallelSoundLoadCoordinator.loadO00000Family(this, resourcePath));
    }

    @Inject(method = GameMixinSignatures.SoundManager.LOAD_O_ACCENT_FAMILY, at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$reuseOAccentFamilyBytes(final String resourcePath,
                                                     final CallbackInfoReturnable<Object> cir) {
        completeIfLoaded(cir, ParallelSoundLoadCoordinator.loadOAccentFamily(this, resourcePath));
    }

    /**
     * 无锁并发解码 OGG，仅在查询/写入 soundBufferMap 与提交 OpenAL buffer 时互斥，
     * 避免并发破坏 HashMap 或触发 OpenAL buffer 上传竞态，同时避免重复生成同一音效的 OpenAL buffer。
     */
    @Inject(method = GameMixinSignatures.SoundManager.LOAD_O00000_FAMILY_FROM_STREAM,
            at = @At("HEAD"), remap = false)
    private void ssoptimizer$prepareOggBufferConcurrently(final String resourcePath,
                                                          final InputStream inputStream,
                                                          final CallbackInfoReturnable<Audio> cir) throws IOException {
        if (!this.soundWorks || !this.initialized
                || !SsoConfig.getBoolean(SsoConfigSchema.LOADING_PARALLEL_SOUND)) {
            return;
        }
        if (this.soundBufferMap.get(resourcePath) != null) {
            return;
        }

        final OggData oggData;
        try {
            oggData = new OggDecoder().decode(inputStream);
        } catch (final Exception e) {
            throw new IOException("Unable to load: " + resourcePath, e);
        }

        synchronized (this.ssoptimizer$bufferLock) {
            if (this.soundBufferMap.get(resourcePath) != null) {
                return;
            }
            IntBuffer bufferIds = null;
            boolean generated = false;
            try {
                bufferIds = BufferUtils.createIntBuffer(1);
                AL10.alGenBuffers(bufferIds);
                generated = true;
                final int bufferId = bufferIds.get(0);
                final int format = oggData.channels > 1 ? AL10.AL_FORMAT_STEREO16 : AL10.AL_FORMAT_MONO16;
                AL10.alBufferData(bufferId, format, oggData.data, oggData.rate);
                this.soundBufferMap.put(resourcePath, bufferId);
            } catch (final Exception e) {
                if (generated) {
                    bufferIds.rewind();
                    try {
                        AL10.alDeleteBuffers(bufferIds);
                    } catch (final RuntimeException deleteError) {
                        e.addSuppressed(deleteError);
                    }
                }
                throw new IOException("Unable to load: " + resourcePath, e);
            }
        }
    }

    @Redirect(
            method = {
                    GameMixinSignatures.SoundManager.LOAD_OBJECT_FAMILY_FROM_STREAM,
                    GameMixinSignatures.SoundManager.LOAD_O_ACCENT_FAMILY_FROM_STREAM
            },
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/AL10;alGenBuffers(Ljava/nio/IntBuffer;)V"),
            remap = false
    )
    private void ssoptimizer$synchronizedAlGenBuffers(final IntBuffer buffers) {
        synchronized (this.ssoptimizer$bufferLock) {
            AL10.alGenBuffers(buffers);
        }
    }

    @Redirect(
            method = {
                    GameMixinSignatures.SoundManager.LOAD_OBJECT_FAMILY_FROM_STREAM,
                    GameMixinSignatures.SoundManager.LOAD_O_ACCENT_FAMILY_FROM_STREAM
            },
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/AL10;alBufferData(IILjava/nio/ByteBuffer;I)V"),
            remap = false
    )
    private void ssoptimizer$synchronizedAlBufferData(final int buffer,
                                                      final int format,
                                                      final ByteBuffer data,
                                                      final int freq) {
        synchronized (this.ssoptimizer$bufferLock) {
            AL10.alBufferData(buffer, format, data, freq);
        }
    }

    private static void completeIfLoaded(final CallbackInfoReturnable<Object> cir,
                                         final Object loaded) {
        if (loaded != null) {
            cir.setReturnValue(loaded);
        }
    }
}

package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.loading.ResourceLoaderState;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceIndex;
import github.kasuminova.ssoptimizer.common.loading.sound.StartupSoundLoadScheduler;
import github.kasuminova.ssoptimizer.common.loading.spec.JaninoScriptCompilerCoordinator;
import github.kasuminova.ssoptimizer.common.loading.spec.ParallelSoundLoadCoordinator;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureConversionCache;
import github.kasuminova.ssoptimizer.common.logging.SoundMonoNoticeAggregator;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

@Mixin(targets = GameClassNames.RESOURCE_LOADER_STATE_DOTTED)
public abstract class ResourceLoaderStateMixin {
    @Unique
    private static final long SSOPTIMIZER$PROGRESS_RENDER_INTERVAL_NANOS = 33_333_333L;

    @Unique
    private final ReentrantLock ssoptimizer$queueLock = new ReentrantLock();

    @Unique
    private long ssoptimizer$lastProgressRenderNanos;

    @Inject(method = "init", at = @At("HEAD"), remap = false)
    private void ssoptimizer$beginAsyncStartupSounds(final Map<?, ?> session, final CallbackInfo ci) {
        ssoptimizer$lastProgressRenderNanos = 0L;
        StartupSoundLoadScheduler.beginStartupSession();
    }

    @Inject(method = "renderProgress(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$throttleProgressRender(final float progress, final CallbackInfo ci) {
        final long now = System.nanoTime();
        // 首帧与收尾帧必须绘制，中间按 30fps 节流，避免每加载单个资源就触发 Display.update 换帧阻塞。
        if (ssoptimizer$lastProgressRenderNanos != 0L
                && progress < 0.999f
                && (now - ssoptimizer$lastProgressRenderNanos) < SSOPTIMIZER$PROGRESS_RENDER_INTERVAL_NANOS) {
            ci.cancel();
            return;
        }
        ssoptimizer$lastProgressRenderNanos = now;
    }

    @Inject(method = "queueResource", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$beforeQueueResource(final ResourceLoaderState.ResourceType type,
                                                 final String path,
                                                 final int weight,
                                                 final CallbackInfo ci) {
        if (type == ResourceLoaderState.ResourceType.SOUND
                && StartupSoundLoadScheduler.trySubmitStartup(path)) {
            ci.cancel();
            return;
        }
        ssoptimizer$queueLock.lock();
    }

    @Inject(method = "queueResource", at = @At("RETURN"), remap = false)
    private void ssoptimizer$unlockQueue(final CallbackInfo ci) {
        if (ssoptimizer$queueLock.isHeldByCurrentThread()) {
            ssoptimizer$queueLock.unlock();
        }
    }

    @Inject(
            method = "init",
            at = @At(
                    value = "INVOKE",
                    target = GameMixinSignatures.ResourceLoaderState.IMPACT_SOUND_PLAYER_LOAD_SOUND_SETS_TARGET,
                    shift = At.Shift.BEFORE
            ),
            remap = false
    )
    private void ssoptimizer$awaitStartupSoundsBeforeImpactSets(final CallbackInfo ci) {
        StartupSoundLoadScheduler.awaitStartupSession();
    }

    @Inject(method = "init", at = @At("RETURN"), remap = false)
    private void ssoptimizer$markLoadingFinished(final CallbackInfo ci) {
        StartupSoundLoadScheduler.awaitStartupSession();
        RenderThreadMode.markLoadingFinished();
        SoundMonoNoticeAggregator.flushPending();
        ResourceIndex.releasePrefetchCache();
        TextureConversionCache.onLoadingFinished();
        JaninoScriptCompilerCoordinator.releaseInMemoryCache();
        ParallelSoundLoadCoordinator.releasePreloadCache();
    }
}

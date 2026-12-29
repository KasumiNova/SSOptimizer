package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.loading.ResourceLoaderState;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceIndex;
import github.kasuminova.ssoptimizer.common.loading.sound.StartupSoundLoadScheduler;
import github.kasuminova.ssoptimizer.common.loading.spec.JaninoScriptCompilerCoordinator;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.StartupFontTexturePreloader;
import github.kasuminova.ssoptimizer.common.logging.LoadingTraceContext;
import github.kasuminova.ssoptimizer.common.logging.SoundMonoNoticeAggregator;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import github.kasuminova.ssoptimizer.common.runtime.GameLoadingState;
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
        LoadingTraceContext.beginStartupSession();
        GameFrameTelemetry.beginRootLoadStage("RESOURCE_LOADER_INIT", "startup");
        StartupFontTexturePreloader.beginSession();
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
        if (type == ResourceLoaderState.ResourceType.FONT) {
            StartupFontTexturePreloader.registerQueuedFont(path);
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
        final SsoJfrEvents.SsoLoadStageEvent stage = GameFrameTelemetry.beginLoadStage("STARTUP_SOUND_AWAIT", "impact_sets");
        try {
            StartupSoundLoadScheduler.awaitStartupSession();
        } finally {
            GameFrameTelemetry.endLoadStage(stage, 0);
        }
    }

    @Inject(method = "init", at = @At("RETURN"), remap = false)
    private void ssoptimizer$markLoadingFinished(final CallbackInfo ci) {
        StartupSoundLoadScheduler.awaitStartupSession();
        GameFrameTelemetry.endActiveLoadStageIfAny();
        GameLoadingState.markLoadingFinished();
        SoundMonoNoticeAggregator.flushPending();
        ResourceIndex.releasePrefetchCache();
        // 延迟到图鉴加载完成且主菜单首帧就绪后再释放脚本内存缓存、LWJGL2 元数据与加载来源登记表。
        GameLoadingState.addTitleScreenReadyHook(JaninoScriptCompilerCoordinator::onTitleScreenReady);
        GameLoadingState.addTitleScreenReadyHook(LoadingTraceContext::endStartupSession);
    }
}

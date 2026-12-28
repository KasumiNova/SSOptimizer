package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import github.kasuminova.ssoptimizer.common.profiler.SsoProfiler;
import github.kasuminova.ssoptimizer.common.runtime.GameLoadingState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 采集战役与主菜单等 {@code BaseGameState} 主循环的逻辑帧边界、渲染/推进粗粒度工作区段与主动限帧休眠。
 */
@Mixin(targets = GameClassNames.BASE_GAME_STATE_DOTTED, remap = false)
public abstract class BaseGameStateFrameMixin {

    @Shadow
    public abstract void render(float alpha);

    @Shadow
    protected abstract void advance(float amount, InputEventList events);

    @Inject(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Ljava/lang/Thread;sleep(J)V", ordinal = 0, shift = At.Shift.BEFORE),
            remap = false
    )
    private void ssoptimizer$closeFrameBeforeInactiveSleep(final CallbackInfoReturnable<String> cir) {
        GameFrameTelemetry.endFrame("COMPLETE");
    }

    @Inject(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Lcom/fs/graphics/util/GLListManager;nextFrame()V", ordinal = 0, shift = At.Shift.BEFORE),
            remap = false
    )
    private void ssoptimizer$beginLogicFrame(final CallbackInfoReturnable<String> cir) {
        GameFrameTelemetry.beginFrame();
    }

    @Redirect(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/BaseGameState;render(F)V"),
            remap = false
    )
    private void ssoptimizer$wrapBaseRender(final com.fs.starfarer.BaseGameState self, final float alpha) {
        final SsoJfrEvents.SsoWorkEvent work = GameFrameTelemetry.beginWork("RENDER");
        try {
            this.render(alpha);
        } finally {
            GameFrameTelemetry.endWork(work, GameFrameTelemetry.MISSING_ID);
            if (GameLoadingState.isAwaitingFirstTitleFrame()) {
                GameLoadingState.markTitleScreenReady();
            }
            if (SsoProfiler.isAwaitingTitleScreenReady()) {
                SsoProfiler.onTitleScreenFirstFrameRendered();
            }
        }
    }

    @Redirect(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/BaseGameState;advance(FLcom/fs/starfarer/util/InputEventList;)V"),
            remap = false
    )
    private void ssoptimizer$wrapBaseAdvance(final com.fs.starfarer.BaseGameState self,
                                             final float amount,
                                             final InputEventList events) {
        final SsoJfrEvents.SsoWorkEvent work = GameFrameTelemetry.beginWork("ADVANCE");
        try {
            this.advance(amount, events);
        } finally {
            GameFrameTelemetry.endWork(work, GameFrameTelemetry.MISSING_ID);
        }
    }

    @Redirect(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Ljava/lang/Thread;sleep(J)V", ordinal = 1),
            remap = false
    )
    private void ssoptimizer$wrapFrameLimitSleep(final long millis) throws InterruptedException {
        if (millis <= 0L) {
            Thread.sleep(millis);
            return;
        }
        final long frameId = GameFrameTelemetry.currentFrameId();
        final SsoJfrEvents.SsoWorkEvent work = GameFrameTelemetry.beginWork("FRAME_LIMIT_SLEEP");
        final long startNs = System.nanoTime();
        try {
            Thread.sleep(millis);
        } finally {
            final long elapsedNs = Math.max(0L, System.nanoTime() - startNs);
            GameFrameTelemetry.recordWaitTotal("FRAME", frameId, Thread.currentThread().threadId(), "FRAME_LIMIT", elapsedNs);
            GameFrameTelemetry.endWork(work, GameFrameTelemetry.MISSING_ID);
        }
    }

    @Inject(method = "traverse()Ljava/lang/String;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$endFrameOnReturn(final CallbackInfoReturnable<String> cir) {
        GameFrameTelemetry.endFrame("COMPLETE");
    }
}

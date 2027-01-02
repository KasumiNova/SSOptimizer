package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.BaseGameState;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.common.diagnostics.FreezeWatchdog;
import github.kasuminova.ssoptimizer.common.diagnostics.crash.CrashRecoveryCoordinator;
import github.kasuminova.ssoptimizer.common.diagnostics.crash.CrashRecoveryHooks;
import github.kasuminova.ssoptimizer.common.frame.FramePacer;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import github.kasuminova.ssoptimizer.common.profiler.SsoProfiler;
import github.kasuminova.ssoptimizer.common.runtime.EffectiveScreenScale;
import github.kasuminova.ssoptimizer.common.runtime.GameLoadingState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = GameClassNames.BASE_GAME_STATE_DOTTED, remap = false)
public abstract class BaseGameStateFrameMixin implements CrashRecoveryHooks.ResettableBaseGameState {

    @Shadow
    private @Nullable String nextState;

    @Shadow
    public abstract boolean isLauncherMode();

    @Override
    public void ssoptimizer$clearNextState() {
        this.nextState = null;
    }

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
        FreezeWatchdog.heartbeatLogicThread();
        FramePacer.reset();
        GameFrameTelemetry.endFrame("COMPLETE");
    }

    @Inject(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Lcom/fs/graphics/util/GLListManager;nextFrame()V", ordinal = 0, shift = At.Shift.BEFORE),
            remap = false
    )
    private void ssoptimizer$beginLogicFrame(final CallbackInfoReturnable<String> cir) {
        FreezeWatchdog.heartbeatLogicThread();
        EffectiveScreenScale.onFrameBegin();
        GameFrameTelemetry.beginFrame();
        FramePacer.beginFrame();
    }

    @Redirect(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/BaseGameState;render(F)V"),
            remap = false
    )
    private void ssoptimizer$wrapBaseRender(final BaseGameState self, final float alpha) {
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
    private void ssoptimizer$wrapBaseAdvance(final BaseGameState self,
                                             final float amount,
                                             final InputEventList events) {
        final SsoJfrEvents.SsoWorkEvent work = GameFrameTelemetry.beginWork("ADVANCE");
        try {
            this.advance(amount, events);
            if (self instanceof CampaignState) {
                CrashRecoveryCoordinator.onCampaignFrameAdvanced();
            }
        } finally {
            GameFrameTelemetry.endWork(work, GameFrameTelemetry.MISSING_ID);
        }
    }

    @Group(name = "basePresentBefore", min = 1)
    @Inject(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/Display;update(Z)V", shift = At.Shift.BEFORE),
            require = 0,
            expect = 0,
            remap = false
    )
    private void ssoptimizer$beforePresentVanilla(final CallbackInfoReturnable<String> cir) {
        FramePacer.beforePresent(this.isLauncherMode());
    }

    @Group(name = "basePresentBefore", min = 1)
    @Inject(
            method = "traverse()Ljava/lang/String;",
            at = @At(
                    value = "INVOKE",
                    target = "Lgithub/kasuminova/flare2d/bridge/opengl/mirror/Display;update(Z)V",
                    shift = At.Shift.BEFORE
            ),
            require = 0,
            expect = 0,
            remap = false
    )
    private void ssoptimizer$beforePresentBridged(final CallbackInfoReturnable<String> cir) {
        FramePacer.beforePresent(this.isLauncherMode());
    }

    @Group(name = "basePresentAfter", min = 1)
    @Inject(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/Display;update(Z)V", shift = At.Shift.AFTER),
            require = 0,
            expect = 0,
            remap = false
    )
    private void ssoptimizer$afterPresentVanilla(final CallbackInfoReturnable<String> cir) {
        FramePacer.afterPresent();
    }

    @Group(name = "basePresentAfter", min = 1)
    @Inject(
            method = "traverse()Ljava/lang/String;",
            at = @At(
                    value = "INVOKE",
                    target = "Lgithub/kasuminova/flare2d/bridge/opengl/mirror/Display;update(Z)V",
                    shift = At.Shift.AFTER
            ),
            require = 0,
            expect = 0,
            remap = false
    )
    private void ssoptimizer$afterPresentBridged(final CallbackInfoReturnable<String> cir) {
        FramePacer.afterPresent();
    }

    @Redirect(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Ljava/lang/Thread;sleep(J)V", ordinal = 1),
            remap = false
    )
    private void ssoptimizer$wrapFrameLimitSleep(final long millis) throws InterruptedException {
        if (FramePacer.shouldSkipVanillaSleep()) {
            return;
        }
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
            FramePacer.recordVanillaSleepNanos(elapsedNs);
            GameFrameTelemetry.recordWaitTotal("FRAME", frameId, Thread.currentThread().threadId(), "FRAME_LIMIT", elapsedNs);
            GameFrameTelemetry.endWork(work, GameFrameTelemetry.MISSING_ID);
        }
    }

    @Inject(method = "traverse()Ljava/lang/String;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$endFrameOnReturn(final CallbackInfoReturnable<String> cir) {
        FramePacer.reset();
        GameFrameTelemetry.endFrame("COMPLETE");
    }

}

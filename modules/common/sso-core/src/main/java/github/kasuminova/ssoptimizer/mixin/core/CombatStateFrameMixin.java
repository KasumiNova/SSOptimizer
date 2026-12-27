package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 采集 {@code CombatState} 主循环的逻辑帧边界、战斗渲染/推进粗粒度工作区段与主动限帧休眠。
 */
@Mixin(targets = GameClassNames.COMBAT_STATE_DOTTED, remap = false)
public abstract class CombatStateFrameMixin {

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
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/combat/CombatEngine;render(Z)V"),
            remap = false
    )
    private void ssoptimizer$wrapCombatRender(final CombatEngine engine, final boolean showUI) {
        final SsoJfrEvents.SsoWorkEvent work = GameFrameTelemetry.beginWork("RENDER");
        try {
            engine.render(showUI);
        } finally {
            GameFrameTelemetry.endWork(work, GameFrameTelemetry.MISSING_ID);
        }
    }

    @Redirect(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/combat/CombatEngine;advance(FLcom/fs/starfarer/util/InputEventList;)V", ordinal = 1),
            remap = false
    )
    private void ssoptimizer$wrapCombatAdvance(final CombatEngine engine,
                                               final float amount,
                                               final InputEventList events) {
        final SsoJfrEvents.SsoWorkEvent work = GameFrameTelemetry.beginWork("ADVANCE");
        try {
            engine.advance(amount, events);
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

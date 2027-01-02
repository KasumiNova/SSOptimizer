package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.api.combat.ShipwideAIFlags;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.combat.ai.AI;
import com.fs.starfarer.combat.ai.OmniShieldControlAI;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.ui.Panel;
import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.common.diagnostics.FreezeWatchdog;
import github.kasuminova.ssoptimizer.common.diagnostics.crash.CrashRecoveryHooks;
import github.kasuminova.ssoptimizer.common.frame.FramePacer;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoJfrEvents;
import github.kasuminova.ssoptimizer.common.runtime.EffectiveScreenScale;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// priority=900 确保在 Display.update(Z)V 前先于默认优先级的 CombatStateBenchmarkMixin 完成限帧等待。
@Mixin(targets = GameClassNames.COMBAT_STATE_DOTTED, remap = false, priority = 900)
public abstract class CombatStateFrameMixin implements CrashRecoveryHooks.ResettableCombatState {

    @Shadow
    private @Nullable CombatEngine engine;
    @Shadow
    private @Nullable String       nextState;
    @Shadow
    private @Nullable AI           prevAI;

    @Shadow
    private CombatState.@Nullable CombatDialogType dialogType;

    @Shadow
    private @Nullable Panel widgetPanel;
    @Shadow
    private boolean         showingCodex;
    @Shadow
    private @Nullable Panel codexOverlay;
    @Shadow
    private boolean         showWarroom;

    @Shadow
    private @Nullable Ship playerShip;
    @Shadow
    private boolean        wantShieldOnForAutoOmni;

    @Shadow
    private @Nullable OmniShieldControlAI playerShipShieldAI;
    @Shadow
    private @Nullable ShipwideAIFlags     playerShipShieldAIFlags;

    @Override
    public void ssoptimizer$resetForCrashRecovery() {
        this.nextState = null;
        this.engine = null;
        this.prevAI = null;
        this.dialogType = null;
        this.widgetPanel = null;
        this.showingCodex = false;
        this.codexOverlay = null;
        this.playerShip = null;
        this.playerShipShieldAI = null;
        this.playerShipShieldAIFlags = null;
        this.wantShieldOnForAutoOmni = false;
        this.showWarroom = false;
    }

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
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/combat/CombatEngine;advance(FLcom/fs/starfarer/util/InputEventList;)V",
                    ordinal = 1
            ),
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

    @Group(name = "combatPresentBefore", min = 1)
    @Inject(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/Display;update(Z)V", shift = At.Shift.BEFORE),
            require = 0,
            expect = 0,
            remap = false
    )
    private void ssoptimizer$beforePresentVanilla(final CallbackInfoReturnable<String> cir) {
        FramePacer.beforePresent(false);
    }

    @Group(name = "combatPresentBefore", min = 1)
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
        FramePacer.beforePresent(false);
    }

    @Group(name = "combatPresentAfter", min = 1)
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

    @Group(name = "combatPresentAfter", min = 1)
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

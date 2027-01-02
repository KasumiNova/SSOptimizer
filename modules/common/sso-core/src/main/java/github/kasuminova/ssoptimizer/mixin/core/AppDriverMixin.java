package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.loading.ResourceLoaderState;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.state.AppDriver;
import com.fs.state.AppState;
import github.kasuminova.ssoptimizer.common.diagnostics.FreezeWatchdog;
import github.kasuminova.ssoptimizer.common.diagnostics.crash.CrashRecoveryCoordinator;
import github.kasuminova.ssoptimizer.common.frame.FramePacer;
import github.kasuminova.ssoptimizer.common.profiler.GameFlowPhase;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.profiler.SsoProfiler;
import github.kasuminova.ssoptimizer.common.runtime.GameLoadingState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

@Mixin(value = AppDriver.class, remap = false)
public abstract class AppDriverMixin {

    @Shadow
    protected Map<?, ?> session;

    @Inject(method = "begin()V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onAppDriverBegin(final CallbackInfo ci) {
        SsoProfiler.onAppDriverBegin();
        FreezeWatchdog.onGameLoopStart();
    }

    @Redirect(
            method = "begin()V",
            at = @At(value = "INVOKE", target = "Lcom/fs/state/AppState;traverse()Ljava/lang/String;"),
            remap = false
    )
    private @Nullable String ssoptimizer$onTraverseState(final AppState state) throws Exception {
        final GameFlowPhase phase = ssoptimizer$resolvePhase(state);
        if (phase != null) {
            if (phase == GameFlowPhase.TITLE_SCREEN) {
                GameLoadingState.onEnterTitleScreen();
            } else if ((phase == GameFlowPhase.CAMPAIGN || phase == GameFlowPhase.COMBAT)
                    && GameLoadingState.isLoadingFinished()
                    && !GameLoadingState.isTitleScreenReady()) {
                GameLoadingState.markTitleScreenReady();
            }
            FreezeWatchdog.onEnterRootPhase(phase);
            SsoProfiler.onEnterState(phase);
        }
        try {
            return state.traverse();
        } catch (final Throwable t) {
            final String recoveredNext = CrashRecoveryCoordinator.handleStateCrash(
                    (AppDriver) (Object) this, this.session, state, t);
            if (recoveredNext != null) {
                return recoveredNext;
            }
            if (t instanceof Exception ex) {
                throw ex;
            }
            if (t instanceof Error err) {
                throw err;
            }
            throw new RuntimeException(t);
        } finally {
            // 正常 RETURN 时活动帧与加载阶段已闭合；此处确保异常退出（如 GameExitException）也不会遗留未闭合事件。
            FramePacer.reset();
            GameFrameTelemetry.endFrame("INTERRUPTED");
            GameFrameTelemetry.endActiveLoadStageIfAny();
        }
    }

    @Inject(method = "begin()V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$onAppDriverReturn(final CallbackInfo ci) {
        FreezeWatchdog.onGameLoopStop();
        SsoProfiler.onExitGame();
    }

    @Unique
    private static @Nullable GameFlowPhase ssoptimizer$resolvePhase(final AppState state) {
        if (state instanceof ResourceLoaderState) {
            return GameFlowPhase.STARTUP;
        }
        if (state instanceof TitleScreenState) {
            return GameFlowPhase.TITLE_SCREEN;
        }
        if (state instanceof CampaignState) {
            return GameFlowPhase.CAMPAIGN;
        }
        if (state instanceof CombatState) {
            return GameFlowPhase.COMBAT;
        }
        return null;
    }

}

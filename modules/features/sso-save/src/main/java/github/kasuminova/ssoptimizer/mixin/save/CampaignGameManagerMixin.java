package github.kasuminova.ssoptimizer.mixin.save;

import com.fs.starfarer.api.ModPlugin;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignListener;
import github.kasuminova.ssoptimizer.common.diagnostics.FreezeWatchdog;
import github.kasuminova.ssoptimizer.common.diagnostics.crash.CrashRecoveryCoordinator;
import github.kasuminova.ssoptimizer.common.profiler.GameFlowPhase;
import github.kasuminova.ssoptimizer.common.profiler.SsoProfiler;
import github.kasuminova.ssoptimizer.common.save.MemoryRefResolveGuard;
import github.kasuminova.ssoptimizer.common.save.ModPluginLoadTimer;
import github.kasuminova.ssoptimizer.common.save.SaveProgressOverlayCoordinator;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = GameMixinSignatures.CampaignGameManager.TARGET_CLASS)
public abstract class CampaignGameManagerMixin {

    @Unique
    private static final ThreadLocal<@Nullable Throwable> SSOPTIMIZER_LAST_SAVE_LOAD_THROWABLE = new ThreadLocal<>();

    @Inject(method = GameMixinSignatures.CampaignGameManager.SAVE_GAME, at = @At("HEAD"), remap = false)
    private static void ssoptimizer$beginSaveProfile(final CallbackInfoReturnable<String> cir) {
        SSOPTIMIZER_LAST_SAVE_LOAD_THROWABLE.remove();
        FreezeWatchdog.heartbeatLogicThread();
        SsoProfiler.onBeginSaveLoad(GameFlowPhase.SAVE);
    }

    @Inject(method = GameMixinSignatures.CampaignGameManager.SAVE_GAME, at = @At("RETURN"), remap = false)
    private static void ssoptimizer$endSaveProfile(final CallbackInfoReturnable<String> cir) {
        FreezeWatchdog.heartbeatLogicThread();
        SsoProfiler.onEndSaveLoad(GameFlowPhase.SAVE);
        final Throwable cause = SSOPTIMIZER_LAST_SAVE_LOAD_THROWABLE.get();
        SSOPTIMIZER_LAST_SAVE_LOAD_THROWABLE.remove();
        final String error = cir.getReturnValue();
        if (error != null && !error.isBlank()) {
            CrashRecoveryCoordinator.handleSaveLoadFailure(true, error, cause, null);
        }
    }

    @Inject(method = GameMixinSignatures.CampaignGameManager.LOAD_GAME, at = @At("HEAD"), remap = false)
    private static void ssoptimizer$beginLoadProfile(final @Nullable String saveDir,
                                                     final @Nullable CampaignListener listener,
                                                     final CampaignEngine.@Nullable CampaignUI ui,
                                                     final boolean useBackup,
                                                     final boolean useSecondBackup,
                                                     final CallbackInfoReturnable<String> cir) {
        if (!useBackup && !useSecondBackup) {
            SSOPTIMIZER_LAST_SAVE_LOAD_THROWABLE.remove();
        }
        FreezeWatchdog.heartbeatLogicThread();
        SsoProfiler.onBeginSaveLoad(GameFlowPhase.LOAD);
    }

    @Inject(method = GameMixinSignatures.CampaignGameManager.LOAD_GAME, at = @At("RETURN"), remap = false)
    private static void ssoptimizer$endLoadProfile(final @Nullable String saveDir,
                                                   final @Nullable CampaignListener listener,
                                                   final CampaignEngine.@Nullable CampaignUI ui,
                                                   final boolean useBackup,
                                                   final boolean useSecondBackup,
                                                   final CallbackInfoReturnable<String> cir) {
        FreezeWatchdog.heartbeatLogicThread();
        SsoProfiler.onEndSaveLoad(GameFlowPhase.LOAD);
        if (!useBackup && !useSecondBackup) {
            final Throwable cause = SSOPTIMIZER_LAST_SAVE_LOAD_THROWABLE.get();
            SSOPTIMIZER_LAST_SAVE_LOAD_THROWABLE.remove();
            final String error = cir.getReturnValue();
            if (error != null && !error.isBlank()) {
                CrashRecoveryCoordinator.handleSaveLoadFailure(false, error, cause, saveDir);
            }
        }
    }

    @Redirect(
            method = {GameMixinSignatures.CampaignGameManager.SAVE_GAME, GameMixinSignatures.CampaignGameManager.LOAD_GAME},
            at = @At(value = "INVOKE", target = "Lorg/apache/log4j/Logger;error(Ljava/lang/Object;Ljava/lang/Throwable;)V"),
            require = 0,
            remap = false
    )
    private static void ssoptimizer$captureSaveLoadError(final Logger logger,
                                                         final @Nullable Object message,
                                                         final @Nullable Throwable throwable) {
        if (throwable != null && SSOPTIMIZER_LAST_SAVE_LOAD_THROWABLE.get() == null) {
            SSOPTIMIZER_LAST_SAVE_LOAD_THROWABLE.set(throwable);
        }
        logger.error(message, throwable);
    }

    @Inject(
            method = {GameMixinSignatures.CampaignGameManager.LOAD_GAME,
                    GameMixinSignatures.CampaignGameManager.SAVE_GAME},
            at = @At("RETURN"),
            remap = false
    )
    private static void ssoptimizer$releaseProgressDialog(final CallbackInfoReturnable<String> cir) {
        SaveProgressOverlayCoordinator.releaseStreamDialog();
    }

    @Inject(
            method = GameMixinSignatures.CampaignGameManager.SAVE_GAME,
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/campaign/save/CampaignGameManager;setLastSaveTime(J)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private static void ssoptimizer$presentCompletedSave(final CallbackInfoReturnable<String> cir) {
        SaveProgressOverlayCoordinator.complete();
        SaveProgressOverlayCoordinator.maybePumpFrame();
    }

    @Inject(
            method = GameMixinSignatures.CampaignGameManager.LOAD_GAME,
            at = @At("HEAD"),
            remap = false
    )
    private static void ssoptimizer$enterMemoryRefGuardWindow(final CallbackInfoReturnable<String> cir) {
        MemoryRefResolveGuard.enterLoad();
    }

    @Redirect(
            method = GameMixinSignatures.CampaignGameManager.LOAD_GAME,
            at = @At(value = "INVOKE", target = GameMixinSignatures.CampaignGameManager.ENGINE_SET_INSTANCE),
            expect = 2,
            remap = false
    )
    private static void ssoptimizer$notifyEngineInstalled(final @Nullable CampaignEngine engine) {
        CampaignEngine.setInstance(engine);
        MemoryRefResolveGuard.onEngineInstalled(engine);
    }

    @Inject(
            method = GameMixinSignatures.CampaignGameManager.LOAD_GAME,
            at = @At("RETURN"),
            remap = false
    )
    private static void ssoptimizer$finishMemoryRefGuardWindow(final CallbackInfoReturnable<String> cir) {
        MemoryRefResolveGuard.loadFinished();
    }

    @Redirect(
            method = GameMixinSignatures.CampaignGameManager.LOAD_GAME,
            at = @At(value = "INVOKE", target = GameMixinSignatures.CampaignGameManager.MOD_PLUGIN_ON_GAME_LOAD),
            remap = false
    )
    private static void ssoptimizer$timedOnGameLoad(final ModPlugin plugin, final boolean newGame) {
        FreezeWatchdog.heartbeatLogicThread();
        if (!ModPluginLoadTimer.isEnabled()) {
            plugin.onGameLoad(newGame);
            FreezeWatchdog.heartbeatLogicThread();
            return;
        }
        final long start = System.nanoTime();
        try {
            plugin.onGameLoad(newGame);
        } finally {
            ModPluginLoadTimer.record(plugin.getClass(), System.nanoTime() - start);
            FreezeWatchdog.heartbeatLogicThread();
        }
    }

    @Inject(
            method = GameMixinSignatures.CampaignGameManager.LOAD_GAME,
            at = @At("RETURN"),
            remap = false
    )
    private static void ssoptimizer$dumpModPluginTimings(final CallbackInfoReturnable<String> cir) {
        if (ModPluginLoadTimer.isEnabled()) {
            ModPluginLoadTimer.dumpAndReset();
        }
    }

}

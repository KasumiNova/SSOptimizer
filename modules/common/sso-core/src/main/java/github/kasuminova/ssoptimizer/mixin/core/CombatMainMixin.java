package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.combat.CombatMain;
import github.kasuminova.ssoptimizer.common.diagnostics.crash.CrashRecoveryCoordinator;
import org.apache.log4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = CombatMain.class, remap = false)
public abstract class CombatMainMixin {

    @Redirect(
            method = "main([Ljava/lang/String;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/apache/log4j/Logger;error(Ljava/lang/Object;Ljava/lang/Throwable;)V",
                    ordinal = 1
            ),
            remap = false
    )
    private static void ssoptimizer$captureFatalThrowable(final Logger logger,
                                                          final Object message,
                                                          final Throwable throwable) {
        CrashRecoveryCoordinator.recordFatalThrowable(throwable);
        logger.error(message, throwable);
    }

    @Redirect(
            method = "main([Ljava/lang/String;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/Sys;alert(Ljava/lang/String;Ljava/lang/String;)V"
            ),
            remap = false
    )
    private static void ssoptimizer$replaceFatalAlert(final String title, final String message) {
        CrashRecoveryCoordinator.handleFatalBeforeExit(title, message);
    }

}

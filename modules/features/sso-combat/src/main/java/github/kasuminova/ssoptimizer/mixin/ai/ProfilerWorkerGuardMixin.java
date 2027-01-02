package github.kasuminova.ssoptimizer.mixin.ai;

import github.kasuminova.ssoptimizer.common.combat.ai.ParallelAiDispatcher;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.runtime.ProfilerStateTracker;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 工作线程绕过原版采样，避免其静态采样栈与主线程互相破坏。
 */
@Mixin(targets = GameClassNames.PROFILER_DOTTED)
public abstract class ProfilerWorkerGuardMixin {

    @Shadow(remap = false)
    private static boolean enabled;

    @Inject(method = "setEnabled(Z)V", at = @At("HEAD"), remap = false)
    private static void ssoptimizer$trackProfilerEnabled(final boolean enabled, final CallbackInfo ci) {
        ProfilerStateTracker.setProfilerEnabled(enabled);
    }

    @Redirect(
            method = "begin(Ljava/lang/String;)V",
            at = @At(
                    value = "FIELD",
                    target = "Lcom/fs/profiler/Profiler;enabled:Z",
                    opcode = Opcodes.GETSTATIC,
                    ordinal = 0
            ),
            remap = false
    )
    private static boolean ssoptimizer$readEnabledForBegin() {
        return enabled && !ParallelAiDispatcher.isWorkerThread() && !SharedFrameWorkers.isWorkerThread();
    }

    @Redirect(
            method = "end()V",
            at = @At(
                    value = "FIELD",
                    target = "Lcom/fs/profiler/Profiler;enabled:Z",
                    opcode = Opcodes.GETSTATIC,
                    ordinal = 0
            ),
            remap = false
    )
    private static boolean ssoptimizer$readEnabledForEnd() {
        return enabled && !ParallelAiDispatcher.isWorkerThread() && !SharedFrameWorkers.isWorkerThread();
    }

}

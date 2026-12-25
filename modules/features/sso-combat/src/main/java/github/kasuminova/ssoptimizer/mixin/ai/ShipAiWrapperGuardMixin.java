package github.kasuminova.ssoptimizer.mixin.ai;

import com.fs.starfarer.api.combat.ShipAIConfig;
import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.ShipwideAIFlags;
import github.kasuminova.ssoptimizer.common.combat.ai.ParallelAiDispatcher;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 并行访问窗口中调用模组 {@link ShipAIPlugin} 委托方法时加锁串行化，
 * 防止多个工作线程或协同消费任务的主线程跨船并发访问非线程安全的模组舰船 AI 状态；原版 AI 不加锁。
 *
 * <p>锁序约束：全局统一先获取 {@link ParallelAiDispatcher#MOD_SCRIPT_LOCK} 再获取
 * {@link ParallelAiDispatcher#MOD_SHIP_AI_LOCK}。本类中 6 个状态查询与控制方法不触发舰船系统脚本，
 * 仅持有 {@code MOD_SHIP_AI_LOCK}；{@code advance(float)} 可能触发系统脚本，按上述固定顺序同时持有两把锁。
 */
@Mixin(targets = GameClassNames.SHIP_AI_WRAPPER_DOTTED)
public abstract class ShipAiWrapperGuardMixin {
    @Unique
    private static final ClassValue<Boolean> ssoptimizer$IS_MOD_SHIP_AI = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return !type.getName().startsWith("com.fs.starfarer.");
        }
    };

    @Shadow(remap = false)
    public abstract ShipAIPlugin getAI();

    @Unique
    private ShipAIPlugin ssoptimizer$guardedModAiOrNull() {
        if (!ParallelAiDispatcher.isParallelAccessActive()) {
            return null;
        }
        final ShipAIPlugin ai = this.getAI();
        if (ai == null || !ssoptimizer$IS_MOD_SHIP_AI.get(ai.getClass())) {
            return null;
        }
        return ai;
    }

    @Inject(method = "getAIFlags", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardGetAIFlags(final CallbackInfoReturnable<ShipwideAIFlags> cir) {
        final ShipAIPlugin ai = ssoptimizer$guardedModAiOrNull();
        if (ai == null) {
            return;
        }
        final ShipwideAIFlags flags;
        synchronized (ParallelAiDispatcher.MOD_SHIP_AI_LOCK) {
            flags = ai.getAIFlags();
        }
        cir.setReturnValue(flags);
    }

    @Inject(method = "getConfig", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardGetConfig(final CallbackInfoReturnable<ShipAIConfig> cir) {
        final ShipAIPlugin ai = ssoptimizer$guardedModAiOrNull();
        if (ai == null) {
            return;
        }
        final ShipAIConfig config;
        synchronized (ParallelAiDispatcher.MOD_SHIP_AI_LOCK) {
            config = ai.getConfig();
        }
        cir.setReturnValue(config);
    }

    @Inject(method = "needsRefit", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardNeedsRefit(final CallbackInfoReturnable<Boolean> cir) {
        final ShipAIPlugin ai = ssoptimizer$guardedModAiOrNull();
        if (ai == null) {
            return;
        }
        final boolean refit;
        synchronized (ParallelAiDispatcher.MOD_SHIP_AI_LOCK) {
            refit = ai.needsRefit();
        }
        cir.setReturnValue(refit);
    }

    @Inject(method = "forceCircumstanceEvaluation", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardForceCircumstanceEvaluation(final CallbackInfo ci) {
        final ShipAIPlugin ai = ssoptimizer$guardedModAiOrNull();
        if (ai == null) {
            return;
        }
        synchronized (ParallelAiDispatcher.MOD_SHIP_AI_LOCK) {
            ai.forceCircumstanceEvaluation();
        }
        ci.cancel();
    }

    @Inject(method = "setDoNotFireDelay", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardSetDoNotFireDelay(final float amount, final CallbackInfo ci) {
        final ShipAIPlugin ai = ssoptimizer$guardedModAiOrNull();
        if (ai == null) {
            return;
        }
        synchronized (ParallelAiDispatcher.MOD_SHIP_AI_LOCK) {
            ai.setDoNotFireDelay(amount);
        }
        ci.cancel();
    }

    @Inject(method = "cancelCurrentManeuver", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardCancelCurrentManeuver(final CallbackInfo ci) {
        final ShipAIPlugin ai = ssoptimizer$guardedModAiOrNull();
        if (ai == null) {
            return;
        }
        synchronized (ParallelAiDispatcher.MOD_SHIP_AI_LOCK) {
            ai.cancelCurrentManeuver();
        }
        ci.cancel();
    }

    @Inject(method = "advance", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardAdvance(final float amount, final CallbackInfo ci) {
        final ShipAIPlugin ai = ssoptimizer$guardedModAiOrNull();
        if (ai == null) {
            return;
        }
        // 模组 advance 内部可能触发舰船系统脚本，因此先持有 MOD_SCRIPT_LOCK 再持有 MOD_SHIP_AI_LOCK，保持全局唯一锁序。
        synchronized (ParallelAiDispatcher.MOD_SCRIPT_LOCK) {
            synchronized (ParallelAiDispatcher.MOD_SHIP_AI_LOCK) {
                ai.advance(amount);
            }
        }
        ci.cancel();
    }
}

package github.kasuminova.ssoptimizer.mixin.ai;

import com.fs.starfarer.api.combat.ShipAIConfig;
import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.ShipwideAIFlags;
import com.fs.starfarer.combat.entities.Ship;
import github.kasuminova.ssoptimizer.common.combat.ai.ModAiParallelBridge;
import github.kasuminova.ssoptimizer.common.combat.ai.ParallelAiDispatcher;
import github.kasuminova.ssoptimizer.common.combat.ai.ShipAiWrapperOwnerAccess;
import github.kasuminova.ssoptimizer.common.combat.ai.ShipAiWrapperState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 并行访问窗口中调用模组 {@link ShipAIPlugin} 委托方法时加锁串行化，原版 AI 不加锁。
 * 同时记录该包装器所属的 {@link Ship}，供包装器并行调度时按联队分组或估算舰船复杂度。
 * 全局锁序固定为先获取 {@link ParallelAiDispatcher#MOD_SCRIPT_LOCK} 再获取
 * {@link ParallelAiDispatcher#MOD_SHIP_AI_LOCK}。
 */
@Mixin(targets = GameClassNames.SHIP_AI_WRAPPER_DOTTED)
public abstract class ShipAiWrapperGuardMixin implements ShipAiWrapperOwnerAccess {

    @Unique
    private @Nullable ShipAiWrapperState ssoptimizer$wrapperState;

    @Shadow(remap = false)
    public abstract @Nullable ShipAIPlugin getAI();

    @Override
    public @Nullable Ship ssoptimizer$getOwnerShip() {
        final ShipAiWrapperState state = this.ssoptimizer$wrapperState;
        return state != null ? state.ownerShip : null;
    }

    @Override
    public void ssoptimizer$setOwnerShip(final @Nullable Ship ship) {
        ShipAiWrapperState state = this.ssoptimizer$wrapperState;
        if (ship == null) {
            if (state != null) {
                state.ownerShip = null;
            }
            return;
        }
        if (state == null) {
            state = new ShipAiWrapperState();
            this.ssoptimizer$wrapperState = state;
        }
        state.ownerShip = ship;
    }

    @Unique
    private @Nullable ShipAIPlugin ssoptimizer$guardedModAiOrNull() {
        if (!ParallelAiDispatcher.isParallelAccessActive()) {
            return null;
        }
        final ShipAIPlugin ai = this.getAI();
        if (ai == null || !ShipAiWrapperState.isModShipAi(ai.getClass())) {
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
        ModAiParallelBridge.lockShipAi();
        try {
            flags = ai.getAIFlags();
        } finally {
            ModAiParallelBridge.unlockShipAi();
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
        ModAiParallelBridge.lockShipAi();
        try {
            config = ai.getConfig();
        } finally {
            ModAiParallelBridge.unlockShipAi();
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
        ModAiParallelBridge.lockShipAi();
        try {
            refit = ai.needsRefit();
        } finally {
            ModAiParallelBridge.unlockShipAi();
        }
        cir.setReturnValue(refit);
    }

    @Inject(method = "forceCircumstanceEvaluation", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardForceCircumstanceEvaluation(final CallbackInfo ci) {
        final ShipAIPlugin ai = ssoptimizer$guardedModAiOrNull();
        if (ai == null) {
            return;
        }
        ModAiParallelBridge.lockShipAi();
        try {
            ai.forceCircumstanceEvaluation();
        } finally {
            ModAiParallelBridge.unlockShipAi();
        }
        ci.cancel();
    }

    @Inject(method = "setDoNotFireDelay", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardSetDoNotFireDelay(final float amount, final CallbackInfo ci) {
        final ShipAIPlugin ai = ssoptimizer$guardedModAiOrNull();
        if (ai == null) {
            return;
        }
        ModAiParallelBridge.lockShipAi();
        try {
            ai.setDoNotFireDelay(amount);
        } finally {
            ModAiParallelBridge.unlockShipAi();
        }
        ci.cancel();
    }

    @Inject(method = "cancelCurrentManeuver", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardCancelCurrentManeuver(final CallbackInfo ci) {
        final ShipAIPlugin ai = ssoptimizer$guardedModAiOrNull();
        if (ai == null) {
            return;
        }
        ModAiParallelBridge.lockShipAi();
        try {
            ai.cancelCurrentManeuver();
        } finally {
            ModAiParallelBridge.unlockShipAi();
        }
        ci.cancel();
    }

    @Inject(method = "advance", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardAdvance(final float amount, final CallbackInfo ci) {
        final ShipAIPlugin ai = ssoptimizer$guardedModAiOrNull();
        if (ai == null) {
            return;
        }
        final boolean allowPassThrough = ModAiParallelBridge.isWrapperParallel(ai.getClass());
        ModAiParallelBridge.enterModShipAiAdvance(allowPassThrough);
        try {
            ai.advance(amount);
        } catch (final Throwable t) {
            ModAiParallelBridge.demoteToSerial(ai.getClass(), t);
            throw t;
        } finally {
            ModAiParallelBridge.exitModShipAiAdvance(allowPassThrough);
        }
        ci.cancel();
    }

}

package github.kasuminova.ssoptimizer.mixin.ai;

import com.fs.starfarer.api.combat.ShipSystemAIScript;
import com.fs.starfarer.combat.entities.Ship;
import github.kasuminova.ssoptimizer.common.combat.ai.ModAiParallelBridge;
import github.kasuminova.ssoptimizer.common.combat.ai.ParallelAiDispatcher;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 并行 AI 阶段执行模组系统脚本时持有 {@link ParallelAiDispatcher#MOD_SCRIPT_LOCK} 并递增脚本守卫深度，
 * 保护模组脚本中的共享状态并阻止脚本内部嵌套触发穿透释锁；原版脚本不加锁。
 */
@Mixin(targets = GameClassNames.SHIP_SYSTEM_SCRIPT_ADAPTER_DOTTED)
public abstract class ShipSystemScriptGuardMixin {

    @Unique
    private static final ClassValue<Boolean> ssoptimizer$IS_MOD_SCRIPT = new ClassValue<>() {

        @Override
        protected Boolean computeValue(final Class<?> type) {
            return !type.getName().startsWith("com.fs.starfarer.");
        }

    };

    @Shadow(remap = false)
    private ShipSystemAIScript aiScript;

    @Inject(method = "advance", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardModScript(final float amount, final Vector2f missileDangerDir,
                                            final Vector2f collisionDangerDir, final Ship ship,
                                            final CallbackInfo ci) {
        if (!ParallelAiDispatcher.isParallelAccessActive()) {
            return;
        }
        final ShipSystemAIScript script = this.aiScript;
        if (script == null || !ssoptimizer$IS_MOD_SCRIPT.get(script.getClass())) {
            return;
        }
        ModAiParallelBridge.enterModScriptGuard();
        try {
            script.advance(amount, missileDangerDir, collisionDangerDir, ship);
        } finally {
            ModAiParallelBridge.exitModScriptGuard();
        }
        ci.cancel();
    }

}

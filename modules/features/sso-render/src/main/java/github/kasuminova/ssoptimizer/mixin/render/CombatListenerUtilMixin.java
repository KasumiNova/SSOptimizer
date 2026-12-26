package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.ParallelRecordFallbackException;
import github.kasuminova.ssoptimizer.common.render.parallel.ParallelShipSliceCoordinator;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Collections;
import java.util.List;

/**
 * 拦截 0.985+ 新增的舰船渲染监听器查询：主线程正常查询并记录监听器类型，
 * 并行切片内在未预热或存在外部监听器时触发回退，避免并发写 {@code ObjectRepository} 列表映射表。
 */
@Mixin(targets = GameClassNames.COMBAT_LISTENER_UTIL_DOTTED, remap = false)
public abstract class CombatListenerUtilMixin {
    @Redirect(
            method = {
                    "reportRenderedShipSprite",
                    "reportRenderedDHullOverlay",
                    "reportRenderedExtraOverlay"
            },
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/api/combat/listeners/CombatListenerManagerAPI;getListeners(Ljava/lang/Class;)Ljava/util/List;"
            ),
            require = 0
    )
    private static List<?> ssoptimizer$guardShipRenderListeners(
            final CombatListenerManagerAPI manager, final Class<?> listenerClass) {
        if (BridgeSupport.isRecordingSecondarySlice()) {
            if (ParallelShipSliceCoordinator.isShipRenderListenerSafeForSlice(manager, listenerClass)) {
                return Collections.emptyList();
            }
            throw ParallelRecordFallbackException.EXTERNAL_LISTENER;
        }
        ParallelShipSliceCoordinator.noteShipRenderListenerClass(listenerClass);
        return manager.getListeners(listenerClass);
    }
}

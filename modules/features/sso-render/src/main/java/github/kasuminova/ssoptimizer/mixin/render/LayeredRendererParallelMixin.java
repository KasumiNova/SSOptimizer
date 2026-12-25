package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.LayeredRenderable;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatViewport;
import github.kasuminova.ssoptimizer.common.render.parallel.ParallelShipSliceCoordinator;
import github.kasuminova.ssoptimizer.common.runtime.LayerDirtyFlusher;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collection;
import java.util.Map;

/**
 * 拦截战斗 {@code LayeredRenderer} 的图层遍历入口，将舰船主图层交由跨层单屏障并行协调器调度。
 * 仅通过 {@link Map} 擦除签名与 {@link Collection} 迭代访问，兼容 0.98a List 与 0.985 LinkedHashSet。
 */
@Mixin(targets = GameClassNames.LAYERED_RENDERER_DOTTED, remap = false)
public abstract class LayeredRendererParallelMixin<T extends Enum<T>, V> {
    @Shadow
    private Map<T, Collection<LayeredRenderable<T, V>>> layers;

    @Shadow
    private Class<T> layerEnumClass;

    @Inject(method = "render(Ljava/lang/Object;)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$renderParallel(final V viewport, final CallbackInfo ci) {
        if (this.layerEnumClass != CombatEngineLayers.class
                || !(viewport instanceof CombatViewport combatViewport)
                || !ParallelShipSliceCoordinator.isEnabled()) {
            return;
        }
        final LayerDirtyFlusher dirtyFlusher = (this instanceof LayerDirtyFlusher flusher) ? flusher : null;
        ParallelShipSliceCoordinator.renderCombatLayers(
                this.layers, dirtyFlusher, combatViewport, 0L, false, null);
        ci.cancel();
    }

    @Inject(method = "renderExcluding(Ljava/lang/Object;[Ljava/lang/Enum;)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$renderExcludingParallel(final V viewport, final T[] excluded, final CallbackInfo ci) {
        if (this.layerEnumClass != CombatEngineLayers.class
                || !(viewport instanceof CombatViewport combatViewport)
                || !ParallelShipSliceCoordinator.isEnabled()) {
            return;
        }
        long excludedMask = 0L;
        boolean hasHighOrdinal = false;
        if (excluded != null) {
            for (final T item : excluded) {
                if (item != null) {
                    final int ord = item.ordinal();
                    if (ord < 64) {
                        excludedMask |= 1L << ord;
                    } else {
                        hasHighOrdinal = true;
                    }
                }
            }
        }
        final LayerDirtyFlusher dirtyFlusher = (this instanceof LayerDirtyFlusher flusher) ? flusher : null;
        ParallelShipSliceCoordinator.renderCombatLayers(
                this.layers, dirtyFlusher, combatViewport, excludedMask, hasHighOrdinal, excluded);
        ci.cancel();
    }

    @Inject(method = "renderOnly(Ljava/lang/Object;Ljava/lang/Enum;)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$renderOnlyParallel(final V viewport, final T layer, final CallbackInfo ci) {
        if (this.layerEnumClass != CombatEngineLayers.class
                || !(viewport instanceof CombatViewport combatViewport)
                || !(layer instanceof CombatEngineLayers combatLayer)
                || !ParallelShipSliceCoordinator.isEnabled()) {
            return;
        }
        final LayerDirtyFlusher dirtyFlusher = (this instanceof LayerDirtyFlusher flusher) ? flusher : null;
        ParallelShipSliceCoordinator.renderSingleCombatLayer(
                this.layers, dirtyFlusher, combatLayer, combatViewport);
        ci.cancel();
    }
}

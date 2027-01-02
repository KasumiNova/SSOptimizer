package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.graphics.LayeredRenderable;
import github.kasuminova.ssoptimizer.common.combat.BatchRemovable;
import github.kasuminova.ssoptimizer.common.combat.LayeredRendererIndex;
import github.kasuminova.ssoptimizer.common.runtime.LayeredRendererDirtyFlusher;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;

/**
 * 为 {@code LayeredRenderer} 增加对象到层集合的反向索引与批量移除保序压缩，
 * 避免 {@code add} 中的 O(N) 重复扫描与 {@code remove} 中的全层线性扫描。
 */
@Mixin(targets = GameClassNames.LAYERED_RENDERER_DOTTED, remap = false)
public abstract class LayeredRendererFastMixin<T extends Enum<T>, V> implements BatchRemovable, LayeredRendererDirtyFlusher {

    @Shadow
    private Map<T, List<LayeredRenderable<T, V>>> layers;

    @Shadow
    private Class<T> layerEnumClass;

    @Unique
    private transient volatile @Nullable LayeredRendererIndex<T, LayeredRenderable<T, V>> ssoptimizer$index;

    @Unique
    private LayeredRendererIndex<T, LayeredRenderable<T, V>> ssoptimizer$index() {
        LayeredRendererIndex<T, LayeredRenderable<T, V>> index = this.ssoptimizer$index;
        if (index == null) {
            index = new LayeredRendererIndex<>(this.layerEnumClass);
            index.backfillFromLayers(this.layers);
            this.ssoptimizer$index = index;
        }
        return index;
    }

    @Overwrite(remap = false)
    public void add(final LayeredRenderable<T, V> renderable) {
        final EnumSet<T> activeLayers = renderable.getActiveLayers();
        if (activeLayers == null) {
            return;
        }
        ssoptimizer$index().add(renderable, activeLayers, this.layers);
    }

    @Overwrite(remap = false)
    public void remove(final LayeredRenderable<T, V> renderable) {
        ssoptimizer$index().remove(renderable, this.layers);
    }

    @Overwrite(remap = false)
    public void clearLayer(final T layer) {
        ssoptimizer$index().clearLayer(layer, this.layers);
    }

    @Overwrite(remap = false)
    public void clearAll() {
        ssoptimizer$index().clearAll(this.layers);
    }

    @Inject(method = "getList(Ljava/lang/Enum;)Ljava/util/List;", at = @At("HEAD"))
    private void ssoptimizer$flushDirtyLayerBeforeRead(final T layer,
                                                       final CallbackInfoReturnable<List<LayeredRenderable<T, V>>> cir) {
        final LayeredRendererIndex<T, LayeredRenderable<T, V>> index = this.ssoptimizer$index;
        if (index != null) {
            index.flushLayerIfDirty(layer, this.layers);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public void ssoptimizer$flushDirtyLayer(final Enum<?> layer) {
        final LayeredRendererIndex<T, LayeredRenderable<T, V>> index = this.ssoptimizer$index;
        if (index != null && this.layerEnumClass.isInstance(layer)) {
            index.flushLayerIfDirty((T) layer, this.layers);
        }
    }

    @Override
    public void ssoptimizer$beginBatchRemove() {
        ssoptimizer$index().beginBatchRemove();
    }

    @Override
    public void ssoptimizer$endBatchRemove() {
        final LayeredRendererIndex<T, LayeredRenderable<T, V>> index = this.ssoptimizer$index;
        if (index != null) {
            index.endBatchRemove(this.layers);
        }
    }

}

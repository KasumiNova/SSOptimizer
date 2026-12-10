package github.kasuminova.ssoptimizer.common.combat;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * {@code LayeredRenderer} 的对象到层集合反向索引与批量移除压缩状态机。
 * 保持各层底层 {@link ArrayList} 的精确插入顺序与按 {@code equals} 的成员语义，
 * 将 {@code add} 去重降为 O(1)、{@code remove} 收窄到实际所在层，并在批删作用域内合并为单遍保序压缩。
 */
public final class LayeredRendererIndex<T extends Enum<T>, E> {

    private final Class<T> layerEnumClass;
    private final HashMap<Object, EnumSet<T>> layersByItem = new HashMap<>();

    private int batchDepth;
    private HashSet<Object> pendingRemoved;
    private EnumSet<T> dirtyLayers;

    public LayeredRendererIndex(final Class<T> layerEnumClass) {
        this.layerEnumClass = layerEnumClass;
    }

    public void backfillFromLayers(final Map<T, List<E>> layers) {
        if (layers == null || layers.isEmpty()) {
            return;
        }
        for (final Map.Entry<T, List<E>> entry : layers.entrySet()) {
            final T layer = entry.getKey();
            final List<E> list = entry.getValue();
            if (layer == null || list == null || list.isEmpty()) {
                continue;
            }
            for (int i = 0, n = list.size(); i < n; i++) {
                final E item = list.get(i);
                EnumSet<T> present = layersByItem.get(item);
                if (present == null) {
                    present = EnumSet.noneOf(layerEnumClass);
                    layersByItem.put(item, present);
                }
                present.add(layer);
            }
        }
    }

    public void add(final E item, final EnumSet<T> activeLayers, final Map<T, List<E>> layers) {
        if (activeLayers == null || activeLayers.isEmpty()) {
            return;
        }
        if (pendingRemoved != null && !pendingRemoved.isEmpty() && pendingRemoved.contains(item)) {
            compactDirtyLayers(layers);
        }
        EnumSet<T> present = layersByItem.get(item);
        for (final T layer : activeLayers) {
            if (present != null && present.contains(layer)) {
                continue;
            }
            List<E> list = layers.get(layer);
            if (list == null) {
                list = new ArrayList<>();
                layers.put(layer, list);
            }
            list.add(item);
            if (present == null) {
                present = EnumSet.noneOf(layerEnumClass);
                layersByItem.put(item, present);
            }
            present.add(layer);
        }
    }

    public void remove(final E item, final Map<T, List<E>> layers) {
        final EnumSet<T> present = layersByItem.remove(item);
        if (present == null || present.isEmpty()) {
            return;
        }
        if (batchDepth > 0) {
            if (pendingRemoved == null) {
                pendingRemoved = new HashSet<>(16);
            }
            if (dirtyLayers == null) {
                dirtyLayers = EnumSet.noneOf(layerEnumClass);
            }
            pendingRemoved.add(item);
            dirtyLayers.addAll(present);
            return;
        }
        for (final T layer : present) {
            final List<E> list = layers.get(layer);
            if (list != null) {
                list.remove(item);
            }
        }
    }

    public void clearLayer(final T layer, final Map<T, List<E>> layers) {
        if (dirtyLayers != null) {
            dirtyLayers.remove(layer);
        }
        final List<E> list = layers.get(layer);
        if (list != null && !list.isEmpty()) {
            for (int i = 0, n = list.size(); i < n; i++) {
                final E item = list.get(i);
                final EnumSet<T> present = layersByItem.get(item);
                if (present != null) {
                    present.remove(layer);
                    if (present.isEmpty()) {
                        layersByItem.remove(item);
                    }
                }
            }
            list.clear();
        }
        if (dirtyLayers != null && dirtyLayers.isEmpty() && pendingRemoved != null) {
            pendingRemoved.clear();
        }
    }

    public void clearAll(final Map<T, List<E>> layers) {
        layersByItem.clear();
        if (dirtyLayers != null) {
            dirtyLayers.clear();
        }
        if (pendingRemoved != null) {
            pendingRemoved.clear();
        }
        for (final List<E> list : layers.values()) {
            if (list != null) {
                list.clear();
            }
        }
    }

    public void flushLayerIfDirty(final T layer, final Map<T, List<E>> layers) {
        if (dirtyLayers == null || dirtyLayers.isEmpty()) {
            return;
        }
        if (dirtyLayers.remove(layer)) {
            final List<E> list = layers.get(layer);
            if (list != null) {
                ObjectRepositoryBatchCompactor.compactList(list, pendingRemoved);
            }
            if (dirtyLayers.isEmpty() && pendingRemoved != null) {
                pendingRemoved.clear();
            }
        }
    }

    public void beginBatchRemove() {
        batchDepth++;
    }

    public void endBatchRemove(final Map<T, List<E>> layers) {
        if (batchDepth <= 0) {
            return;
        }
        batchDepth--;
        if (batchDepth == 0) {
            compactDirtyLayers(layers);
        }
    }

    public void compactDirtyLayers(final Map<T, List<E>> layers) {
        if (dirtyLayers != null && !dirtyLayers.isEmpty()) {
            for (final T layer : dirtyLayers) {
                final List<E> list = layers.get(layer);
                if (list != null) {
                    ObjectRepositoryBatchCompactor.compactList(list, pendingRemoved);
                }
            }
            dirtyLayers.clear();
        }
        if (pendingRemoved != null) {
            pendingRemoved.clear();
        }
    }

    int indexedItemCount() {
        return layersByItem.size();
    }
}

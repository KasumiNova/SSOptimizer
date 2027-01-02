package github.kasuminova.ssoptimizer.common.combat;

import org.jspecify.annotations.Nullable;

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

    private volatile @Nullable Thread batchOwner;

    private @Nullable HashSet<Object> pendingRemoved;
    private @Nullable HashSet<Object> sparePendingRemoved;
    private @Nullable EnumSet<T>      dirtyLayers;
    private @Nullable EnumSet<T>      spareDirtyLayers;

    public LayeredRendererIndex(final Class<T> layerEnumClass) {
        this.layerEnumClass = layerEnumClass;
    }

    public void backfillFromLayers(final @Nullable Map<T, List<E>> layers) {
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

    public void add(final E item, final @Nullable EnumSet<T> activeLayers, final Map<T, List<E>> layers) {
        if (activeLayers == null || activeLayers.isEmpty()) {
            return;
        }
        if (batchOwner == Thread.currentThread()
                && pendingRemoved != null && !pendingRemoved.isEmpty()
                && pendingRemoved.contains(item)) {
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
        if (batchOwner == Thread.currentThread() && batchDepth > 0) {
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
        final boolean isOwner = batchOwner == Thread.currentThread();
        if (isOwner && dirtyLayers != null) {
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
        if (isOwner && dirtyLayers != null && dirtyLayers.isEmpty() && pendingRemoved != null) {
            pendingRemoved.clear();
        }
    }

    public void clearAll(final Map<T, List<E>> layers) {
        layersByItem.clear();
        if (batchOwner == Thread.currentThread()) {
            if (dirtyLayers != null) {
                dirtyLayers.clear();
            }
            if (pendingRemoved != null) {
                pendingRemoved.clear();
            }
        }
        for (final List<E> list : layers.values()) {
            if (list != null) {
                list.clear();
            }
        }
    }

    public void flushLayerIfDirty(final T layer, final Map<T, List<E>> layers) {
        if (batchOwner != Thread.currentThread() || dirtyLayers == null || dirtyLayers.isEmpty()) {
            return;
        }
        if (dirtyLayers.remove(layer)) {
            final List<E> list = layers.get(layer);
            final HashSet<Object> removed = pendingRemoved;
            if (list != null) {
                ObjectRepositoryBatchCompactor.compactList(list, removed);
            }
            if (dirtyLayers.isEmpty() && pendingRemoved == removed && removed != null) {
                removed.clear();
            }
        }
    }

    public void beginBatchRemove() {
        final Thread current = Thread.currentThread();
        final Thread owner = batchOwner;
        if (owner == null) {
            batchOwner = current;
            batchDepth = 1;
            return;
        }
        if (owner != current) {
            throw new IllegalStateException("LayeredRenderer batch remove already owned by thread: " + owner.getName());
        }
        batchDepth++;
    }

    public void endBatchRemove(final Map<T, List<E>> layers) {
        final Thread owner = batchOwner;
        if (owner == null || batchDepth <= 0) {
            return;
        }
        if (owner != Thread.currentThread()) {
            throw new IllegalStateException("LayeredRenderer batch remove owned by another thread: " + owner.getName());
        }
        batchDepth--;
        if (batchDepth == 0) {
            try {
                compactDirtyLayers(layers);
            } finally {
                batchOwner = null;
            }
        }
    }

    public void compactDirtyLayers(final Map<T, List<E>> layers) {
        if (batchOwner != Thread.currentThread()) {
            return;
        }
        if (dirtyLayers == null || dirtyLayers.isEmpty()) {
            if (pendingRemoved != null) {
                pendingRemoved.clear();
            }
            return;
        }
        final EnumSet<T> layersToCompact = dirtyLayers;
        dirtyLayers = spareDirtyLayers;
        spareDirtyLayers = null;
        final HashSet<Object> removed = pendingRemoved;
        pendingRemoved = sparePendingRemoved;
        sparePendingRemoved = null;
        try {
            for (final T layer : layersToCompact) {
                final List<E> list = layers.get(layer);
                if (list != null) {
                    ObjectRepositoryBatchCompactor.compactList(list, removed);
                }
            }
        } finally {
            layersToCompact.clear();
            if (spareDirtyLayers == null) {
                spareDirtyLayers = layersToCompact;
            }
            if (removed != null) {
                removed.clear();
                if (sparePendingRemoved == null) {
                    sparePendingRemoved = removed;
                }
            }
        }
    }

    int indexedItemCount() {
        return layersByItem.size();
    }

}

package github.kasuminova.ssoptimizer.common.combat;

import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * {@code ObjectRepository} 批量移除保序压缩状态机。
 * 批删期间将分类列表的逐个移除延迟合并为每张脏表的单遍双指针就地压缩，
 * 遇到所属线程中途读表、同对象重加或清仓时立即同步压缩，保持原版列表顺序与实例引用不变；
 * 非批量所属线程读取列表时不修改内部脏表状态，避免与主线程批删或压缩阶段并发冲突。
 */
public final class ObjectRepositoryBatchCompactor {

    private int batchDepth;

    private volatile @Nullable Thread batchOwner;

    private @Nullable HashSet<Object> pendingRemoved;
    private @Nullable HashSet<Object> sparePendingRemoved;

    private @Nullable IdentityHashMap<List<?>, Boolean> dirtyLists;

    public boolean isBatchActive() {
        final Thread owner = batchOwner;
        return owner != null && owner == Thread.currentThread() && batchDepth > 0;
    }

    public int batchDepth() {
        return batchDepth;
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
            throw new IllegalStateException("Batch remove already owned by thread: " + owner.getName());
        }
        batchDepth++;
    }

    public void endBatchRemove() {
        final Thread owner = batchOwner;
        if (owner == null || batchDepth <= 0) {
            return;
        }
        if (owner != Thread.currentThread()) {
            throw new IllegalStateException("Batch remove owned by another thread: " + owner.getName());
        }
        batchDepth--;
        if (batchDepth == 0) {
            try {
                compactAll();
            } finally {
                batchOwner = null;
            }
        }
    }

    public void deferRemove(final List<?> list, final Object obj) {
        if (batchOwner != Thread.currentThread() || batchDepth <= 0) {
            throw new IllegalStateException("deferRemove requires an active batch on the current thread");
        }
        if (pendingRemoved == null) {
            pendingRemoved = new HashSet<>(16);
        }
        if (dirtyLists == null) {
            dirtyLists = new IdentityHashMap<>(16);
        }
        pendingRemoved.add(obj);
        dirtyLists.put(list, Boolean.TRUE);
    }

    public void beforeAdd(final Object obj) {
        final Thread owner = batchOwner;
        if (owner == null || owner != Thread.currentThread()) {
            return;
        }
        if (pendingRemoved != null && !pendingRemoved.isEmpty() && pendingRemoved.contains(obj)) {
            compactAll();
        }
    }

    public void compactIfDirty(final @Nullable List<?> list) {
        final Thread owner = batchOwner;
        if (owner == null || list == null || owner != Thread.currentThread()
                || dirtyLists == null || dirtyLists.isEmpty()) {
            return;
        }
        if (dirtyLists.remove(list) != null) {
            final HashSet<Object> removed = pendingRemoved;
            compactList(list, removed);
            if (dirtyLists.isEmpty() && pendingRemoved == removed && removed != null) {
                removed.clear();
            }
        }
    }

    public void compactAll() {
        if (batchOwner != Thread.currentThread()) {
            return;
        }
        if (dirtyLists == null || dirtyLists.isEmpty()) {
            if (pendingRemoved != null) {
                pendingRemoved.clear();
            }
            return;
        }
        final Object[] snapshot = dirtyLists.keySet().toArray();
        dirtyLists.clear();
        final HashSet<Object> removed = pendingRemoved;
        pendingRemoved = sparePendingRemoved;
        sparePendingRemoved = null;
        try {
            for (int i = 0; i < snapshot.length; i++) {
                compactList((List<?>) snapshot[i], removed);
            }
        } finally {
            if (removed != null) {
                removed.clear();
                if (sparePendingRemoved == null) {
                    sparePendingRemoved = removed;
                }
            }
        }
    }

    public void onClear() {
        if (batchOwner != Thread.currentThread()) {
            return;
        }
        if (dirtyLists != null) {
            dirtyLists.clear();
        }
        if (pendingRemoved != null) {
            pendingRemoved.clear();
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static void compactList(final List<?> list, final @Nullable HashSet<Object> removed) {
        final int size = list.size();
        if (size == 0 || removed == null || removed.isEmpty()) {
            return;
        }
        final List raw = list;
        int write = 0;
        for (int read = 0; read < size; read++) {
            final Object item = raw.get(read);
            if (!removed.contains(item)) {
                if (write != read) {
                    raw.set(write, item);
                }
                write++;
            }
        }
        if (write < size) {
            raw.subList(write, size).clear();
        }
    }

}

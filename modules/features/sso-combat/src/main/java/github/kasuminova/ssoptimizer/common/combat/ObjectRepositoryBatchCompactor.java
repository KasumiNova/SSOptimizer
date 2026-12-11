package github.kasuminova.ssoptimizer.common.combat;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * {@code ObjectRepository} 批量移除保序压缩状态机。
 * 批删期间将分类列表的逐个移除延迟合并为每张脏表的单遍双指针就地压缩，
 * 遇到中途读表、同对象重加或清仓时立即同步压缩，保持原版列表顺序与实例引用不变。
 */
public final class ObjectRepositoryBatchCompactor {

    private int batchDepth;
    private HashSet<Object> pendingRemoved;
    private IdentityHashMap<List<?>, Boolean> dirtyLists;

    public boolean isBatchActive() {
        return batchDepth > 0;
    }

    public int batchDepth() {
        return batchDepth;
    }

    public void beginBatchRemove() {
        batchDepth++;
    }

    public void endBatchRemove() {
        if (batchDepth <= 0) {
            return;
        }
        batchDepth--;
        if (batchDepth == 0) {
            compactAll();
        }
    }

    public void deferRemove(final List<?> list, final Object obj) {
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
        if (pendingRemoved != null && !pendingRemoved.isEmpty() && pendingRemoved.contains(obj)) {
            compactAll();
        }
    }

    public void compactIfDirty(final List<?> list) {
        if (list == null || dirtyLists == null || dirtyLists.isEmpty()) {
            return;
        }
        if (dirtyLists.remove(list) != null) {
            compactList(list, pendingRemoved);
            if (dirtyLists.isEmpty()) {
                pendingRemoved.clear();
            }
        }
    }

    public void compactAll() {
        if (dirtyLists != null && !dirtyLists.isEmpty()) {
            for (final List<?> list : dirtyLists.keySet()) {
                compactList(list, pendingRemoved);
            }
            dirtyLists.clear();
        }
        if (pendingRemoved != null) {
            pendingRemoved.clear();
        }
    }

    public void onClear() {
        if (dirtyLists != null) {
            dirtyLists.clear();
        }
        if (pendingRemoved != null) {
            pendingRemoved.clear();
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static void compactList(final List<?> list, final HashSet<Object> removed) {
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

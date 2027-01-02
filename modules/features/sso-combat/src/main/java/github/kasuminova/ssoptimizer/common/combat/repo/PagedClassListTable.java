package github.kasuminova.ssoptimizer.common.combat.repo;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Objects;

public final class PagedClassListTable {

    private static final int PAGE_SHIFT = 5;
    private static final int PAGE_SIZE  = 1 << PAGE_SHIFT;
    private static final int PAGE_MASK  = PAGE_SIZE - 1;

    private static final int INITIAL_PAGE_DIR_LENGTH = 4;

    private static final VarHandle PAGE_DIR_HANDLE  = MethodHandles.arrayElementVarHandle(ArrayList[][].class);
    private static final VarHandle PAGE_SLOT_HANDLE = MethodHandles.arrayElementVarHandle(ArrayList[].class);

    private volatile ArrayList<Object>[][] pages;

    private volatile int clearEpoch;

    // 不可变三元组携带 clearEpoch，配合 volatile 字段避免并发 clear 后旧列表写回污染内联缓存。
    private volatile SlotCacheEntry cache0;
    private volatile SlotCacheEntry cache1;

    private record SlotCacheEntry(int epoch, Class<?> type, ArrayList<Object> list) {
    }

    public ArrayList<Object> getOrCreate(final Class<?> type) {
        Objects.requireNonNull(type, "type");
        final int epoch = this.clearEpoch;
        final SlotCacheEntry c0 = this.cache0;
        if (c0 != null && c0.epoch == epoch && c0.type == type) {
            return c0.list;
        }
        final SlotCacheEntry c1 = this.cache1;
        if (c1 != null && c1.epoch == epoch && c1.type == type) {
            if (this.clearEpoch == epoch) {
                this.cache1 = c0;
                this.cache0 = c1;
            }
            return c1.list;
        }
        final ArrayList<Object> list = getOrCreateBySlot(ClassSlotRegistry.slotOf(type));
        if (this.clearEpoch == epoch) {
            this.cache1 = c0;
            this.cache0 = new SlotCacheEntry(epoch, type, list);
        }
        return list;
    }

    @SuppressWarnings("unchecked")
    public ArrayList<Object> getOrCreateBySlot(final int slotId) {
        final ArrayList<Object>[][] dir = this.pages;
        final int pageIdx = slotId >>> PAGE_SHIFT;
        if (dir != null && pageIdx < dir.length) {
            final ArrayList<Object>[] page = (ArrayList<Object>[]) PAGE_DIR_HANDLE.getAcquire(dir, pageIdx);
            if (page != null) {
                final ArrayList<Object> list = (ArrayList<Object>) PAGE_SLOT_HANDLE.getAcquire(page, slotId & PAGE_MASK);
                if (list != null) {
                    return list;
                }
            }
        }
        return createSlotSlow(slotId);
    }

    @SuppressWarnings("unchecked")
    public ArrayList<Object> getIfPresent(final int slotId) {
        final ArrayList<Object>[][] dir = this.pages;
        final int pageIdx = slotId >>> PAGE_SHIFT;
        if (dir == null || pageIdx >= dir.length) {
            return null;
        }
        final ArrayList<Object>[] page = (ArrayList<Object>[]) PAGE_DIR_HANDLE.getAcquire(dir, pageIdx);
        if (page == null) {
            return null;
        }
        return (ArrayList<Object>) PAGE_SLOT_HANDLE.getAcquire(page, slotId & PAGE_MASK);
    }

    public synchronized void clear() {
        this.clearEpoch++;
        this.cache0 = null;
        this.cache1 = null;
        this.pages = null;
    }

    // 冷未命中仅在每个 (仓库, 类型) 首次访问时触发一次；锁内写时复制扩容目录并通过 volatile 写与原子槽位更新发布，
    // 防止并发扩容覆盖其他线程安装的页，同时保证热路径读取全程无锁。
    @SuppressWarnings("unchecked")
    private synchronized ArrayList<Object> createSlotSlow(final int slotId) {
        if (slotId < 0) {
            throw new IllegalArgumentException("slotId must be non-negative: " + slotId);
        }
        final int pageIdx = slotId >>> PAGE_SHIFT;
        final int offset = slotId & PAGE_MASK;

        ArrayList<Object>[][] dir = this.pages;
        if (dir == null || pageIdx >= dir.length) {
            final int oldLen = dir == null ? 0 : dir.length;
            int newLen = oldLen == 0 ? INITIAL_PAGE_DIR_LENGTH : oldLen;
            while (newLen <= pageIdx) {
                newLen <<= 1;
            }
            final ArrayList<Object>[][] next = new ArrayList[newLen][];
            if (dir != null) {
                System.arraycopy(dir, 0, next, 0, oldLen);
            }
            dir = next;
            this.pages = dir;
        }

        ArrayList<Object>[] page = (ArrayList<Object>[]) PAGE_DIR_HANDLE.getAcquire(dir, pageIdx);
        if (page == null) {
            page = new ArrayList[PAGE_SIZE];
            PAGE_DIR_HANDLE.compareAndSet(dir, pageIdx, null, page);
            page = (ArrayList<Object>[]) PAGE_DIR_HANDLE.getAcquire(dir, pageIdx);
        }

        ArrayList<Object> list = (ArrayList<Object>) PAGE_SLOT_HANDLE.getAcquire(page, offset);
        if (list == null) {
            list = new ArrayList<>();
            PAGE_SLOT_HANDLE.compareAndSet(page, offset, null, list);
            list = (ArrayList<Object>) PAGE_SLOT_HANDLE.getAcquire(page, offset);
        }
        return list;
    }

}

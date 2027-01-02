package github.kasuminova.ssoptimizer.common.combat.repo;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Collection;

public final class FlatObjectHashSet {

    private static final float MAX_LOAD_FACTOR          = 0.65f;
    private static final int   DEFAULT_INITIAL_CAPACITY = 16;

    private static final int MAX_CAPACITY = 1 << 30;

    private static final @Nullable Object[] EMPTY_TABLE = new @Nullable Object[0];

    private @Nullable Object[] table;

    private int size;
    private int threshold;

    public FlatObjectHashSet() {
        this.table = EMPTY_TABLE;
    }

    public FlatObjectHashSet(final int expectedElements) {
        if (expectedElements <= 0) {
            this.table = EMPTY_TABLE;
            return;
        }
        final int capacity = tableSizeFor(expectedElements);
        this.table = new @Nullable Object[capacity];
        this.threshold = calcThreshold(capacity);
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public boolean contains(final @Nullable Object obj) {
        if (obj == null || size == 0) {
            return false;
        }
        final @Nullable Object[] tab = this.table;
        final int mask = tab.length - 1;
        int idx = mixHash(obj) & mask;
        while (true) {
            final Object cur = tab[idx];
            if (cur == null) {
                return false;
            }
            if (cur == obj || cur.equals(obj)) {
                return true;
            }
            idx = (idx + 1) & mask;
        }
    }

    public boolean add(final Object obj) {
        if (obj == null) {
            throw new NullPointerException("FlatObjectHashSet does not allow null elements");
        }
        @Nullable Object[] tab = this.table;
        if (tab.length == 0) {
            tab = new @Nullable Object[DEFAULT_INITIAL_CAPACITY];
            this.table = tab;
            this.threshold = calcThreshold(DEFAULT_INITIAL_CAPACITY);
        }
        final int mask = tab.length - 1;
        int idx = mixHash(obj) & mask;
        while (true) {
            final Object cur = tab[idx];
            if (cur == null) {
                if (this.size >= MAX_CAPACITY - 1 && tab.length >= MAX_CAPACITY) {
                    throw new IllegalStateException("FlatObjectHashSet reached maximum capacity");
                }
                tab[idx] = obj;
                if (++this.size > this.threshold) {
                    rehash();
                }
                return true;
            }
            if (cur == obj || cur.equals(obj)) {
                return false;
            }
            idx = (idx + 1) & mask;
        }
    }

    public boolean remove(final @Nullable Object obj) {
        if (obj == null || size == 0) {
            return false;
        }
        final @Nullable Object[] tab = this.table;
        final int mask = tab.length - 1;
        int idx = mixHash(obj) & mask;
        while (true) {
            final Object cur = tab[idx];
            if (cur == null) {
                return false;
            }
            if (cur == obj || cur.equals(obj)) {
                shiftDelete(tab, idx);
                this.size--;
                return true;
            }
            idx = (idx + 1) & mask;
        }
    }

    public void clear() {
        if (size > 0) {
            Arrays.fill(table, null);
            size = 0;
        }
    }

    public void copyInto(final Collection<Object> target) {
        if (size == 0) {
            return;
        }
        final @Nullable Object[] tab = this.table;
        for (int i = 0; i < tab.length; i++) {
            final Object cur = tab[i];
            if (cur != null) {
                target.add(cur);
            }
        }
    }

    // Backward-shift deletion：将后续探测链中跨越空洞的元素前移回填，避免引入墓碑。
    private static void shiftDelete(final @Nullable Object[] tab, int hole) {
        final int mask = tab.length - 1;
        int probe = (hole + 1) & mask;
        while (true) {
            final Object candidate = tab[probe];
            if (candidate == null) {
                tab[hole] = null;
                return;
            }
            final int ideal = mixHash(candidate) & mask;
            if (((hole - ideal) & mask) < ((probe - ideal) & mask)) {
                tab[hole] = candidate;
                hole = probe;
            }
            probe = (probe + 1) & mask;
        }
    }

    private void rehash() {
        final @Nullable Object[] oldTable = this.table;
        final int oldCap = oldTable.length;
        if (oldCap >= MAX_CAPACITY) {
            // 始终保留至少一个空槽，保证线性探测循环不会退化为死循环。
            this.threshold = MAX_CAPACITY - 1;
            return;
        }
        final int newCap = oldCap << 1;
        final @Nullable Object[] newTable = new @Nullable Object[newCap];
        final int mask = newCap - 1;
        for (int i = 0; i < oldCap; i++) {
            final Object key = oldTable[i];
            if (key == null) {
                continue;
            }
            int idx = mixHash(key) & mask;
            while (newTable[idx] != null) {
                idx = (idx + 1) & mask;
            }
            newTable[idx] = key;
        }
        this.table = newTable;
        this.threshold = calcThreshold(newCap);
    }

    private static int mixHash(final Object key) {
        final int h = key.hashCode();
        return h ^ (h >>> 16);
    }

    private static int calcThreshold(final int capacity) {
        return Math.min(capacity - 1, Math.max(1, (int) (capacity * MAX_LOAD_FACTOR)));
    }

    private static int tableSizeFor(final int expectedElements) {
        final long minCap = (long) Math.ceil(expectedElements / (double) MAX_LOAD_FACTOR) + 1L;
        if (minCap <= DEFAULT_INITIAL_CAPACITY) {
            return DEFAULT_INITIAL_CAPACITY;
        }
        if (minCap >= MAX_CAPACITY) {
            return MAX_CAPACITY;
        }
        int n = (int) minCap - 1;
        n |= n >>> 1;
        n |= n >>> 2;
        n |= n >>> 4;
        n |= n >>> 8;
        n |= n >>> 16;
        return n + 1;
    }

}

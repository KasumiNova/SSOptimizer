package github.kasuminova.ssoptimizer.common.save.xstream;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.HashMap;

/**
 * 面向 ReferenceByIdUnmarshaller 的紧凑 ID 索引表。
 * 对 1..6 位无前导零的 36 进制小写字母数字 ID（涵盖全部原版十进制与 SSO 36 进制序号）建立无碰撞整数映射：
 * 连续密集序号直接落入扁平数组 O(1) 存取，稀疏整数落入 Int2ObjectOpenHashMap，非标准串回退 HashMap。
 */
public final class FastIdLookupTable {

    private static final int   INITIAL_DENSE_CAPACITY = 1024;
    private static final int   MAX_DENSE_CAPACITY     = 2_097_152;
    private static final int   MAX_DENSE_GAP          = 16_384;
    private static final float SPARSE_LOAD_FACTOR     = 0.65f;

    private @Nullable Object[] dense;

    private int denseSize;

    private @Nullable Int2ObjectOpenHashMap<Object> sparseInt;
    private @Nullable HashMap<String, Object>       fallbackString;

    public FastIdLookupTable(final int expectedEntries) {
        final int denseCap = clampPowerOfTwo(Math.max(INITIAL_DENSE_CAPACITY, expectedEntries));
        this.dense = new @Nullable Object[denseCap];
    }

    public @Nullable Object get(final @Nullable String key) {
        final int parsed = parseBijectiveBase36(key);
        if (parsed >= 0) {
            if (parsed < dense.length) {
                return dense[parsed];
            }
            return sparseInt != null ? sparseInt.get(parsed) : null;
        }
        return fallbackString != null ? fallbackString.get(key) : null;
    }

    public boolean containsKey(final @Nullable String key) {
        return get(key) != null;
    }

    public void put(final String key, final Object value) {
        final int parsed = parseBijectiveBase36(key);
        if (parsed >= 0) {
            if (parsed < dense.length) {
                if (dense[parsed] == null) {
                    denseSize++;
                }
                dense[parsed] = value;
                return;
            }
            if (parsed < MAX_DENSE_CAPACITY && parsed <= dense.length + Math.max(dense.length, MAX_DENSE_GAP)) {
                growDenseTo(parsed + 1);
                if (dense[parsed] == null) {
                    denseSize++;
                }
                dense[parsed] = value;
                return;
            }
            if (sparseInt == null) {
                sparseInt = new Int2ObjectOpenHashMap<>(1024, SPARSE_LOAD_FACTOR);
            }
            sparseInt.put(parsed, value);
            return;
        }
        if (fallbackString == null) {
            fallbackString = new HashMap<>(64);
        }
        fallbackString.put(key, value);
    }

    public int size() {
        return denseSize
                + (sparseInt != null ? sparseInt.size() : 0)
                + (fallbackString != null ? fallbackString.size() : 0);
    }

    /**
     * 将 1..6 位无前导零的小写 36 进制串双射到非负 int；超出 int 上限或不满足格式返回 -1。
     */
    public static int parseBijectiveBase36(final @Nullable String key) {
        if (key == null) {
            return -1;
        }
        final int len = key.length();
        if (len == 0 || len > 6) {
            return -1;
        }
        final char c0 = key.charAt(0);
        if (len > 1 && c0 == '0') {
            return -1;
        }
        final int d0 = digit36(c0);
        if (d0 < 0) {
            return -1;
        }
        long acc = d0;
        for (int i = 1; i < len; i++) {
            final int d = digit36(key.charAt(i));
            if (d < 0) {
                return -1;
            }
            acc = acc * 36L + d;
        }
        return acc <= Integer.MAX_VALUE ? (int) acc : -1;
    }

    private static int digit36(final char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'z') {
            return c - 'a' + 10;
        }
        return -1;
    }

    private void growDenseTo(final int minCapacity) {
        final int oldLen = dense.length;
        final int nextCap = clampPowerOfTwo(Math.max(oldLen * 2, minCapacity));
        dense = Arrays.copyOf(dense, nextCap);
        if (sparseInt != null && !sparseInt.isEmpty()) {
            final var it = sparseInt.int2ObjectEntrySet().fastIterator();
            while (it.hasNext()) {
                final var entry = it.next();
                final int k = entry.getIntKey();
                if (k < nextCap) {
                    if (dense[k] == null) {
                        denseSize++;
                    }
                    dense[k] = entry.getValue();
                    it.remove();
                }
            }
        }
    }

    private static int clampPowerOfTwo(final int target) {
        int cap = INITIAL_DENSE_CAPACITY;
        while (cap < target && cap < MAX_DENSE_CAPACITY) {
            cap <<= 1;
        }
        return Math.min(cap, MAX_DENSE_CAPACITY);
    }

}

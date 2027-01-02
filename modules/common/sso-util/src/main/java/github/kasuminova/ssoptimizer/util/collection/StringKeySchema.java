package github.kasuminova.ssoptimizer.util.collection;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * 不可变共享字符串键模式，用于同构表行（例如 CSV 行或固定字段集合）共享同一份键到槽位下标的查找表。
 * 线程安全，构建后不可修改。
 */
public final class StringKeySchema {

    private static final int      MIN_TABLE_CAPACITY = 8;
    private static final String[] EMPTY_KEYS         = new String[0];
    private static final int[]    EMPTY_SLOTS        = new int[0];

    private final String[]           uniqueKeys;
    private final @Nullable String[] hashKeys;

    private final int[] columnToSlot;
    private final int[] hashSlots;
    private final int   mask;

    private StringKeySchema(final String[] uniqueKeys,
                            final int[] columnToSlot,
                            final @Nullable String[] hashKeys,
                            final int[] hashSlots,
                            final int mask) {
        this.uniqueKeys = uniqueKeys;
        this.columnToSlot = columnToSlot;
        this.hashKeys = hashKeys;
        this.hashSlots = hashSlots;
        this.mask = mask;
    }

    /**
     * 按原始列名序列构造共享键模式。若输入包含重复列名，重复列将映射到同一个唯一槽位（按后写覆盖前写语义）。
     *
     * @param columnNames 列名数组，元素不得为 {@code null}
     */
    public static StringKeySchema of(final String[] columnNames) {
        return ofWithOptionalKey(columnNames, null);
    }

    /**
     * 按原始列名序列构造共享键模式，并可额外预留一个不计入 {@link #columnCount()} 的可选键槽位。
     * 调用方后续对该键写入时可直接命中固定槽位，避免触发 {@link SchemaStringMap} 升格为 {@link StringMap}。
     * 若 {@code optionalKey} 已出现在 {@code columnNames} 中，则复用已有槽位。
     *
     * @param columnNames 列名数组，元素不得为 {@code null}
     * @param optionalKey 可选预留键，为 {@code null} 时与 {@link #of(String[])} 等价
     */
    public static StringKeySchema ofWithOptionalKey(final String[] columnNames, final @Nullable String optionalKey) {
        Objects.requireNonNull(columnNames, "columnNames");
        final int colCount = columnNames.length;
        if (colCount == 0 && optionalKey == null) {
            return new StringKeySchema(EMPTY_KEYS, EMPTY_SLOTS, EMPTY_KEYS, EMPTY_SLOTS, -1);
        }

        final int maxKeys = colCount + (optionalKey != null ? 1 : 0);
        // 共享表负载因子控制在 <= 0.5，以换取接近 O(1) 单步命中的只读查询速度。
        int capacity = MIN_TABLE_CAPACITY;
        while (capacity < maxKeys * 2) {
            capacity <<= 1;
        }
        final int mask = capacity - 1;
        final @Nullable String[] hashKeys = new @Nullable String[capacity];
        final int[] hashSlots = new int[capacity];
        Arrays.fill(hashSlots, -1);

        final @Nullable String[] uniqueBuf = new @Nullable String[maxKeys];
        final int[] colToSlot = colCount == 0 ? EMPTY_SLOTS : new int[colCount];
        int uniqueCount = 0;

        for (int i = 0; i < colCount; i++) {
            final String key = Objects.requireNonNull(columnNames[i], "columnNames[" + i + "]");
            final int h = key.hashCode();
            int pos = StringMap.mix(h) & mask;
            while (true) {
                final String existing = hashKeys[pos];
                if (existing == null) {
                    final int slot = uniqueCount++;
                    uniqueBuf[slot] = key;
                    hashKeys[pos] = key;
                    hashSlots[pos] = slot;
                    colToSlot[i] = slot;
                    break;
                }
                if (existing == key || (existing.hashCode() == h && existing.equals(key))) {
                    colToSlot[i] = hashSlots[pos];
                    break;
                }
                pos = (pos + 1) & mask;
            }
        }

        if (optionalKey != null) {
            final int h = optionalKey.hashCode();
            int pos = StringMap.mix(h) & mask;
            while (true) {
                final String existing = hashKeys[pos];
                if (existing == null) {
                    final int slot = uniqueCount++;
                    uniqueBuf[slot] = optionalKey;
                    hashKeys[pos] = optionalKey;
                    hashSlots[pos] = slot;
                    break;
                }
                if (existing == optionalKey || (existing.hashCode() == h && existing.equals(optionalKey))) {
                    break;
                }
                pos = (pos + 1) & mask;
            }
        }

        final String[] uniqueKeys = new String[uniqueCount];
        for (int i = 0; i < uniqueCount; i++) {
            uniqueKeys[i] = Objects.requireNonNull(uniqueBuf[i]);
        }
        return new StringKeySchema(uniqueKeys, colToSlot, hashKeys, hashSlots, mask);
    }

    /**
     * 唯一键（槽位）总数。
     */
    public int slotCount() {
        return uniqueKeys.length;
    }

    /**
     * 原始列数（含重复列）。
     */
    public int columnCount() {
        return columnToSlot.length;
    }

    /**
     * 根据原始列下标返回对应的唯一槽位下标。
     */
    public int slotForColumn(final int columnIndex) {
        return columnToSlot[columnIndex];
    }

    /**
     * 根据唯一槽位下标返回对应的键。
     */
    public String keyAt(final int slot) {
        return uniqueKeys[slot];
    }

    /**
     * 返回键对应的槽位下标；若该键不在模式中则返回 {@code -1}。
     */
    public int indexOf(final @Nullable String key) {
        if (key == null || mask < 0) {
            return -1;
        }
        final @Nullable String[] ks = hashKeys;
        final int m = mask;
        final int h = key.hashCode();
        int pos = StringMap.mix(h) & m;
        String k = ks[pos];
        if (k == key) {
            return hashSlots[pos];
        }
        if (k == null) {
            return -1;
        }
        if (k.hashCode() == h && k.equals(key)) {
            return hashSlots[pos];
        }
        while (true) {
            pos = (pos + 1) & m;
            k = ks[pos];
            if (k == null) {
                return -1;
            }
            if (k == key || (k.hashCode() == h && k.equals(key))) {
                return hashSlots[pos];
            }
        }
    }

}

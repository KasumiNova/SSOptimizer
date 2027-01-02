package github.kasuminova.ssoptimizer.common.campaign;

import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;

public final class FactionRelationIndex<R> {

    private static final int INITIAL_TABLE_CAPACITY  = 16;
    private static final int INITIAL_MATRIX_CAPACITY = 16;

    private static final VarHandle ROW_ARRAY_HANDLE = MethodHandles.arrayElementVarHandle(Object[][].class);
    private static final VarHandle CELL_HANDLE      = MethodHandles.arrayElementVarHandle(Object[].class);

    // 写路径先通过 release 发布矩阵元素，再通过 volatile 发布新 IdTable，保证无锁读路径看到完整槽位。
    private volatile IdTable idTable;

    private volatile @Nullable Object[] @Nullable [] rows;

    private int nextId;

    public FactionRelationIndex() {
        this.idTable = new IdTable(INITIAL_TABLE_CAPACITY);
        this.rows = new @Nullable Object[INITIAL_MATRIX_CAPACITY][];
    }

    public @Nullable R get(final @Nullable String id1, final @Nullable String id2) {
        if (id1 == null || id2 == null) {
            return null;
        }
        final IdTable table = this.idTable;
        final int rowIdx = table.find(id1);
        if (rowIdx < 0) {
            return null;
        }
        final int colIdx = (id1 == id2) ? rowIdx : table.find(id2);
        if (colIdx < 0) {
            return null;
        }
        final @Nullable Object[] @Nullable [] matrix = this.rows;
        if (rowIdx >= matrix.length) {
            return null;
        }
        final @Nullable Object[] row = (@Nullable Object[]) ROW_ARRAY_HANDLE.getAcquire(matrix, rowIdx);
        if (row == null || colIdx >= row.length) {
            return null;
        }
        @SuppressWarnings("unchecked") final R value = (R) CELL_HANDLE.getAcquire(row, colIdx);
        return value;
    }

    public synchronized void put(final @Nullable String id1,
                                 final @Nullable String id2,
                                 final @Nullable R value,
                                 final boolean symmetric) {
        if (id1 == null || id2 == null || value == null) {
            return;
        }
        IdTable table = this.idTable;
        int rowIdx = table.find(id1);
        boolean tableChanged = false;
        if (rowIdx < 0) {
            rowIdx = this.nextId++;
            table = table.withEntry(id1, rowIdx);
            tableChanged = true;
        }
        int colIdx;
        if (id1 == id2 || id1.equals(id2)) {
            colIdx = rowIdx;
        } else {
            colIdx = table.find(id2);
            if (colIdx < 0) {
                colIdx = this.nextId++;
                table = table.withEntry(id2, colIdx);
                tableChanged = true;
            }
        }

        writeCell(rowIdx, colIdx, value);
        if (symmetric && rowIdx != colIdx) {
            writeCell(colIdx, rowIdx, value);
        }
        if (tableChanged) {
            this.idTable = table;
        }
    }

    private void writeCell(final int rowIdx, final int colIdx, final R value) {
        @Nullable Object[] @Nullable [] matrix = this.rows;
        if (rowIdx >= matrix.length) {
            final int newLen = growCapacity(matrix.length, rowIdx + 1);
            final @Nullable Object[] @Nullable [] expanded = Arrays.copyOf(matrix, newLen);
            this.rows = expanded;
            matrix = expanded;
        }
        @Nullable Object[] row = (@Nullable Object[]) ROW_ARRAY_HANDLE.getAcquire(matrix, rowIdx);
        if (row == null) {
            final int newColLen = growCapacity(INITIAL_MATRIX_CAPACITY, colIdx + 1);
            row = new @Nullable Object[newColLen];
            CELL_HANDLE.setRelease(row, colIdx, value);
            ROW_ARRAY_HANDLE.setRelease(matrix, rowIdx, row);
            return;
        }
        if (colIdx >= row.length) {
            final int newColLen = growCapacity(row.length, colIdx + 1);
            final @Nullable Object[] expandedRow = Arrays.copyOf(row, newColLen);
            CELL_HANDLE.setRelease(expandedRow, colIdx, value);
            ROW_ARRAY_HANDLE.setRelease(matrix, rowIdx, expandedRow);
            return;
        }
        CELL_HANDLE.setRelease(row, colIdx, value);
    }

    private static int growCapacity(final int current, final int minRequired) {
        int cap = Math.max(current, INITIAL_MATRIX_CAPACITY);
        while (cap < minRequired) {
            cap <<= 1;
        }
        return cap;
    }

    private static final class IdTable {

        private final @Nullable String[] keys;

        private final int[] ids;
        private final int   mask;
        private final int   size;

        private IdTable(final int capacity) {
            this.keys = new @Nullable String[capacity];
            this.ids = new int[capacity];
            this.mask = capacity - 1;
            this.size = 0;
        }

        private IdTable(final @Nullable String[] keys, final int[] ids, final int size) {
            this.keys = keys;
            this.ids = ids;
            this.mask = keys.length - 1;
            this.size = size;
        }

        private int find(final String id) {
            final @Nullable String[] tableKeys = this.keys;
            final int tableMask = this.mask;
            int slot = mixHash(id.hashCode()) & tableMask;
            while (true) {
                final String existing = tableKeys[slot];
                if (existing == null) {
                    return -1;
                }
                if (existing == id || existing.equals(id)) {
                    return this.ids[slot];
                }
                slot = (slot + 1) & tableMask;
            }
        }

        private IdTable withEntry(final String key, final int id) {
            final int nextSize = this.size + 1;
            if ((nextSize << 1) > this.keys.length) {
                final int newCap = this.keys.length << 1;
                final @Nullable String[] newKeys = new @Nullable String[newCap];
                final int[] newIds = new int[newCap];
                final int newMask = newCap - 1;
                for (int i = 0; i < this.keys.length; i++) {
                    final String existing = this.keys[i];
                    if (existing != null) {
                        insertUnchecked(newKeys, newIds, newMask, existing, this.ids[i]);
                    }
                }
                insertUnchecked(newKeys, newIds, newMask, key, id);
                return new IdTable(newKeys, newIds, nextSize);
            }
            final @Nullable String[] newKeys = Arrays.copyOf(this.keys, this.keys.length);
            final int[] newIds = Arrays.copyOf(this.ids, this.ids.length);
            insertUnchecked(newKeys, newIds, this.mask, key, id);
            return new IdTable(newKeys, newIds, nextSize);
        }

        private static void insertUnchecked(final @Nullable String[] targetKeys,
                                            final int[] targetIds,
                                            final int targetMask,
                                            final String key,
                                            final int id) {
            int slot = mixHash(key.hashCode()) & targetMask;
            while (targetKeys[slot] != null) {
                slot = (slot + 1) & targetMask;
            }
            targetKeys[slot] = key;
            targetIds[slot] = id;
        }

        private static int mixHash(final int hash) {
            return hash ^ (hash >>> 16);
        }

    }

}

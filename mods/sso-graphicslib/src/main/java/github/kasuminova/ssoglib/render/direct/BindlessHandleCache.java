package github.kasuminova.ssoglib.render.direct;

import java.util.Arrays;
import java.util.function.LongConsumer;

final class BindlessHandleCache {

    private static final int EMPTY_KEY        = 0;
    private static final int INITIAL_CAPACITY = 256;

    private int[]  keys      = new int[INITIAL_CAPACITY];
    private long[] values    = new long[INITIAL_CAPACITY];
    private int    mask      = INITIAL_CAPACITY - 1;
    private int    size;
    private int    threshold = (int) (INITIAL_CAPACITY * 0.65f);

    long get(int textureId) {
        if (textureId <= 0) {
            return 0L;
        }
        int slot = mix(textureId) & mask;
        while (true) {
            int k = keys[slot];
            if (k == EMPTY_KEY) {
                return 0L;
            }
            if (k == textureId) {
                return values[slot];
            }
            slot = (slot + 1) & mask;
        }
    }

    void put(int textureId, long handle) {
        if (textureId <= 0 || handle == 0L) {
            return;
        }
        if (size + 1 >= threshold) {
            rehash(keys.length * 2);
        }
        int slot = mix(textureId) & mask;
        while (true) {
            int k = keys[slot];
            if (k == EMPTY_KEY) {
                keys[slot] = textureId;
                values[slot] = handle;
                size++;
                return;
            }
            if (k == textureId) {
                values[slot] = handle;
                return;
            }
            slot = (slot + 1) & mask;
        }
    }

    long remove(int textureId) {
        if (textureId <= 0 || size == 0) {
            return 0L;
        }
        int slot = mix(textureId) & mask;
        while (true) {
            int k = keys[slot];
            if (k == EMPTY_KEY) {
                return 0L;
            }
            if (k == textureId) {
                long removed = values[slot];
                shiftBackFrom(slot);
                size--;
                return removed;
            }
            slot = (slot + 1) & mask;
        }
    }

    void clearAll(LongConsumer onHandle) {
        if (size == 0) {
            return;
        }
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] != EMPTY_KEY) {
                long h = values[i];
                keys[i] = EMPTY_KEY;
                values[i] = 0L;
                if (h != 0L) {
                    onHandle.accept(h);
                }
            }
        }
        size = 0;
    }

    int size() {
        return size;
    }

    private void shiftBackFrom(int hole) {
        int next = (hole + 1) & mask;
        while (true) {
            int k = keys[next];
            if (k == EMPTY_KEY) {
                keys[hole] = EMPTY_KEY;
                values[hole] = 0L;
                return;
            }
            int ideal = mix(k) & mask;
            if (isCyclicBetween(hole, ideal, next)) {
                keys[hole] = k;
                values[hole] = values[next];
                hole = next;
            }
            next = (next + 1) & mask;
        }
    }

    private static boolean isCyclicBetween(int hole, int ideal, int next) {
        if (hole <= next) {
            return ideal <= hole || ideal > next;
        }
        return ideal <= hole && ideal > next;
    }

    private void rehash(int newCapacity) {
        int[] oldKeys = keys;
        long[] oldValues = values;
        keys = new int[newCapacity];
        values = new long[newCapacity];
        mask = newCapacity - 1;
        threshold = (int) (newCapacity * 0.65f);
        size = 0;
        for (int i = 0; i < oldKeys.length; i++) {
            int k = oldKeys[i];
            if (k != EMPTY_KEY) {
                put(k, oldValues[i]);
            }
        }
    }

    private static int mix(int x) {
        int h = x * 0x9E3779B9;
        return h ^ (h >>> 16);
    }

    static final class FrameIndexTable {

        private int[]  keys      = new int[INITIAL_CAPACITY];
        private int[]  indices   = new int[INITIAL_CAPACITY];
        private long[] handles   = new long[INITIAL_CAPACITY];
        private int    mask      = INITIAL_CAPACITY - 1;
        private int    count;
        private int    threshold = (int) (INITIAL_CAPACITY * 0.65f);

        void reset() {
            if (count > 0) {
                Arrays.fill(keys, EMPTY_KEY);
                count = 0;
            }
        }

        int getIndex(int textureId) {
            int slot = mix(textureId) & mask;
            while (true) {
                int k = keys[slot];
                if (k == EMPTY_KEY) {
                    return -1;
                }
                if (k == textureId) {
                    return indices[slot];
                }
                slot = (slot + 1) & mask;
            }
        }

        int add(int textureId, long handle) {
            if (count + 1 >= threshold) {
                rehash(keys.length * 2);
            }
            int idx = count;
            if (idx >= handles.length) {
                handles = Arrays.copyOf(handles, handles.length * 2);
            }
            handles[idx] = handle;
            int slot = mix(textureId) & mask;
            while (keys[slot] != EMPTY_KEY) {
                slot = (slot + 1) & mask;
            }
            keys[slot] = textureId;
            indices[slot] = idx;
            count = idx + 1;
            return idx;
        }

        int count() {
            return count;
        }

        long[] handlesArray() {
            return handles;
        }

        private void rehash(int newCapacity) {
            int[] oldKeys = keys;
            int[] oldIndices = indices;
            keys = new int[newCapacity];
            indices = new int[newCapacity];
            mask = newCapacity - 1;
            threshold = (int) (newCapacity * 0.65f);
            for (int i = 0; i < oldKeys.length; i++) {
                int k = oldKeys[i];
                if (k != EMPTY_KEY) {
                    int slot = mix(k) & mask;
                    while (keys[slot] != EMPTY_KEY) {
                        slot = (slot + 1) & mask;
                    }
                    keys[slot] = k;
                    indices[slot] = oldIndices[i];
                }
            }
        }

    }

}

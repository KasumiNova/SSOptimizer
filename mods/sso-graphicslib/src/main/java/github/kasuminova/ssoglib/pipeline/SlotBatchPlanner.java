package github.kasuminova.ssoglib.pipeline;

import java.util.Arrays;

public final class SlotBatchPlanner {

    public static final int ABSENT_INDEX        = 0xFFFF;
    public static final int MAX_SUPPORTED_SLOTS = 32;

    private static final int INITIAL_BATCH_CAPACITY    = 16;
    private static final int INITIAL_INSTANCE_CAPACITY = 512;

    private int[] batchStart         = new int[INITIAL_BATCH_CAPACITY];
    private int[] batchLength        = new int[INITIAL_BATCH_CAPACITY];
    private int[] batchSlotOffset    = new int[INITIAL_BATCH_CAPACITY];
    private int[] batchSlotCount     = new int[INITIAL_BATCH_CAPACITY];
    private int[] allBatchSlotTexIds = new int[INITIAL_BATCH_CAPACITY * MAX_SUPPORTED_SLOTS];
    private int   batchCount;
    private int   totalSlotCursor;

    private int[] packedLo = new int[INITIAL_INSTANCE_CAPACITY];
    private int[] packedHi = new int[INITIAL_INSTANCE_CAPACITY];

    private final int[] currentSlots = new int[MAX_SUPPORTED_SLOTS];

    public static int packIndexPair(int first, int second) {
        return (first & 0xFFFF) | ((second & 0xFFFF) << 16);
    }

    public static int unpackFirst(int packed) {
        return packed & 0xFFFF;
    }

    public static int unpackSecond(int packed) {
        return (packed >>> 16) & 0xFFFF;
    }

    public void plan(MrtFrameData data, int segStart, int segCount, int maxSlots, int maxBatchInstances) {
        if (maxSlots < 4 || maxSlots > MAX_SUPPORTED_SLOTS) {
            throw new IllegalArgumentException("maxSlots 必须在 [4, 32] 范围内: " + maxSlots);
        }
        if (maxBatchInstances <= 0) {
            throw new IllegalArgumentException("maxBatchInstances 必须为正数: " + maxBatchInstances);
        }
        batchCount = 0;
        totalSlotCursor = 0;
        if (segCount <= 0) {
            return;
        }
        ensureInstanceCapacity(segCount);

        int curStart = segStart;
        int curCount = 0;
        int curSlotCount = 0;

        for (int local = 0; local < segCount; local++) {
            int i = segStart + local;
            int t0 = data.baseTex(i);
            int t1 = data.matTex(i);
            int t2 = data.normTex(i);
            int t3 = data.surfTex(i);

            int needed = countMissingSlots(curSlotCount, t0, t1, t2, t3);
            if (curCount > 0 && (curCount >= maxBatchInstances || curSlotCount + needed > maxSlots)) {
                commitBatch(curStart, curCount, curSlotCount);
                curStart = i;
                curCount = 0;
                curSlotCount = 0;
            }

            int s0 = findOrAddSlot(curSlotCount, t0);
            if (s0 == curSlotCount) {
                curSlotCount++;
            }
            int s1 = ABSENT_INDEX;
            if (t1 > 0) {
                s1 = findOrAddSlot(curSlotCount, t1);
                if (s1 == curSlotCount) {
                    curSlotCount++;
                }
            }
            int s2 = ABSENT_INDEX;
            if (t2 > 0) {
                s2 = findOrAddSlot(curSlotCount, t2);
                if (s2 == curSlotCount) {
                    curSlotCount++;
                }
            }
            int s3 = ABSENT_INDEX;
            if (t3 > 0) {
                s3 = findOrAddSlot(curSlotCount, t3);
                if (s3 == curSlotCount) {
                    curSlotCount++;
                }
            }

            packedLo[local] = packIndexPair(s0, s1);
            packedHi[local] = packIndexPair(s2, s3);
            curCount++;
        }

        if (curCount > 0) {
            commitBatch(curStart, curCount, curSlotCount);
        }
    }

    public int batchCount() {
        return batchCount;
    }

    public int batchStart(int batchIndex) {
        return batchStart[batchIndex];
    }

    public int batchLength(int batchIndex) {
        return batchLength[batchIndex];
    }

    public int batchSlotCount(int batchIndex) {
        return batchSlotCount[batchIndex];
    }

    public int batchSlotTexture(int batchIndex, int slotIndex) {
        return allBatchSlotTexIds[batchSlotOffset[batchIndex] + slotIndex];
    }

    public int packedLo(int localIndex) {
        return packedLo[localIndex];
    }

    public int packedHi(int localIndex) {
        return packedHi[localIndex];
    }

    private int countMissingSlots(int curSlotCount, int t0, int t1, int t2, int t3) {
        int needed = 0;
        if (findSlot(curSlotCount, t0) < 0) {
            needed++;
        }
        if (t1 > 0 && t1 != t0 && findSlot(curSlotCount, t1) < 0) {
            needed++;
        }
        if (t2 > 0 && t2 != t0 && t2 != t1 && findSlot(curSlotCount, t2) < 0) {
            needed++;
        }
        if (t3 > 0 && t3 != t0 && t3 != t1 && t3 != t2 && findSlot(curSlotCount, t3) < 0) {
            needed++;
        }
        return needed;
    }

    private int findSlot(int curSlotCount, int texId) {
        for (int s = 0; s < curSlotCount; s++) {
            if (currentSlots[s] == texId) {
                return s;
            }
        }
        return -1;
    }

    private int findOrAddSlot(int curSlotCount, int texId) {
        int existing = findSlot(curSlotCount, texId);
        if (existing >= 0) {
            return existing;
        }
        currentSlots[curSlotCount] = texId;
        return curSlotCount;
    }

    private void commitBatch(int start, int count, int slotCount) {
        int b = batchCount;
        ensureBatchCapacity(b + 1);
        ensureSlotStorage(totalSlotCursor + slotCount);
        batchStart[b] = start;
        batchLength[b] = count;
        batchSlotOffset[b] = totalSlotCursor;
        batchSlotCount[b] = slotCount;
        System.arraycopy(currentSlots, 0, allBatchSlotTexIds, totalSlotCursor, slotCount);
        totalSlotCursor += slotCount;
        batchCount = b + 1;
    }

    private void ensureInstanceCapacity(int required) {
        if (required <= packedLo.length) {
            return;
        }
        int next = packedLo.length * 2;
        while (next < required) {
            next *= 2;
        }
        packedLo = Arrays.copyOf(packedLo, next);
        packedHi = Arrays.copyOf(packedHi, next);
    }

    private void ensureBatchCapacity(int required) {
        if (required <= batchStart.length) {
            return;
        }
        int next = batchStart.length * 2;
        while (next < required) {
            next *= 2;
        }
        batchStart = Arrays.copyOf(batchStart, next);
        batchLength = Arrays.copyOf(batchLength, next);
        batchSlotOffset = Arrays.copyOf(batchSlotOffset, next);
        batchSlotCount = Arrays.copyOf(batchSlotCount, next);
    }

    private void ensureSlotStorage(int required) {
        if (required <= allBatchSlotTexIds.length) {
            return;
        }
        int next = allBatchSlotTexIds.length * 2;
        while (next < required) {
            next *= 2;
        }
        allBatchSlotTexIds = Arrays.copyOf(allBatchSlotTexIds, next);
    }

}

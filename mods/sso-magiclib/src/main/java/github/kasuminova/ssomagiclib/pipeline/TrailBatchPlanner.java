package github.kasuminova.ssomagiclib.pipeline;

import java.util.Arrays;

/**
 * 将同层可见轨迹按混合模式归组，并在组内按最大纹理槽位上限切分为多纹理合批批次。
 * 非线程安全，仅限单线程（主线程录制阶段）复用同一实例。
 */
public final class TrailBatchPlanner {

    public static final int MAX_SUPPORTED_SLOTS = 32;

    private static final int INITIAL_GROUP_CAPACITY = 8;

    private int[]       groupBlendSrc       = new int[INITIAL_GROUP_CAPACITY];
    private int[]       groupBlendDst       = new int[INITIAL_GROUP_CAPACITY];
    private int[]       groupCounts         = new int[INITIAL_GROUP_CAPACITY];
    private int[]       groupOffsets        = new int[INITIAL_GROUP_CAPACITY];
    private int[]       trailGroupIds       = new int[128];
    private int[]       groupedTrailIndices = new int[128];
    private final int[] currentSlots        = new int[MAX_SUPPORTED_SLOTS];

    public void plan(TrailFrameData data, int maxTextureSlots) {
        data.resetPlan();
        int trailCount = data.trailCount();
        if (trailCount <= 0) {
            return;
        }
        int slotLimit = Math.max(1, Math.min(maxTextureSlots, MAX_SUPPORTED_SLOTS));
        ensureTrailScratch(trailCount);

        int groupCount = 0;
        for (int t = 0; t < trailCount; t++) {
            int src = data.trailBlendSrc(t);
            int dst = data.trailBlendDst(t);
            int g = findOrAddGroup(groupCount, src, dst);
            if (g == groupCount) {
                groupCount++;
            }
            trailGroupIds[t] = g;
            groupCounts[g]++;
        }

        int cursor = 0;
        for (int g = 0; g < groupCount; g++) {
            groupOffsets[g] = cursor;
            cursor += groupCounts[g];
            groupCounts[g] = 0;
        }

        for (int t = 0; t < trailCount; t++) {
            int g = trailGroupIds[t];
            int pos = groupOffsets[g] + groupCounts[g]++;
            groupedTrailIndices[pos] = t;
        }

        int orderPos = 0;
        int quadCursor = 0;
        for (int g = 0; g < groupCount; g++) {
            int gStart = groupOffsets[g];
            int gCount = groupCounts[g];
            if (gCount <= 0) {
                continue;
            }
            int blendSrc = groupBlendSrc[g];
            int blendDst = groupBlendDst[g];

            int batchStart = orderPos;
            int slotCount = 0;
            for (int k = 0; k < gCount; k++) {
                int trailIdx = groupedTrailIndices[gStart + k];
                int texId = data.trailTexId(trailIdx);
                int slot;
                if (texId <= 0) {
                    slot = -1;
                } else {
                    slot = findSlot(currentSlots, slotCount, texId);
                    if (slot < 0) {
                        if (slotCount == slotLimit) {
                            data.addBatch(blendSrc, blendDst, batchStart, orderPos - batchStart, currentSlots, slotCount);
                            batchStart = orderPos;
                            slotCount = 0;
                        }
                        slot = slotCount++;
                        currentSlots[slot] = texId;
                    }
                }

                data.setOrderedEntry(orderPos, trailIdx, slot, quadCursor);
                int maxQuads = Math.max(0, data.trailPartCount(trailIdx) - 1);
                quadCursor += maxQuads;
                orderPos++;
            }
            if (orderPos > batchStart) {
                data.addBatch(blendSrc, blendDst, batchStart, orderPos - batchStart, currentSlots, slotCount);
            }
        }

        data.finishPlan(quadCursor);
    }

    private int findOrAddGroup(int groupCount, int src, int dst) {
        for (int g = 0; g < groupCount; g++) {
            if (groupBlendSrc[g] == src && groupBlendDst[g] == dst) {
                return g;
            }
        }
        if (groupCount >= groupBlendSrc.length) {
            int next = groupBlendSrc.length * 2;
            groupBlendSrc = Arrays.copyOf(groupBlendSrc, next);
            groupBlendDst = Arrays.copyOf(groupBlendDst, next);
            groupCounts = Arrays.copyOf(groupCounts, next);
            groupOffsets = Arrays.copyOf(groupOffsets, next);
        }
        groupBlendSrc[groupCount] = src;
        groupBlendDst[groupCount] = dst;
        groupCounts[groupCount] = 0;
        return groupCount;
    }

    private static int findSlot(int[] slots, int count, int texId) {
        for (int i = 0; i < count; i++) {
            if (slots[i] == texId) {
                return i;
            }
        }
        return -1;
    }

    private void ensureTrailScratch(int needed) {
        if (needed <= trailGroupIds.length) {
            return;
        }
        int next = trailGroupIds.length;
        while (next < needed) {
            next *= 2;
        }
        trailGroupIds = new int[next];
        groupedTrailIndices = new int[next];
    }

}

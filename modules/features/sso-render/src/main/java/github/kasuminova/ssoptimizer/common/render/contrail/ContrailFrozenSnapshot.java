package github.kasuminova.ssoptimizer.common.render.contrail;

import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailSegmentAccessor;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.RandomAccess;

/**
 * 战斗尾迹的只读冻结 SOA 快照，由主线程单遍从活尾迹组提取为纯原始数组。
 * 提取完成后不再持有任何游戏对象引用，供 Stride 工作线程安全并行编码。
 */
final class ContrailFrozenSnapshot {

    private static final int INITIAL_TASKS      = 32;
    private static final int INITIAL_GROUPS     = 64;
    private static final int INITIAL_SEG_FLOATS = 4096;

    private int   taskCount;
    private int[] taskGroupStarts = new int[INITIAL_TASKS];
    private int[] taskGroupEnds   = new int[INITIAL_TASKS];

    private int     groupCount;
    private int[]   groupArgb     = new int[INITIAL_GROUPS];
    private float[] groupDuration = new float[INITIAL_GROUPS];

    private int[] groupSegFloatOffsets = new int[INITIAL_GROUPS];
    private int[] groupSegCounts       = new int[INITIAL_GROUPS];

    private boolean[] groupHasTail = new boolean[INITIAL_GROUPS];
    private float[]   groupTailX   = new float[INITIAL_GROUPS];
    private float[]   groupTailY   = new float[INITIAL_GROUPS];

    private float[] segFloats = new float[INITIAL_SEG_FLOATS];
    private int     segFloatUsed;

    void reset() {
        taskCount = 0;
        groupCount = 0;
        segFloatUsed = 0;
    }

    /**
     * 在主线程将全部并行任务切片提取为纯原始冻结数据。
     */
    void extractTasks(final ContrailBucketPlan plan, final int count) {
        reset();
        ensureTaskCapacity(count);
        final int expectedGroups = plan.totalGroups();
        if (expectedGroups > groupArgb.length) {
            growGroupCapacity(expectedGroups);
        }
        final int expectedSegments = plan.totalSegments();
        if (expectedSegments > 0) {
            final int expectedFloats = Math.multiplyExact(expectedSegments, ContrailBatch.SEGMENT_FLOATS);
            if (expectedFloats > segFloats.length) {
                growSegFloatCapacity(expectedFloats);
            }
        }
        taskCount = count;
        final ContrailBucketPlan.@Nullable Bucket[] taskBuckets = plan.taskBuckets();
        final int[] starts = plan.taskGroupStarts();
        final int[] ends = plan.taskGroupEnds();

        for (int t = 0; t < count; t++) {
            taskGroupStarts[t] = groupCount;
            final ContrailBucketPlan.Bucket bucket = taskBuckets[t];
            if (bucket == null) {
                taskGroupEnds[t] = groupCount;
                continue;
            }
            final @Nullable ContrailGroupAccessor[] bucketGroups = bucket.groups;
            final int end = ends[t];
            for (int g = starts[t]; g < end; g++) {
                final ContrailGroupAccessor group = bucketGroups[g];
                if (group != null) {
                    extractGroup(group);
                }
            }
            taskGroupEnds[t] = groupCount;
        }
    }

    private void extractGroup(final ContrailGroupAccessor group) {
        final Color color = group.ssoptimizer$getColor();
        if (color == null) {
            return;
        }
        final List<Object> segments = group.ssoptimizer$getSegments();
        if (segments == null) {
            return;
        }
        final int rawSize = segments.size();
        if (rawSize == 0) {
            return;
        }
        final int argb = ContrailRecorder.packColorArgb(group, color);
        final float duration = group.ssoptimizer$getSegmentDuration();
        final Vector2f tail = group.ssoptimizer$getTail();

        final int floatStart = segFloatUsed;
        float[] dst = segFloats;
        final long requiredFloats = (long) floatStart + (long) rawSize * ContrailBatch.SEGMENT_FLOATS;
        if (requiredFloats > dst.length) {
            growSegFloatCapacity(Math.toIntExact(requiredFloats));
            dst = segFloats;
        }

        int fp = floatStart;
        int validCount = 0;
        if (segments instanceof ContrailSegmentStore store) {
            final @Nullable Object[] elements = store.rawElements();
            for (int i = 0; i < rawSize; i++) {
                final ContrailSegmentAccessor seg = (ContrailSegmentAccessor) elements[i];
                if (seg == null) {
                    continue;
                }
                final int nextFp = writeSegmentIfValid(seg, dst, fp);
                if (nextFp != fp) {
                    fp = nextFp;
                    validCount++;
                }
            }
        } else if (segments instanceof RandomAccess) {
            for (int i = 0; i < rawSize; i++) {
                final ContrailSegmentAccessor seg = (ContrailSegmentAccessor) segments.get(i);
                final int nextFp = writeSegmentIfValid(seg, dst, fp);
                if (nextFp != fp) {
                    fp = nextFp;
                    validCount++;
                }
            }
        } else {
            final Iterator<Object> it = segments.iterator();
            while (it.hasNext()) {
                final ContrailSegmentAccessor seg = (ContrailSegmentAccessor) it.next();
                final int nextFp = writeSegmentIfValid(seg, dst, fp);
                if (nextFp != fp) {
                    fp = nextFp;
                    validCount++;
                }
            }
        }

        if (validCount == 0) {
            return;
        }
        segFloatUsed = fp;

        final int idx = groupCount;
        if (idx >= groupArgb.length) {
            growGroupCapacity(idx + 1);
        }
        groupArgb[idx] = argb;
        groupDuration[idx] = duration;
        groupSegFloatOffsets[idx] = floatStart;
        groupSegCounts[idx] = validCount;
        if (tail != null) {
            groupHasTail[idx] = true;
            groupTailX[idx] = tail.x;
            groupTailY[idx] = tail.y;
        } else {
            groupHasTail[idx] = false;
            groupTailX[idx] = 0.0f;
            groupTailY[idx] = 0.0f;
        }
        groupCount = idx + 1;
    }

    private static int writeSegmentIfValid(final ContrailSegmentAccessor seg, final float[] dst, final int fp) {
        final Vector2f pos = seg.ssoptimizer$getPosition();
        final Vector2f perp = seg.ssoptimizer$getPerp();
        if (pos == null || perp == null) {
            return fp;
        }
        dst[fp] = pos.x;
        dst[fp + 1] = pos.y;
        dst[fp + 2] = perp.x;
        dst[fp + 3] = perp.y;
        dst[fp + 4] = seg.ssoptimizer$getWidth();
        dst[fp + 5] = seg.ssoptimizer$getTextureOffset();
        dst[fp + 6] = seg.ssoptimizer$getProgress();
        dst[fp + 7] = seg.ssoptimizer$getAlphaMult();
        return fp + ContrailBatch.SEGMENT_FLOATS;
    }

    int taskCount() {
        return taskCount;
    }

    int taskGroupStart(final int taskIndex) {
        return taskGroupStarts[taskIndex];
    }

    int taskGroupEnd(final int taskIndex) {
        return taskGroupEnds[taskIndex];
    }

    int groupArgb(final int groupIndex) {
        return groupArgb[groupIndex];
    }

    float groupDuration(final int groupIndex) {
        return groupDuration[groupIndex];
    }

    int groupSegFloatOffset(final int groupIndex) {
        return groupSegFloatOffsets[groupIndex];
    }

    int groupSegCount(final int groupIndex) {
        return groupSegCounts[groupIndex];
    }

    boolean groupHasTail(final int groupIndex) {
        return groupHasTail[groupIndex];
    }

    float groupTailX(final int groupIndex) {
        return groupTailX[groupIndex];
    }

    float groupTailY(final int groupIndex) {
        return groupTailY[groupIndex];
    }

    float[] segFloats() {
        return segFloats;
    }

    private void ensureTaskCapacity(final int required) {
        if (required > taskGroupStarts.length) {
            growTaskCapacity(required);
        }
    }

    private void growTaskCapacity(final int required) {
        final int next = grow(taskGroupStarts.length, required);
        taskGroupStarts = Arrays.copyOf(taskGroupStarts, next);
        taskGroupEnds = Arrays.copyOf(taskGroupEnds, next);
    }

    private void growGroupCapacity(final int required) {
        final int next = grow(groupArgb.length, required);
        groupArgb = Arrays.copyOf(groupArgb, next);
        groupDuration = Arrays.copyOf(groupDuration, next);
        groupSegFloatOffsets = Arrays.copyOf(groupSegFloatOffsets, next);
        groupSegCounts = Arrays.copyOf(groupSegCounts, next);
        groupHasTail = Arrays.copyOf(groupHasTail, next);
        groupTailX = Arrays.copyOf(groupTailX, next);
        groupTailY = Arrays.copyOf(groupTailY, next);
    }

    private void growSegFloatCapacity(final int required) {
        segFloats = Arrays.copyOf(segFloats, grow(segFloats.length, required));
    }

    private static int grow(final int current, final int required) {
        int next = current;
        while (next < required) {
            final int doubled = next << 1;
            if (doubled < 0) {
                return required;
            }
            next = doubled;
        }
        return next;
    }

}

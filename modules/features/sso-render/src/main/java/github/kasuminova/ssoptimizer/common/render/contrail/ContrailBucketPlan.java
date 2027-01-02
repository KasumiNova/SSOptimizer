package github.kasuminova.ssoptimizer.common.render.contrail;

import github.kasuminova.ssoptimizer.mixin.render.accessor.ContrailGroupAccessor;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

final class ContrailBucketPlan {

    private static final int LINEAR_SCAN_LIMIT       = 8;
    private static final int INITIAL_BUCKET_CAPACITY = 16;
    private static final int INITIAL_GROUP_CAPACITY  = 16;
    private static final int INITIAL_TABLE_CAPACITY  = 32;
    private static final int INITIAL_TASK_CAPACITY   = 32;

    static final class Bucket {

        boolean glow;
        int     groupCount;
        int     segmentCount;

        @Nullable
        Object texture;

        @Nullable
        ContrailGroupAccessor[] groups;

        Bucket() {
            this.groups = new ContrailGroupAccessor[INITIAL_GROUP_CAPACITY];
        }

        void add(ContrailGroupAccessor group, int segs) {
            if (groupCount == groups.length) {
                groups = Arrays.copyOf(groups, groups.length << 1);
            }
            groups[groupCount++] = group;
            segmentCount += segs;
        }

        void clear() {
            if (groupCount > 0) {
                Arrays.fill(groups, 0, groupCount, null);
                groupCount = 0;
            }
            segmentCount = 0;
            texture = null;
            glow = false;
        }

    }

    private @Nullable Bucket[] buckets;
    private @Nullable Bucket   lastBucket;

    private int bucketCount;

    // 桶数超过 LINEAR_SCAN_LIMIT 后启用开放定址哈希表，存储 bucketIndex + 1（0 表示空槽）。
    private int[]   hashTable = new int[INITIAL_TABLE_CAPACITY];
    private boolean hashActive;

    private int[] orderedIndices   = new int[INITIAL_BUCKET_CAPACITY];
    private int[] bucketTaskStarts = new int[INITIAL_BUCKET_CAPACITY];
    private int[] bucketTaskCounts = new int[INITIAL_BUCKET_CAPACITY];

    private @Nullable Bucket[] taskBuckets;

    private int[] taskGroupStarts = new int[INITIAL_TASK_CAPACITY];
    private int[] taskGroupEnds   = new int[INITIAL_TASK_CAPACITY];
    private int   taskCount;

    private int totalGroups;
    private int totalSegments;

    ContrailBucketPlan() {
        this.buckets = new Bucket[INITIAL_BUCKET_CAPACITY];
        this.taskBuckets = new Bucket[INITIAL_TASK_CAPACITY];
    }

    void addGroup(boolean glow, Object texture, ContrailGroupAccessor group, int segmentCount) {
        Bucket bucket = findOrCreateBucket(glow, texture);
        bucket.add(group, segmentCount);
        totalGroups++;
        totalSegments += segmentCount;
    }

    int totalGroups() {
        return totalGroups;
    }

    int totalSegments() {
        return totalSegments;
    }

    int bucketCount() {
        return bucketCount;
    }

    int buildOrderedBuckets() {
        if (orderedIndices.length < bucketCount) {
            int next = orderedIndices.length;
            while (next < bucketCount) {
                next <<= 1;
            }
            orderedIndices = new int[next];
            bucketTaskStarts = new int[next];
            bucketTaskCounts = new int[next];
        }
        int out = 0;
        for (int i = 0; i < bucketCount; i++) {
            Bucket bucket = buckets[i];
            if (bucket != null && !bucket.glow) {
                orderedIndices[out++] = i;
            }
        }
        for (int i = 0; i < bucketCount; i++) {
            Bucket bucket = buckets[i];
            if (bucket != null && bucket.glow) {
                orderedIndices[out++] = i;
            }
        }
        return out;
    }

    Bucket orderedBucket(int orderIndex) {
        Bucket bucket = buckets[orderedIndices[orderIndex]];
        if (bucket == null) {
            throw new IllegalStateException("ContrailBucketPlan ordered bucket missing at " + orderIndex);
        }
        return bucket;
    }

    int buildParallelTasks(int sliceSegmentTarget) {
        int target = Math.max(1, sliceSegmentTarget);
        taskCount = 0;
        for (int o = 0; o < bucketCount; o++) {
            Bucket bucket = buckets[orderedIndices[o]];
            if (bucket == null) {
                bucketTaskStarts[o] = taskCount;
                bucketTaskCounts[o] = 0;
                continue;
            }
            int gCount = bucket.groupCount;
            bucketTaskStarts[o] = taskCount;
            int start = 0;
            int accumSegments = 0;
            for (int g = 0; g < gCount; g++) {
                ContrailGroupAccessor group = bucket.groups[g];
                if (group != null) {
                    accumSegments += group.ssoptimizer$getSegments().size();
                }
                if (accumSegments >= target || g == gCount - 1) {
                    appendTask(bucket, start, g + 1);
                    start = g + 1;
                    accumSegments = 0;
                }
            }
            bucketTaskCounts[o] = taskCount - bucketTaskStarts[o];
        }
        return taskCount;
    }

    int bucketTaskStart(int orderIndex) {
        return bucketTaskStarts[orderIndex];
    }

    int bucketTaskCount(int orderIndex) {
        return bucketTaskCounts[orderIndex];
    }

    @Nullable
    Bucket[] taskBuckets() {
        return taskBuckets;
    }

    int[] taskGroupStarts() {
        return taskGroupStarts;
    }

    int[] taskGroupEnds() {
        return taskGroupEnds;
    }

    void reset() {
        for (int i = 0; i < bucketCount; i++) {
            Bucket bucket = buckets[i];
            if (bucket != null) {
                bucket.clear();
            }
        }
        if (taskCount > 0) {
            Arrays.fill(taskBuckets, 0, taskCount, null);
            taskCount = 0;
        }
        if (hashActive) {
            Arrays.fill(hashTable, 0);
            hashActive = false;
        }
        bucketCount = 0;
        lastBucket = null;
        totalGroups = 0;
        totalSegments = 0;
    }

    private Bucket findOrCreateBucket(boolean glow, Object texture) {
        Bucket cached = lastBucket;
        if (cached != null && cached.texture == texture && cached.glow == glow) {
            return cached;
        }
        if (!hashActive) {
            for (int i = 0; i < bucketCount; i++) {
                Bucket candidate = buckets[i];
                if (candidate != null && candidate.texture == texture && candidate.glow == glow) {
                    lastBucket = candidate;
                    return candidate;
                }
            }
            Bucket created = createBucket(glow, texture);
            if (bucketCount > LINEAR_SCAN_LIMIT) {
                rebuildHashTable(Math.max(INITIAL_TABLE_CAPACITY, nextPowerOfTwo(bucketCount * 2)));
            }
            lastBucket = created;
            return created;
        }

        int mask = hashTable.length - 1;
        int slot = hashKey(glow, texture) & mask;
        while (true) {
            int entry = hashTable[slot];
            if (entry == 0) {
                Bucket created = createBucket(glow, texture);
                if (bucketCount * 2 > hashTable.length) {
                    rebuildHashTable(hashTable.length << 1);
                } else {
                    hashTable[slot] = bucketCount;
                }
                lastBucket = created;
                return created;
            }
            Bucket candidate = buckets[entry - 1];
            if (candidate != null && candidate.texture == texture && candidate.glow == glow) {
                lastBucket = candidate;
                return candidate;
            }
            slot = (slot + 1) & mask;
        }
    }

    private Bucket createBucket(boolean glow, Object texture) {
        if (bucketCount == buckets.length) {
            buckets = Arrays.copyOf(buckets, buckets.length << 1);
        }
        Bucket bucket = buckets[bucketCount];
        if (bucket == null) {
            bucket = new Bucket();
            buckets[bucketCount] = bucket;
        }
        bucket.glow = glow;
        bucket.texture = texture;
        bucketCount++;
        return bucket;
    }

    private void rebuildHashTable(int capacity) {
        if (hashTable.length < capacity) {
            hashTable = new int[capacity];
        } else {
            Arrays.fill(hashTable, 0);
        }
        int mask = hashTable.length - 1;
        for (int i = 0; i < bucketCount; i++) {
            Bucket bucket = buckets[i];
            if (bucket == null) {
                continue;
            }
            int slot = hashKey(bucket.glow, bucket.texture) & mask;
            while (hashTable[slot] != 0) {
                slot = (slot + 1) & mask;
            }
            hashTable[slot] = i + 1;
        }
        hashActive = true;
    }

    private void appendTask(Bucket bucket, int start, int end) {
        if (taskCount == taskBuckets.length) {
            int next = taskBuckets.length << 1;
            taskBuckets = Arrays.copyOf(taskBuckets, next);
            taskGroupStarts = Arrays.copyOf(taskGroupStarts, next);
            taskGroupEnds = Arrays.copyOf(taskGroupEnds, next);
        }
        taskBuckets[taskCount] = bucket;
        taskGroupStarts[taskCount] = start;
        taskGroupEnds[taskCount] = end;
        taskCount++;
    }

    private static int hashKey(boolean glow, @Nullable Object texture) {
        int h = System.identityHashCode(texture) ^ (glow ? 0x9E3779B9 : 0);
        return h ^ (h >>> 16);
    }

    private static int nextPowerOfTwo(int value) {
        int v = Math.max(1, value - 1);
        v |= v >>> 1;
        v |= v >>> 2;
        v |= v >>> 4;
        v |= v >>> 8;
        v |= v >>> 16;
        return v + 1;
    }

}

package github.kasuminova.ssoptimizer.common.combat.ai.grid;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

public final class CollisionGridBvh {

    private static final Logger LOGGER = Logger.getLogger(CollisionGridBvh.class);

    private static final int INITIAL_RAW_CAPACITY       = 256;
    private static final int OVERFLOW_REBUILD_THRESHOLD = 32;
    private static final int MIN_REFIT_REBUILD_LIMIT    = 64;

    private static final int SLOT_EMPTY     = -1;
    private static final int SLOT_DUPLICATE = -2;

    private static final byte LEAF_FLAG_EMPTY       = 1;
    private static final byte LEAF_FLAG_MULTI_RECT  = 2;
    private static final byte LEAF_FLAG_NEEDS_DEDUP = 4;

    private static final Iterator<@Nullable Object> EMPTY_ITERATOR = new Iterator<>() {

        @Override
        public boolean hasNext() {
            return false;
        }

        @Override
        public @Nullable Object next() {
            throw new NoSuchElementException();
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException();
        }

    };

    private static final ThreadLocal<TraversalState> TRAVERSAL_STATE = ThreadLocal.withInitial(TraversalState::new);
    private static final ThreadLocal<BuildScratch>   BUILD_SCRATCH   = ThreadLocal.withInitial(BuildScratch::new);

    private static final int MAX_RETAINED_BUILD_SCRATCH = 8192;
    // 每线程至多保留 4 个快照数组槽位，仅在迭代器自然耗尽并断开引用后归还数组，保证旧迭代器永久耗尽且不互相覆写。
    private static final int MAX_POOLED_SNAPSHOT_ARRAYS   = 4;
    private static final int MAX_POOLED_SNAPSHOT_CAPACITY = 1024;
    private static final int INITIAL_SNAPSHOT_ARRAY_CAP   = 16;
    private static final int MAX_POOLED_STORAGE_ENTRIES   = 8;
    private static final int MAX_POOLED_ARRAY_CAPACITY    = MAX_RETAINED_BUILD_SCRATCH;

    private static final @Nullable Object[] EMPTY_OBJECT_ARRAY = new @Nullable Object[0];

    private static final int[]  EMPTY_INT_ARRAY  = new int[0];
    private static final byte[] EMPTY_BYTE_ARRAY = new byte[0];

    private static final ThreadLocal<SnapshotArrayPool> SNAPSHOT_ARRAY_POOL = ThreadLocal
            .withInitial(() -> new SnapshotArrayPool(Thread.currentThread()));
    private static final ThreadLocal<StoragePool>       STORAGE_POOL        = ThreadLocal.withInitial(StoragePool::new);

    private static volatile @Nullable PrimaryTraversalState primaryTraversalState;

    private static final ClassValue<Boolean> USES_OBJECT_EQUALITY_AND_HASH = new ClassValue<>() {

        @Override
        protected Boolean computeValue(final Class<?> type) {
            try {
                return type.getMethod("equals", Object.class).getDeclaringClass() == Object.class
                        && type.getMethod("hashCode").getDeclaringClass() == Object.class;
            } catch (LinkageError | SecurityException e) {
                LOGGER.warn("无法检查 " + type.getName() + " 的 equals/hashCode 声明，BVH 查询将使用完整去重", e);
                return false;
            } catch (NoSuchMethodException e) {
                throw new AssertionError(e);
            }
        }

    };

    private static final boolean ENABLED = SsoConfig.getBoolean(SsoConfigSchema.COMBAT_COLLISION_BVH);

    static {
        LOGGER.debug("[SSOptimizer] CollisionGrid BVH 查询优化: " + (ENABLED ? "启用" : "关闭（回退 fastutil 网格收集器）"));
    }

    private final int   baseX;
    private final int   baseY;
    private final int   gridWidth;
    private final int   gridHeight;
    private final float cellSize;

    private @Nullable Object[] rawObjects = EMPTY_OBJECT_ARRAY;

    private int[] rawBounds = EMPTY_INT_ARRAY;

    private int @Nullable []     rawEntityIndices;
    private boolean @Nullable [] rawEmpty;

    private @Nullable List<int[]> @Nullable [] rawMultiAvail;

    private volatile int rawCount;

    private @Nullable HashMap<@Nullable Object, IntArrayList> removeIndex;

    private @Nullable Object @Nullable [] uniqueSlotKeys;

    private int @Nullable [] uniqueSlotIdx;

    private int uniqueSlotMask;
    private int uniqueSlotSize;

    private volatile @Nullable Snapshot snapshot;

    private volatile boolean built;

    private int snapshotBuildCount;

    public CollisionGridBvh(final int baseX,
                            final int baseY,
                            final int gridWidth,
                            final int gridHeight,
                            final float cellSize) {
        this.baseX = baseX;
        this.baseY = baseY;
        this.gridWidth = gridWidth;
        this.gridHeight = gridHeight;
        this.cellSize = cellSize;
        if (!STORAGE_POOL.get().acquireRaw(this)) {
            this.rawObjects = new @Nullable Object[INITIAL_RAW_CAPACITY];
            this.rawBounds = new int[INITIAL_RAW_CAPACITY << 2];
        }
    }

    /**
     * 归还底层原始数组、{@code uniqueSlot} 表与紧凑 BVH 快照数组到当前线程复用池，并将当前实例清空隔离。
     * 仅允许在战斗主线程且不再有并发查询读取当前实例时调用。旧引用后续调用查询将安全返回空结果。
     */
    public void recycleForReuse() {
        final @Nullable Object[] oldRawObjects = this.rawObjects;
        final int[] oldRawBounds = this.rawBounds;
        final int oldRawCount = this.rawCount;
        final @Nullable Object @Nullable [] oldUniqueKeys = this.uniqueSlotKeys;
        final int @Nullable [] oldUniqueIdx = this.uniqueSlotIdx;
        final Snapshot oldSnap = this.snapshot;

        this.built = false;
        this.snapshot = null;
        this.rawCount = 0;
        this.rawObjects = EMPTY_OBJECT_ARRAY;
        this.rawBounds = EMPTY_INT_ARRAY;
        this.rawEntityIndices = null;
        this.rawEmpty = null;
        this.rawMultiAvail = null;
        this.removeIndex = null;
        this.uniqueSlotKeys = null;
        this.uniqueSlotIdx = null;
        this.uniqueSlotMask = 0;
        this.uniqueSlotSize = 0;

        final StoragePool pool = STORAGE_POOL.get();
        if (oldRawObjects.length >= INITIAL_RAW_CAPACITY) {
            pool.offerRaw(oldRawObjects, oldRawBounds, oldRawCount);
        }
        if (oldUniqueKeys != null && oldUniqueIdx != null) {
            pool.offerUniqueSlot(oldUniqueKeys, oldUniqueIdx);
        }
        if (oldSnap != null && oldSnap.tree != null) {
            pool.offerSnapshot(oldSnap, oldSnap.tree);
        }
    }

    /**
     * 释放当前线程持有的 BVH 复用数组池，供退出战斗时回收常驻内存。
     */
    public static void clearThreadLocalPool() {
        STORAGE_POOL.remove();
    }

    public static boolean isEnabled() {
        return ENABLED;
    }

    public void addObject(final @Nullable Object object,
                          final float centerX,
                          final float centerY,
                          final float width,
                          final float height) {
        addEntry(object, -1, centerX, centerY, width, height);
    }

    /**
     * 写入带紧凑实体下标的对象，供 {@link #queryIndicesAfter} 直接按有序下标检索候选对。
     */
    public void addIndexedObject(final @Nullable Object object,
                                 final int entityIndex,
                                 final float centerX,
                                 final float centerY,
                                 final float width,
                                 final float height) {
        addEntry(object, entityIndex, centerX, centerY, width, height);
    }

    private void addEntry(final @Nullable Object object,
                          final int entityIndex,
                          final float centerX,
                          final float centerY,
                          final float width,
                          final float height) {
        if (gridWidth <= 0 || gridHeight <= 0) {
            return;
        }
        final int minX = clampMinX(centerX, width);
        final int minY = clampMinY(centerY, height);
        final int maxX = clampMaxX(centerX, width);
        final int maxY = clampMaxY(centerY, height);
        if (minX > maxX || minY > maxY) {
            return;
        }

        final int idx = rawCount;
        if (idx >= rawObjects.length) {
            growRawStorage(idx + 1);
        }
        rawObjects[idx] = object;
        final int b = idx << 2;
        rawBounds[b] = minX;
        rawBounds[b + 1] = minY;
        rawBounds[b + 2] = maxX;
        rawBounds[b + 3] = maxY;
        if (entityIndex >= 0) {
            if (rawEntityIndices == null) {
                rawEntityIndices = new int[rawObjects.length];
                Arrays.fill(rawEntityIndices, -1);
            }
            rawEntityIndices[idx] = entityIndex;
        } else if (rawEntityIndices != null) {
            rawEntityIndices[idx] = -1;
        }
        if (rawEmpty != null) {
            rawEmpty[idx] = false;
        }
        if (rawMultiAvail != null) {
            rawMultiAvail[idx] = null;
        }
        boolean committed = false;
        try {
            if (removeIndex != null) {
                removeIndex.computeIfAbsent(object, k -> new IntArrayList(1)).add(idx);
            }
            if (uniqueSlotKeys != null && object != null) {
                trackUniqueSlotOnAdd(object, idx);
            }
            rawCount = idx + 1;
            committed = true;
        } finally {
            if (!committed) {
                rawObjects[idx] = null;
            }
        }

        final Snapshot snap = snapshot;
        if (built && snap != null && (rawCount - snap.builtRawCount) >= OVERFLOW_REBUILD_THRESHOLD) {
            built = false;
        }
    }

    /**
     * 更新对象在网格中的包围盒。对象尚未登记时直接插入，重复出现时回退移除再插入；
     * 位置未跨格时 O(1) 返回，已构建快照时原地扩展受影响的祖先边界以避免整树重建。
     * 仅限主线程在并发只读查询前调用。
     */
    public void updateObject(final @Nullable Object object,
                             final float centerX,
                             final float centerY,
                             final float width,
                             final float height) {
        if (gridWidth <= 0 || gridHeight <= 0) {
            return;
        }
        if (object == null) {
            removeObject(null, centerX, centerY, width * 2.0f, height * 2.0f);
            addObject(null, centerX, centerY, width, height);
            return;
        }

        final @Nullable Object[] keys = ensureUniqueSlotIndex();
        final int[] vals = this.uniqueSlotIdx;
        final int tableSlot = findUniqueSlot(keys, object);
        final int existingRawIdx = tableSlot >= 0 && vals != null ? vals[tableSlot] : SLOT_EMPTY;
        if (existingRawIdx == SLOT_DUPLICATE) {
            removeObject(object, centerX, centerY, width * 2.0f, height * 2.0f);
            addObject(object, centerX, centerY, width, height);
            return;
        }

        final int nMinX = clampMinX(centerX, width);
        final int nMinY = clampMinY(centerY, height);
        final int nMaxX = clampMaxX(centerX, width);
        final int nMaxY = clampMaxY(centerY, height);
        final boolean outOfBounds = nMinX > nMaxX || nMinY > nMaxY;

        final boolean hasActiveSlot = existingRawIdx >= 0
                && (rawEmpty == null || !rawEmpty[existingRawIdx]);
        if (!hasActiveSlot) {
            if (!outOfBounds) {
                addEntry(object, -1, centerX, centerY, width, height);
            }
            return;
        }

        if (outOfBounds) {
            ensureRawEmpty();
            markRawEmpty(existingRawIdx);
            return;
        }

        final int rb = existingRawIdx << 2;
        final @Nullable List<int[]> @Nullable [] multiAvail = this.rawMultiAvail;
        final boolean hadMulti = multiAvail != null && multiAvail[existingRawIdx] != null;
        if (!hadMulti
                && rawBounds[rb] == nMinX
                && rawBounds[rb + 1] == nMinY
                && rawBounds[rb + 2] == nMaxX
                && rawBounds[rb + 3] == nMaxY) {
            return;
        }

        rawBounds[rb] = nMinX;
        rawBounds[rb + 1] = nMinY;
        rawBounds[rb + 2] = nMaxX;
        rawBounds[rb + 3] = nMaxY;
        if (hadMulti && multiAvail != null) {
            multiAvail[existingRawIdx] = null;
        }

        final Snapshot snap = snapshot;
        if (!built || snap == null || snap.tree == null) {
            return;
        }
        if (existingRawIdx >= snap.builtRawCount) {
            // 位于快照外的溢出区条目，查询路径直读 rawBounds，更新已完成。
            return;
        }
        final int leafPos = snap.rawToLeaf[existingRawIdx];
        if (leafPos < 0) {
            built = false;
            return;
        }

        final int lb = leafPos << 2;
        snap.leafBounds[lb] = nMinX;
        snap.leafBounds[lb + 1] = nMinY;
        snap.leafBounds[lb + 2] = nMaxX;
        snap.leafBounds[lb + 3] = nMaxY;
        if (hadMulti) {
            snap.leafFlags[leafPos] = (byte) (snap.leafFlags[leafPos] & ~LEAF_FLAG_MULTI_RECT);
        }

        final int[] nodes = snap.tree.nodes;
        final int[] parentOff = snap.tree.parentOff;
        int nodeOff = snap.tree.leafNodeOff[leafPos];
        boolean expanded = false;
        while (nodeOff >= 0) {
            boolean changed = false;
            if (nMinX < nodes[nodeOff + CollisionGridBvhBuild.OFF_MIN_X]) {
                nodes[nodeOff + CollisionGridBvhBuild.OFF_MIN_X] = nMinX;
                changed = true;
            }
            if (nMinY < nodes[nodeOff + CollisionGridBvhBuild.OFF_MIN_Y]) {
                nodes[nodeOff + CollisionGridBvhBuild.OFF_MIN_Y] = nMinY;
                changed = true;
            }
            if (nMaxX > nodes[nodeOff + CollisionGridBvhBuild.OFF_MAX_X]) {
                nodes[nodeOff + CollisionGridBvhBuild.OFF_MAX_X] = nMaxX;
                changed = true;
            }
            if (nMaxY > nodes[nodeOff + CollisionGridBvhBuild.OFF_MAX_Y]) {
                nodes[nodeOff + CollisionGridBvhBuild.OFF_MAX_Y] = nMaxY;
                changed = true;
            }
            if (!changed) {
                break;
            }
            expanded = true;
            nodeOff = parentOff[nodeOff / CollisionGridBvhBuild.NODE_STRIDE];
        }

        if (expanded) {
            final int refits = ++snap.refitCount;
            if (refits > snap.refitRebuildThreshold) {
                built = false;
                return;
            }
        }
        // 通过 volatile 写发布原地修改，保证后续调用 ensureBuilt 或并发读取线程看到最新边界。
        built = true;
    }

    public void removeObject(final @Nullable Object object,
                             final float centerX,
                             final float centerY,
                             final float width,
                             final float height) {
        if (gridWidth <= 0 || gridHeight <= 0 || rawCount == 0) {
            return;
        }
        int rMinX = clampMinX(centerX, width);
        int rMinY = clampMinY(centerY, height);
        int rMaxX = clampMaxX(centerX, width);
        int rMaxY = clampMaxY(centerY, height);
        if (rMinX > rMaxX || rMinY > rMaxY) {
            return;
        }

        final HashMap<@Nullable Object, IntArrayList> index = ensureRemoveIndex();
        final boolean[] empty = ensureRawEmpty();
        final IntArrayList candidates = index.get(object);
        if (candidates == null || candidates.isEmpty()) {
            return;
        }

        List<int[]> remainingList = null;
        int writePos = 0;
        final int candCount = candidates.size();
        for (int ci = 0; ci < candCount; ci++) {
            final int rawIdx = candidates.getInt(ci);
            if (empty[rawIdx]) {
                continue;
            }
            final List<int[]> multi = rawMultiAvail == null ? null : rawMultiAvail[rawIdx];
            if (remainingList == null && multi == null) {
                final int b = rawIdx << 2;
                final int eMinX = rawBounds[b];
                final int eMinY = rawBounds[b + 1];
                final int eMaxX = rawBounds[b + 2];
                final int eMaxY = rawBounds[b + 3];
                if (eMinX > rMaxX || rMinX > eMaxX || eMinY > rMaxY || rMinY > eMaxY) {
                    candidates.set(writePos++, rawIdx);
                    continue;
                }
                final int ix0 = Math.max(eMinX, rMinX);
                final int iy0 = Math.max(eMinY, rMinY);
                final int ix1 = Math.min(eMaxX, rMaxX);
                final int iy1 = Math.min(eMaxY, rMaxY);

                if (ix0 == eMinX && ix1 == eMaxX && iy0 == eMinY && iy1 == eMaxY) {
                    markRawEmpty(rawIdx);
                } else {
                    setRawRects(rawIdx, subtractSingleRect(eMinX, eMinY, eMaxX, eMaxY, ix0, iy0, ix1, iy1));
                    if (!empty[rawIdx]) {
                        candidates.set(writePos++, rawIdx);
                    }
                }

                if (ix0 == rMinX && ix1 == rMaxX && iy0 == rMinY && iy1 == rMaxY) {
                    writePos = copyRemainingCandidates(candidates, ci + 1, candCount, writePos);
                    break;
                }
                final List<int[]> remPieces = subtractSingleRect(rMinX, rMinY, rMaxX, rMaxY, ix0, iy0, ix1, iy1);
                if (remPieces.isEmpty()) {
                    writePos = copyRemainingCandidates(candidates, ci + 1, candCount, writePos);
                    break;
                }
                if (remPieces.size() == 1) {
                    final int[] p = remPieces.get(0);
                    rMinX = p[0];
                    rMinY = p[1];
                    rMaxX = p[2];
                    rMaxY = p[3];
                } else {
                    remainingList = remPieces;
                }
                continue;
            }

            if (remainingList == null) {
                remainingList = new ArrayList<>(1);
                remainingList.add(new int[] {rMinX, rMinY, rMaxX, rMaxY});
            }
            final List<int[]> entryRects = toRawRectList(rawIdx);
            final List<int[]> hit = CollisionGridBvhBuild.intersectRects(entryRects, remainingList);
            if (hit.isEmpty()) {
                candidates.set(writePos++, rawIdx);
                continue;
            }
            setRawRects(rawIdx, CollisionGridBvhBuild.subtractRects(entryRects, hit));
            if (!empty[rawIdx]) {
                candidates.set(writePos++, rawIdx);
            }
            remainingList = CollisionGridBvhBuild.subtractRects(remainingList, hit);
            if (remainingList.isEmpty()) {
                writePos = copyRemainingCandidates(candidates, ci + 1, candCount, writePos);
                break;
            }
        }
        candidates.size(writePos);
        if (writePos == 0) {
            index.remove(object);
        }
    }

    private static int copyRemainingCandidates(final IntArrayList candidates,
                                               final int from,
                                               final int count,
                                               int writePos) {
        for (int k = from; k < count; k++) {
            candidates.set(writePos++, candidates.getInt(k));
        }
        return writePos;
    }

    /**
     * 主动构建只读 BVH 快照，供主线程在分发并行查询前调用以消除工作线程锁竞争。
     */
    public void ensureBuilt() {
        if (!built) {
            buildIfNeeded();
        }
    }

    public Iterator<@Nullable Object> getCheckIterator(final float centerX,
                                                       final float centerY,
                                                       final float width,
                                                       final float height) {
        if (gridWidth <= 0 || gridHeight <= 0 || rawCount == 0) {
            return EMPTY_ITERATOR;
        }
        final int qMinX = clampMinX(centerX, width);
        final int qMinY = clampMinY(centerY, height);
        final int qMaxX = clampMaxX(centerX, width);
        final int qMaxY = clampMaxY(centerY, height);
        if (qMinX > qMaxX || qMinY > qMaxY) {
            return EMPTY_ITERATOR;
        }

        if (!built) {
            buildIfNeeded();
        }
        final Snapshot snap = snapshot;
        final int totalRaw = rawCount;
        final boolean hasOverflow = snap == null ? totalRaw > 0 : snap.builtRawCount < totalRaw;
        if (!hasOverflow && (snap == null || snap.tree == null || !nodeIntersects(snap.tree.nodes, 0, qMinX, qMinY, qMaxX, qMaxY))) {
            return EMPTY_ITERATOR;
        }

        final TraversalState state = acquireTraversalState();
        try {
            queryObjects(snap, totalRaw, hasOverflow, qMinX, qMinY, qMaxX, qMaxY, state, null);
            final int hitCount = state.scratchCount;
            if (hitCount == 0) {
                return EMPTY_ITERATOR;
            }
            if (hitCount == 1) {
                final Object single = state.scratch[0];
                state.scratch[0] = null;
                state.scratchCount = 0;
                return new SingleObjectIterator(single);
            }
            if (hitCount <= MAX_POOLED_SNAPSHOT_CAPACITY) {
                final Iterator<@Nullable Object> pooled = SNAPSHOT_ARRAY_POOL.get().acquireIterator(state.scratch, hitCount);
                Arrays.fill(state.scratch, 0, hitCount, null);
                state.scratchCount = 0;
                return pooled;
            }
            final @Nullable Object[] result = Arrays.copyOf(state.scratch, hitCount);
            Arrays.fill(state.scratch, 0, hitCount, null);
            state.scratchCount = 0;
            return new SnapshotIterator(result, result.length);
        } finally {
            if (state.scratchCount > 0) {
                Arrays.fill(state.scratch, 0, Math.min(state.scratchCount, state.scratch.length), null);
                state.scratchCount = 0;
            }
            releaseTraversalState(state);
        }
    }

    /**
     * 清空 {@code out}，写入所有与查询矩形相交的对象。
     */
    public void queryInto(final float centerX,
                          final float centerY,
                          final float width,
                          final float height,
                          final ObjectArrayList<@Nullable Object> out) {
        out.clear();
        if (gridWidth <= 0 || gridHeight <= 0 || rawCount == 0) {
            return;
        }
        final int qMinX = clampMinX(centerX, width);
        final int qMinY = clampMinY(centerY, height);
        final int qMaxX = clampMaxX(centerX, width);
        final int qMaxY = clampMaxY(centerY, height);
        if (qMinX > qMaxX || qMinY > qMaxY) {
            return;
        }

        if (!built) {
            buildIfNeeded();
        }
        final Snapshot snap = snapshot;
        final int totalRaw = rawCount;
        final boolean hasOverflow = snap == null ? totalRaw > 0 : snap.builtRawCount < totalRaw;
        if (!hasOverflow && (snap == null || snap.tree == null || !nodeIntersects(snap.tree.nodes, 0, qMinX, qMinY, qMaxX, qMaxY))) {
            return;
        }

        final TraversalState state = acquireTraversalState();
        try {
            queryObjects(snap, totalRaw, hasOverflow, qMinX, qMinY, qMaxX, qMaxY, state, out);
        } finally {
            releaseTraversalState(state);
        }
    }

    private void queryObjects(final @Nullable Snapshot snap,
                              final int totalRaw,
                              final boolean hasOverflow,
                              final int qMinX,
                              final int qMinY,
                              final int qMaxX,
                              final int qMaxY,
                              final TraversalState state,
                              final @Nullable ObjectArrayList<@Nullable Object> out) {
        state.scratchCount = 0;
        ObjectOpenHashSet<@Nullable Object> seen = null;
        if (snap != null && snap.tree != null) {
            if (snap.fastUniqueReadOnly && !hasOverflow) {
                traverseFastUniqueObjects(snap, snap.tree, qMinX, qMinY, qMaxX, qMaxY, state, out);
            } else {
                seen = traverseGeneralObjects(snap, snap.tree, qMinX, qMinY, qMaxX, qMaxY, state, out, hasOverflow);
            }
        }
        if (hasOverflow) {
            final int startRaw = snap == null ? 0 : snap.builtRawCount;
            for (int i = startRaw; i < totalRaw; i++) {
                if (rawEmpty != null && rawEmpty[i]) {
                    continue;
                }
                if (!rawEntryIntersects(i, qMinX, qMinY, qMaxX, qMaxY)) {
                    continue;
                }
                final Object obj = rawObjects[i];
                if (seen == null) {
                    seen = seedSeenObjects(state, out);
                }
                if (seen.add(obj)) {
                    emitObject(state, out, obj);
                }
            }
        }
    }

    /**
     * 清空 {@code outIndices}，写入所有与查询矩形相交且由 {@link #addIndexedObject} 登记、
     * 下标严格大于 {@code minExclusiveIndex} 的非负实体下标。
     */
    public void queryIndicesAfter(final int minExclusiveIndex,
                                  final float centerX,
                                  final float centerY,
                                  final float width,
                                  final float height,
                                  final IntArrayList outIndices) {
        outIndices.clear();
        final int[] entityIndices = this.rawEntityIndices;
        if (gridWidth <= 0 || gridHeight <= 0 || rawCount == 0 || entityIndices == null) {
            return;
        }
        final int threshold = Math.max(-1, minExclusiveIndex);
        final int qMinX = clampMinX(centerX, width);
        final int qMinY = clampMinY(centerY, height);
        final int qMaxX = clampMaxX(centerX, width);
        final int qMaxY = clampMaxY(centerY, height);
        if (qMinX > qMaxX || qMinY > qMaxY) {
            return;
        }

        if (!built) {
            buildIfNeeded();
        }
        final Snapshot snap = snapshot;
        final int currentTotalRaw = rawCount;
        final boolean hasOverflow = snap == null ? currentTotalRaw > 0 : snap.builtRawCount < currentTotalRaw;
        if (!hasOverflow && (snap == null || snap.tree == null || snap.leafEntityIndices == null
                || !nodeIntersects(snap.tree.nodes, 0, qMinX, qMinY, qMaxX, qMaxY))) {
            return;
        }

        final TraversalState state = acquireTraversalState();
        try {
            IntOpenHashSet seenIndices = null;
            if (snap != null && snap.tree != null && snap.leafEntityIndices != null) {
                if (snap.fastUniqueReadOnly && !hasOverflow) {
                    traverseFastUniqueIndicesAfter(
                            snap, snap.tree, snap.leafEntityIndices, threshold, qMinX, qMinY, qMaxX, qMaxY, state, outIndices);
                } else {
                    seenIndices = traverseGeneralIndicesAfter(
                            snap, snap.tree, snap.leafEntityIndices, threshold, qMinX, qMinY, qMaxX, qMaxY, state, outIndices, hasOverflow);
                }
            }
            if (hasOverflow) {
                final int startRaw = snap == null ? 0 : snap.builtRawCount;
                for (int i = startRaw; i < currentTotalRaw; i++) {
                    final int entityIdx = entityIndices[i];
                    if (entityIdx <= threshold || (rawEmpty != null && rawEmpty[i])
                            || !rawEntryIntersects(i, qMinX, qMinY, qMaxX, qMaxY)) {
                        continue;
                    }
                    if (seenIndices == null) {
                        seenIndices = new IntOpenHashSet();
                        for (int k = 0, n = outIndices.size(); k < n; k++) {
                            seenIndices.add(outIndices.getInt(k));
                        }
                    }
                    if (seenIndices.add(entityIdx)) {
                        outIndices.add(entityIdx);
                    }
                }
            }
        } finally {
            releaseTraversalState(state);
        }
    }

    private synchronized void buildIfNeeded() {
        if (!built) {
            snapshot = buildSnapshot();
            snapshotBuildCount++;
            built = true;
        }
    }

    private Snapshot buildSnapshot() {
        final int total = rawCount;
        int aliveCount = 0;
        if (rawEmpty == null) {
            aliveCount = total;
        } else {
            for (int i = 0; i < total; i++) {
                if (!rawEmpty[i]) {
                    aliveCount++;
                }
            }
        }
        if (aliveCount == 0) {
            return new Snapshot(
                    null,
                    EMPTY_INT_ARRAY,
                    EMPTY_OBJECT_ARRAY,
                    EMPTY_BYTE_ARRAY,
                    null,
                    EMPTY_INT_ARRAY,
                    EMPTY_INT_ARRAY,
                    0,
                    total,
                    true,
                    MIN_REFIT_REBUILD_LIMIT);
        }

        final BuildScratch scratch = BUILD_SCRATCH.get();
        final int tableCap = tableSizeFor(aliveCount);
        final StoragePool pool = STORAGE_POOL.get();
        final int @Nullable [] reusedLeafBounds;
        final @Nullable Object @Nullable [] reusedLeafObjects;
        final byte @Nullable [] reusedLeafFlags;
        final int @Nullable [] reusedLeafEntityIndices;
        final int @Nullable [] reusedLeafToRaw;
        final int @Nullable [] reusedRawToLeaf;
        final int @Nullable [] reusedNodes;
        final int @Nullable [] reusedParentOff;
        final int @Nullable [] reusedLeafNodeOff;
        if (pool.claimSnapshot(aliveCount, total)) {
            reusedLeafBounds = pool.claimedLeafBounds;
            reusedLeafObjects = pool.claimedLeafObjects;
            reusedLeafFlags = pool.claimedLeafFlags;
            reusedLeafEntityIndices = pool.claimedLeafEntityIndices;
            reusedLeafToRaw = pool.claimedLeafToRaw;
            reusedRawToLeaf = pool.claimedRawToLeaf;
            reusedNodes = pool.claimedNodes;
            reusedParentOff = pool.claimedParentOff;
            reusedLeafNodeOff = pool.claimedLeafNodeOff;
            pool.clearClaimedSnapshot();
        } else {
            reusedLeafBounds = null;
            reusedLeafObjects = null;
            reusedLeafFlags = null;
            reusedLeafEntityIndices = null;
            reusedLeafToRaw = null;
            reusedRawToLeaf = null;
            reusedNodes = null;
            reusedParentOff = null;
            reusedLeafNodeOff = null;
        }
        final int leafAllocCap = pooledCapacityFor(aliveCount);
        final int totalAllocCap = pooledCapacityFor(total);
        final int[] leafBounds;
        final @Nullable Object[] leafObjects;
        final byte[] leafFlags;
        final int @Nullable [] leafEntityIndices;
        final int[] leafToRaw;
        final int[] rawToLeaf;
        boolean fastUnique = true;
        boolean idTableTouched = false;
        try {
            scratch.ensureCapacity(aliveCount, tableCap);

            final int[] keys = scratch.keys;
            final int[] order = scratch.order;
            final int[] aliveBounds = scratch.aliveBounds;
            int orKeys = 0;
            int write = 0;
            for (int i = 0; i < total; i++) {
                if (rawEmpty != null && rawEmpty[i]) {
                    continue;
                }
                final int lo;
                final int to;
                final int hi;
                final int bo;
                final List<int[]> multi = rawMultiAvail == null ? null : rawMultiAvail[i];
                if (multi == null) {
                    final int rb = i << 2;
                    lo = rawBounds[rb];
                    to = rawBounds[rb + 1];
                    hi = rawBounds[rb + 2];
                    bo = rawBounds[rb + 3];
                } else {
                    int minX = Integer.MAX_VALUE;
                    int minY = Integer.MAX_VALUE;
                    int maxX = Integer.MIN_VALUE;
                    int maxY = Integer.MIN_VALUE;
                    for (int j = 0, m = multi.size(); j < m; j++) {
                        final int[] rect = multi.get(j);
                        if (rect[0] < minX) {
                            minX = rect[0];
                        }
                        if (rect[1] < minY) {
                            minY = rect[1];
                        }
                        if (rect[2] > maxX) {
                            maxX = rect[2];
                        }
                        if (rect[3] > maxY) {
                            maxY = rect[3];
                        }
                    }
                    lo = minX;
                    to = minY;
                    hi = maxX;
                    bo = maxY;
                }
                final int ab = write << 2;
                aliveBounds[ab] = lo;
                aliveBounds[ab + 1] = to;
                aliveBounds[ab + 2] = hi;
                aliveBounds[ab + 3] = bo;
                final int code = CollisionGridBvhBuild.morton2D((lo + hi) >>> 1, (to + bo) >>> 1);
                keys[write] = code;
                order[write] = write;
                orKeys |= code;
                write++;
            }

            final int @Nullable [] aliveToRaw;
            if (aliveCount == total || rawEmpty == null) {
                aliveToRaw = null;
            } else {
                aliveToRaw = scratch.aliveToRaw;
                int p = 0;
                for (int i = 0; i < total; i++) {
                    if (!rawEmpty[i]) {
                        aliveToRaw[p++] = i;
                    }
                }
            }

            CollisionGridBvhBuild.radixSortByMorton(
                    keys, order, aliveCount, orKeys, scratch.dstKeys, scratch.dstOrder, scratch.counts);

            leafBounds = (reusedLeafBounds != null && reusedLeafBounds.length >= (aliveCount << 2))
                    ? reusedLeafBounds
                    : new int[leafAllocCap << 2];
            leafObjects = (reusedLeafObjects != null && reusedLeafObjects.length >= aliveCount)
                    ? reusedLeafObjects
                    : new @Nullable Object[leafAllocCap];
            leafFlags = (reusedLeafFlags != null && reusedLeafFlags.length >= aliveCount)
                    ? reusedLeafFlags
                    : new byte[leafAllocCap];
            final int entityIdxCap = Math.max(leafAllocCap, Math.min(MAX_POOLED_ARRAY_CAPACITY, leafObjects.length));
            final int[] entityIndices = this.rawEntityIndices;
            leafEntityIndices = entityIndices == null
                    ? null
                    : ((reusedLeafEntityIndices != null && reusedLeafEntityIndices.length >= aliveCount)
                            ? reusedLeafEntityIndices
                            : new int[entityIdxCap]);
            leafToRaw = (reusedLeafToRaw != null && reusedLeafToRaw.length >= aliveCount)
                    ? reusedLeafToRaw
                    : new int[leafAllocCap];
            rawToLeaf = (reusedRawToLeaf != null && reusedRawToLeaf.length >= total)
                    ? reusedRawToLeaf
                    : new int[totalAllocCap];
            Arrays.fill(rawToLeaf, 0, total, -1);

            final int tableMask = tableCap - 1;
            final @Nullable Object[] idTable = scratch.idTable;
            final int[] idFirstPos = scratch.idFirstPos;
            int firstNullPos = -1;
            idTableTouched = true;

            for (int i = 0; i < aliveCount; i++) {
                final int aliveIdx = order[i];
                final int rawIdx = aliveToRaw == null ? aliveIdx : aliveToRaw[aliveIdx];
                leafToRaw[i] = rawIdx;
                rawToLeaf[rawIdx] = i;

                final int ab = aliveIdx << 2;
                final int lb = i << 2;
                leafBounds[lb] = aliveBounds[ab];
                leafBounds[lb + 1] = aliveBounds[ab + 1];
                leafBounds[lb + 2] = aliveBounds[ab + 2];
                leafBounds[lb + 3] = aliveBounds[ab + 3];

                final Object obj = rawObjects[rawIdx];
                leafObjects[i] = obj;
                if (leafEntityIndices != null && entityIndices != null) {
                    leafEntityIndices[i] = entityIndices[rawIdx];
                }

                byte flag = 0;
                if (rawMultiAvail != null && rawMultiAvail[rawIdx] != null) {
                    flag |= LEAF_FLAG_MULTI_RECT;
                    fastUnique = false;
                }
                if (obj == null) {
                    if (firstNullPos < 0) {
                        firstNullPos = i;
                    } else {
                        fastUnique = false;
                        leafFlags[firstNullPos] |= LEAF_FLAG_NEEDS_DEDUP;
                        flag |= LEAF_FLAG_NEEDS_DEDUP;
                    }
                } else if (!USES_OBJECT_EQUALITY_AND_HASH.get(obj.getClass())) {
                    fastUnique = false;
                    flag |= LEAF_FLAG_NEEDS_DEDUP;
                } else {
                    int slot = mixHash(System.identityHashCode(obj)) & tableMask;
                    while (true) {
                        final Object existing = idTable[slot];
                        if (existing == null) {
                            idTable[slot] = obj;
                            idFirstPos[slot] = i;
                            break;
                        }
                        if (existing == obj) {
                            fastUnique = false;
                            leafFlags[idFirstPos[slot]] |= LEAF_FLAG_NEEDS_DEDUP;
                            flag |= LEAF_FLAG_NEEDS_DEDUP;
                            break;
                        }
                        slot = (slot + 1) & tableMask;
                    }
                }
                leafFlags[i] = flag;
            }
        } finally {
            if (idTableTouched && scratch.idTable.length >= tableCap) {
                Arrays.fill(scratch.idTable, 0, tableCap, null);
            }
            if (scratch.keys.length > MAX_RETAINED_BUILD_SCRATCH) {
                BUILD_SCRATCH.remove();
            }
        }

        final CollisionGridBvhBuild.CompactTree compactTree = CollisionGridBvhBuild.buildCompactFromOrderedBounds(
                leafBounds, leafToRaw, aliveCount,
                (reusedNodes != null && reusedNodes.length >= aliveCount * CollisionGridBvhBuild.NODE_STRIDE)
                        ? reusedNodes
                        : new int[leafAllocCap * CollisionGridBvhBuild.NODE_STRIDE],
                (reusedParentOff != null && reusedParentOff.length >= aliveCount)
                        ? reusedParentOff
                        : new int[leafAllocCap],
                (reusedLeafNodeOff != null && reusedLeafNodeOff.length >= aliveCount)
                        ? reusedLeafNodeOff
                        : new int[leafAllocCap]);
        final int refitLimit = Math.max(MIN_REFIT_REBUILD_LIMIT, aliveCount >> 2);
        return new Snapshot(
                compactTree,
                leafBounds,
                leafObjects,
                leafFlags,
                leafEntityIndices,
                leafToRaw,
                rawToLeaf,
                aliveCount,
                total,
                fastUnique,
                refitLimit);
    }

    private static void traverseFastUniqueObjects(final Snapshot snap,
                                                  final CollisionGridBvhBuild.CompactTree tree,
                                                  final int qMinX,
                                                  final int qMinY,
                                                  final int qMaxX,
                                                  final int qMaxY,
                                                  final TraversalState state,
                                                  final @Nullable ObjectArrayList<@Nullable Object> out) {
        final int[] nodes = tree.nodes;
        final int[] leafBounds = snap.leafBounds;
        final @Nullable Object[] leafObjects = snap.leafObjects;
        state.beginTraversal();
        int nodeOff;
        while ((nodeOff = state.nextIntersectingLeaf(nodes, qMinX, qMinY, qMaxX, qMaxY)) >= 0) {
            final int start = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
            final int end = start + nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT];
            for (int i = start, b = start << 2; i < end; i++, b += 4) {
                if (rectIntersects(leafBounds, b, qMinX, qMinY, qMaxX, qMaxY)) {
                    emitObject(state, out, leafObjects[i]);
                }
            }
        }
    }

    private @Nullable ObjectOpenHashSet<@Nullable Object> traverseGeneralObjects(final Snapshot snap,
                                                                                 final CollisionGridBvhBuild.CompactTree tree,
                                                                                 final int qMinX,
                                                                                 final int qMinY,
                                                                                 final int qMaxX,
                                                                                 final int qMaxY,
                                                                                 final TraversalState state,
                                                                                 final @Nullable ObjectArrayList<@Nullable Object> out,
                                                                                 final boolean forceDedup) {
        final int[] nodes = tree.nodes;
        if (!nodeIntersects(nodes, 0, qMinX, qMinY, qMaxX, qMaxY)) {
            return null;
        }
        final int[] leafBounds = snap.leafBounds;
        final @Nullable Object[] leafObjects = snap.leafObjects;
        final byte[] leafFlags = snap.leafFlags;
        final int[] leafToRaw = snap.leafToRaw;
        ObjectOpenHashSet<@Nullable Object> seen = null;
        state.beginTraversal();
        int nodeOff;
        while ((nodeOff = state.nextIntersectingLeaf(nodes, qMinX, qMinY, qMaxX, qMaxY)) >= 0) {
            final int start = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
            final int end = start + nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT];
            for (int i = start, b = start << 2; i < end; i++, b += 4) {
                final byte flag = leafFlags[i];
                if (!leafIntersects(leafBounds, flag, i, b, leafToRaw, qMinX, qMinY, qMaxX, qMaxY)) {
                    continue;
                }
                final Object obj = leafObjects[i];
                if (!forceDedup && (flag & LEAF_FLAG_NEEDS_DEDUP) == 0) {
                    emitObject(state, out, obj);
                } else {
                    if (seen == null) {
                        seen = new ObjectOpenHashSet<>();
                    }
                    if (seen.add(obj)) {
                        emitObject(state, out, obj);
                    }
                }
            }
        }
        return seen;
    }

    private static void traverseFastUniqueIndicesAfter(final Snapshot snap,
                                                       final CollisionGridBvhBuild.CompactTree tree,
                                                       final int[] leafEntityIndices,
                                                       final int minExclusiveIndex,
                                                       final int qMinX,
                                                       final int qMinY,
                                                       final int qMaxX,
                                                       final int qMaxY,
                                                       final TraversalState state,
                                                       final IntArrayList outIndices) {
        final int[] nodes = tree.nodes;
        final int[] leafBounds = snap.leafBounds;
        state.beginTraversal();
        int nodeOff;
        while ((nodeOff = state.nextIntersectingLeaf(nodes, qMinX, qMinY, qMaxX, qMaxY)) >= 0) {
            final int start = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
            final int end = start + nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT];
            for (int i = start, b = start << 2; i < end; i++, b += 4) {
                final int entityIdx = leafEntityIndices[i];
                if (entityIdx > minExclusiveIndex && rectIntersects(leafBounds, b, qMinX, qMinY, qMaxX, qMaxY)) {
                    outIndices.add(entityIdx);
                }
            }
        }
    }

    private @Nullable IntOpenHashSet traverseGeneralIndicesAfter(final Snapshot snap,
                                                                 final CollisionGridBvhBuild.CompactTree tree,
                                                                 final int[] leafEntityIndices,
                                                                 final int minExclusiveIndex,
                                                                 final int qMinX,
                                                                 final int qMinY,
                                                                 final int qMaxX,
                                                                 final int qMaxY,
                                                                 final TraversalState state,
                                                                 final IntArrayList outIndices,
                                                                 final boolean forceDedup) {
        final int[] nodes = tree.nodes;
        if (!nodeIntersects(nodes, 0, qMinX, qMinY, qMaxX, qMaxY)) {
            return null;
        }
        final int[] leafBounds = snap.leafBounds;
        final byte[] leafFlags = snap.leafFlags;
        final int[] leafToRaw = snap.leafToRaw;
        IntOpenHashSet seen = null;
        state.beginTraversal();
        int nodeOff;
        while ((nodeOff = state.nextIntersectingLeaf(nodes, qMinX, qMinY, qMaxX, qMaxY)) >= 0) {
            final int start = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
            final int end = start + nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT];
            for (int i = start, b = start << 2; i < end; i++, b += 4) {
                final int entityIdx = leafEntityIndices[i];
                if (entityIdx <= minExclusiveIndex) {
                    continue;
                }
                final byte flag = leafFlags[i];
                if (!leafIntersects(leafBounds, flag, i, b, leafToRaw, qMinX, qMinY, qMaxX, qMaxY)) {
                    continue;
                }
                if (!forceDedup && (flag & LEAF_FLAG_NEEDS_DEDUP) == 0) {
                    outIndices.add(entityIdx);
                } else {
                    if (seen == null) {
                        seen = new IntOpenHashSet();
                    }
                    if (seen.add(entityIdx)) {
                        outIndices.add(entityIdx);
                    }
                }
            }
        }
        return seen;
    }

    private boolean leafIntersects(final int[] leafBounds,
                                   final byte flag,
                                   final int leafIdx,
                                   final int boundsOff,
                                   final int[] leafToRaw,
                                   final int qMinX,
                                   final int qMinY,
                                   final int qMaxX,
                                   final int qMaxY) {
        if ((flag & LEAF_FLAG_EMPTY) != 0) {
            return false;
        }
        if ((flag & LEAF_FLAG_MULTI_RECT) == 0) {
            return rectIntersects(leafBounds, boundsOff, qMinX, qMinY, qMaxX, qMaxY);
        }
        final @Nullable List<int[]> @Nullable [] multiAvail = this.rawMultiAvail;
        return multiRectIntersects(multiAvail == null ? null : multiAvail[leafToRaw[leafIdx]], qMinX, qMinY, qMaxX, qMaxY);
    }

    private static void emitObject(final TraversalState state,
                                   final @Nullable ObjectArrayList<@Nullable Object> out,
                                   final @Nullable Object obj) {
        if (out != null) {
            out.add(obj);
        } else {
            state.appendScratch(obj);
        }
    }

    private static ObjectOpenHashSet<@Nullable Object> seedSeenObjects(final TraversalState state,
                                                                       final @Nullable ObjectArrayList<@Nullable Object> out) {
        final ObjectOpenHashSet<@Nullable Object> seen = new ObjectOpenHashSet<>();
        if (out != null) {
            for (int k = 0, n = out.size(); k < n; k++) {
                seen.add(out.get(k));
            }
        } else {
            for (int k = 0, n = state.scratchCount; k < n; k++) {
                seen.add(state.scratch[k]);
            }
        }
        return seen;
    }

    private int clampMinX(final float centerX, final float width) {
        final int v = (int) (baseX + (centerX - width / 2.0f) / cellSize);
        return Math.max(0, v);
    }

    private int clampMinY(final float centerY, final float height) {
        final int v = (int) (baseY + (centerY - height / 2.0f) / cellSize);
        return Math.max(0, v);
    }

    private int clampMaxX(final float centerX, final float width) {
        final int v = (int) (baseX + (centerX + width / 2.0f) / cellSize);
        return Math.min(gridWidth - 1, v);
    }

    private int clampMaxY(final float centerY, final float height) {
        final int v = (int) (baseY + (centerY + height / 2.0f) / cellSize);
        return Math.min(gridHeight - 1, v);
    }

    private static boolean nodeIntersects(final int[] nodes,
                                          final int off,
                                          final int qMinX,
                                          final int qMinY,
                                          final int qMaxX,
                                          final int qMaxY) {
        return qMinX <= nodes[off + CollisionGridBvhBuild.OFF_MAX_X]
                && nodes[off + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                && qMinY <= nodes[off + CollisionGridBvhBuild.OFF_MAX_Y]
                && nodes[off + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
    }

    private static boolean rectIntersects(final int[] bounds,
                                          final int off,
                                          final int qMinX,
                                          final int qMinY,
                                          final int qMaxX,
                                          final int qMaxY) {
        return bounds[off] <= qMaxX && qMinX <= bounds[off + 2]
                && bounds[off + 1] <= qMaxY && qMinY <= bounds[off + 3];
    }

    private boolean rawEntryIntersects(final int rawIdx,
                                       final int qMinX,
                                       final int qMinY,
                                       final int qMaxX,
                                       final int qMaxY) {
        final List<int[]> multi = rawMultiAvail == null ? null : rawMultiAvail[rawIdx];
        if (multi == null) {
            return rectIntersects(rawBounds, rawIdx << 2, qMinX, qMinY, qMaxX, qMaxY);
        }
        return multiRectIntersects(multi, qMinX, qMinY, qMaxX, qMaxY);
    }

    private static boolean multiRectIntersects(final @Nullable List<int[]> multi,
                                               final int qMinX,
                                               final int qMinY,
                                               final int qMaxX,
                                               final int qMaxY) {
        if (multi == null) {
            return false;
        }
        for (int i = 0, n = multi.size(); i < n; i++) {
            if (rectIntersects(multi.get(i), 0, qMinX, qMinY, qMaxX, qMaxY)) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private void growRawStorage(final int minCap) {
        int newCap = Math.max(INITIAL_RAW_CAPACITY, rawObjects.length << 1);
        if (newCap < minCap) {
            newCap = minCap;
        }
        rawObjects = Arrays.copyOf(rawObjects, newCap);
        rawBounds = Arrays.copyOf(rawBounds, newCap << 2);
        if (rawEntityIndices != null) {
            final int oldLen = rawEntityIndices.length;
            rawEntityIndices = Arrays.copyOf(rawEntityIndices, newCap);
            Arrays.fill(rawEntityIndices, oldLen, newCap, -1);
        }
        if (rawEmpty != null) {
            rawEmpty = Arrays.copyOf(rawEmpty, newCap);
        }
        if (rawMultiAvail != null) {
            rawMultiAvail = Arrays.copyOf(rawMultiAvail, newCap);
        }
    }

    private boolean[] ensureRawEmpty() {
        boolean[] empty = this.rawEmpty;
        if (empty == null) {
            empty = new boolean[rawObjects.length];
            this.rawEmpty = empty;
        }
        return empty;
    }

    private HashMap<@Nullable Object, IntArrayList> ensureRemoveIndex() {
        HashMap<@Nullable Object, IntArrayList> index = this.removeIndex;
        if (index != null) {
            return index;
        }
        index = new HashMap<>(Math.max(16, rawCount << 1));
        this.removeIndex = index;
        final boolean[] empty = ensureRawEmpty();
        for (int i = 0; i < rawCount; i++) {
            if (!empty[i]) {
                index.computeIfAbsent(rawObjects[i], k -> new IntArrayList(1)).add(i);
            }
        }
        return index;
    }

    private @Nullable Object[] ensureUniqueSlotIndex() {
        @Nullable Object[] keys = this.uniqueSlotKeys;
        if (keys != null) {
            return keys;
        }
        final int cap = tableSizeFor(Math.max(16, rawCount));
        if (!STORAGE_POOL.get().acquireUniqueSlot(this, cap) || this.uniqueSlotKeys == null) {
            this.uniqueSlotKeys = new @Nullable Object[cap];
            this.uniqueSlotIdx = new int[cap];
            Arrays.fill(this.uniqueSlotIdx, SLOT_EMPTY);
            this.uniqueSlotMask = cap - 1;
        }
        uniqueSlotSize = 0;
        for (int i = 0; i < rawCount; i++) {
            if (rawEmpty != null && rawEmpty[i]) {
                continue;
            }
            final Object obj = rawObjects[i];
            if (obj != null) {
                trackUniqueSlotOnAdd(obj, i);
            }
        }
        keys = this.uniqueSlotKeys;
        return keys != null ? keys : EMPTY_OBJECT_ARRAY;
    }

    private int findUniqueSlot(final @Nullable Object[] keys, final Object object) {
        final int mask = this.uniqueSlotMask;
        int slot = mixHash(object.hashCode()) & mask;
        while (true) {
            final Object existing = keys[slot];
            if (existing == null) {
                return -1;
            }
            if (existing == object || existing.equals(object)) {
                return slot;
            }
            slot = (slot + 1) & mask;
        }
    }

    private void trackUniqueSlotOnAdd(final Object object, final int rawIdx) {
        @Nullable Object[] keys = this.uniqueSlotKeys;
        int[] vals = this.uniqueSlotIdx;
        if (keys == null || vals == null) {
            return;
        }
        if ((uniqueSlotSize + 1) * 10 >= keys.length * 7) {
            rehashUniqueSlotIndex(keys, vals, keys.length << 1);
            keys = this.uniqueSlotKeys;
            vals = this.uniqueSlotIdx;
            if (keys == null || vals == null) {
                return;
            }
        }
        final int mask = this.uniqueSlotMask;
        int slot = mixHash(object.hashCode()) & mask;
        while (true) {
            final Object existing = keys[slot];
            if (existing == null) {
                keys[slot] = object;
                vals[slot] = rawIdx;
                uniqueSlotSize++;
                return;
            }
            if (existing == object || existing.equals(object)) {
                final int prev = vals[slot];
                if (prev >= 0 && rawEmpty != null && rawEmpty[prev]) {
                    vals[slot] = rawIdx;
                } else {
                    vals[slot] = SLOT_DUPLICATE;
                }
                return;
            }
            slot = (slot + 1) & mask;
        }
    }

    private void rehashUniqueSlotIndex(final @Nullable Object[] oldKeys, final int[] oldVals, final int newCap) {
        final @Nullable Object[] newKeys = new @Nullable Object[newCap];
        final int[] newVals = new int[newCap];
        Arrays.fill(newVals, SLOT_EMPTY);
        final int newMask = newCap - 1;
        int newSize = 0;

        for (int i = 0; i < oldKeys.length; i++) {
            final Object key = oldKeys[i];
            if (key == null) {
                continue;
            }
            final int val = oldVals[i];
            if (val >= 0 && rawEmpty != null && rawEmpty[val]) {
                continue;
            }
            int slot = mixHash(key.hashCode()) & newMask;
            while (newKeys[slot] != null) {
                slot = (slot + 1) & newMask;
            }
            newKeys[slot] = key;
            newVals[slot] = val;
            newSize++;
        }

        this.uniqueSlotKeys = newKeys;
        this.uniqueSlotIdx = newVals;
        this.uniqueSlotMask = newMask;
        this.uniqueSlotSize = newSize;
    }

    private void markRawEmpty(final int rawIdx) {
        ensureRawEmpty()[rawIdx] = true;
        if (rawMultiAvail != null) {
            rawMultiAvail[rawIdx] = null;
        }
        final Snapshot snap = snapshot;
        if (snap != null && snap.tree != null && rawIdx < snap.builtRawCount) {
            final int leafPos = snap.rawToLeaf[rawIdx];
            if (leafPos >= 0) {
                snap.fastUniqueReadOnly = false;
                snap.leafFlags[leafPos] |= LEAF_FLAG_EMPTY;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void setRawRects(final int rawIdx, final List<int[]> rects) {
        if (rects.isEmpty()) {
            markRawEmpty(rawIdx);
            return;
        }
        ensureRawEmpty()[rawIdx] = false;
        final Snapshot snap = snapshot;
        final int leafPos = (snap != null && snap.tree != null && rawIdx < snap.builtRawCount)
                ? snap.rawToLeaf[rawIdx]
                : -1;
        if (rects.size() == 1) {
            final int[] r = rects.get(0);
            final int b = rawIdx << 2;
            rawBounds[b] = r[0];
            rawBounds[b + 1] = r[1];
            rawBounds[b + 2] = r[2];
            rawBounds[b + 3] = r[3];
            if (rawMultiAvail != null) {
                rawMultiAvail[rawIdx] = null;
            }
            if (leafPos >= 0 && snap != null) {
                snap.fastUniqueReadOnly = false;
                final int lb = leafPos << 2;
                snap.leafBounds[lb] = r[0];
                snap.leafBounds[lb + 1] = r[1];
                snap.leafBounds[lb + 2] = r[2];
                snap.leafBounds[lb + 3] = r[3];
                snap.leafFlags[leafPos] = (byte) (snap.leafFlags[leafPos] & ~(LEAF_FLAG_EMPTY | LEAF_FLAG_MULTI_RECT));
            }
            return;
        }
        if (rawMultiAvail == null) {
            rawMultiAvail = new List[rawObjects.length];
        }
        rawMultiAvail[rawIdx] = rects;
        if (leafPos >= 0 && snap != null) {
            snap.fastUniqueReadOnly = false;
            snap.leafFlags[leafPos] = (byte) ((snap.leafFlags[leafPos] & ~LEAF_FLAG_EMPTY) | LEAF_FLAG_MULTI_RECT);
        }
    }

    private List<int[]> toRawRectList(final int rawIdx) {
        if (rawEmpty != null && rawEmpty[rawIdx]) {
            return Collections.emptyList();
        }
        final @Nullable List<int[]> @Nullable [] multiAvail = this.rawMultiAvail;
        if (multiAvail != null) {
            final List<int[]> existing = multiAvail[rawIdx];
            if (existing != null) {
                return existing;
            }
        }
        final int b = rawIdx << 2;
        final List<int[]> list = new ArrayList<>(1);
        list.add(new int[] {rawBounds[b], rawBounds[b + 1], rawBounds[b + 2], rawBounds[b + 3]});
        return list;
    }

    private static List<int[]> subtractSingleRect(final int minX, final int minY, final int maxX, final int maxY,
                                                  final int ix0, final int iy0, final int ix1, final int iy1) {
        final ArrayList<int[]> out = new ArrayList<>(4);
        if (minX < ix0) {
            out.add(new int[] {minX, minY, ix0 - 1, maxY});
        }
        if (ix1 < maxX) {
            out.add(new int[] {ix1 + 1, minY, maxX, maxY});
        }
        if (minY < iy0) {
            out.add(new int[] {ix0, minY, ix1, iy0 - 1});
        }
        if (iy1 < maxY) {
            out.add(new int[] {ix0, iy1 + 1, ix1, maxY});
        }
        return out;
    }

    private static int tableSizeFor(final int count) {
        int cap = Math.max(16, count << 1);
        int n = Integer.highestOneBit(cap - 1) << 1;
        return n > 0 ? n : (1 << 30);
    }

    private static int mixHash(int h) {
        h ^= (h >>> 16);
        return h;
    }

    private static PrimaryTraversalState bindPrimaryState(final Thread current) {
        synchronized (CollisionGridBvh.class) {
            PrimaryTraversalState primary = primaryTraversalState;
            if (primary == null) {
                primary = new PrimaryTraversalState(current);
                primaryTraversalState = primary;
            }
            return primary;
        }
    }

    private static TraversalState acquireTraversalState() {
        final Thread current = Thread.currentThread();
        PrimaryTraversalState primary = primaryTraversalState;
        if (primary == null) {
            primary = bindPrimaryState(current);
        }
        if (primary.owner == current) {
            if (!primary.state.inUse) {
                primary.state.inUse = true;
                return primary.state;
            }
            // 嵌套查询（如 hashCode/equals 内再次触发查询）必须使用独立缓冲，避免覆盖外层遍历栈。
            return new TraversalState(false);
        }
        final TraversalState tl = TRAVERSAL_STATE.get();
        if (!tl.inUse) {
            tl.inUse = true;
            return tl;
        }
        return new TraversalState(false);
    }

    private static void releaseTraversalState(final TraversalState state) {
        if (state.pooled) {
            state.inUse = false;
        }
    }

    boolean isFastUniqueReadOnly() {
        final Snapshot snap = snapshot;
        return snap != null && snap.fastUniqueReadOnly;
    }

    int builtNodeCount() {
        final Snapshot snap = snapshot;
        return snap == null || snap.tree == null ? 0 : snap.tree.nodeCount;
    }

    int snapshotBuildCount() {
        return snapshotBuildCount;
    }

    int currentRefitCount() {
        final Snapshot snap = snapshot;
        return snap == null ? 0 : snap.refitCount;
    }

    boolean isRemoveIndexAllocated() {
        return removeIndex != null;
    }

    private static final class BuildScratch {

        int[]       keys        = new int[0];
        int[]       order       = new int[0];
        int[]       aliveBounds = new int[0];
        int[]       aliveToRaw  = new int[0];
        int[]       dstKeys     = new int[0];
        int[]       dstOrder    = new int[0];
        final int[] counts      = new int[256];

        @Nullable
        Object[] idTable = new @Nullable Object[0];

        int[] idFirstPos = new int[0];

        void ensureCapacity(final int aliveCount, final int tableCap) {
            if (keys.length < aliveCount) {
                final int next = Math.max(aliveCount, keys.length << 1);
                keys = new int[next];
                order = new int[next];
                aliveBounds = new int[next << 2];
                aliveToRaw = new int[next];
                dstKeys = new int[next];
                dstOrder = new int[next];
            }
            if (idTable.length < tableCap) {
                idTable = new @Nullable Object[tableCap];
                idFirstPos = new int[tableCap];
            }
        }

    }

    private static final class Snapshot {

        final CollisionGridBvhBuild.@Nullable CompactTree tree;

        final int[]  leafBounds;
        final byte[] leafFlags;
        final int[]  leafToRaw;
        final int[]  rawToLeaf;

        final @Nullable Object[] leafObjects;
        final int @Nullable []   leafEntityIndices;

        final int leafCount;
        final int builtRawCount;
        final int refitRebuildThreshold;
        int       refitCount;

        volatile boolean fastUniqueReadOnly;

        Snapshot(final CollisionGridBvhBuild.@Nullable CompactTree tree,
                 final int[] leafBounds,
                 final @Nullable Object[] leafObjects,
                 final byte[] leafFlags,
                 final int @Nullable [] leafEntityIndices,
                 final int[] leafToRaw,
                 final int[] rawToLeaf,
                 final int leafCount,
                 final int builtRawCount,
                 final boolean fastUniqueReadOnly,
                 final int refitRebuildThreshold) {
            this.tree = tree;
            this.leafBounds = leafBounds;
            this.leafObjects = leafObjects;
            this.leafFlags = leafFlags;
            this.leafEntityIndices = leafEntityIndices;
            this.leafToRaw = leafToRaw;
            this.rawToLeaf = rawToLeaf;
            this.leafCount = leafCount;
            this.builtRawCount = builtRawCount;
            this.fastUniqueReadOnly = fastUniqueReadOnly;
            this.refitRebuildThreshold = refitRebuildThreshold;
        }

    }

    private static final class PrimaryTraversalState {

        final Thread         owner;
        final TraversalState state = new TraversalState(true);

        PrimaryTraversalState(final Thread owner) {
            this.owner = owner;
        }

    }

    private static final class TraversalState {

        final boolean pooled;
        int[]         stack = new int[64];
        int           sp;

        @Nullable
        Object[] scratch;

        int     scratchCount;
        boolean inUse;

        TraversalState() {
            this(true);
        }

        TraversalState(final boolean pooled) {
            this.pooled = pooled;
            this.scratch = new @Nullable Object[32];
        }

        void beginTraversal() {
            stack[0] = 0;
            sp = 1;
        }

        int nextIntersectingLeaf(final int[] nodes,
                                 final int qMinX,
                                 final int qMinY,
                                 final int qMaxX,
                                 final int qMaxY) {
            int[] s = stack;
            int top = sp;
            while (top > 0) {
                int nodeOff = s[--top];
                while (true) {
                    if (nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT] > 0) {
                        sp = top;
                        return nodeOff;
                    }
                    final int leftOff = nodeOff + CollisionGridBvhBuild.NODE_STRIDE;
                    final int rightOff = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
                    final boolean hitLeft = nodeIntersects(nodes, leftOff, qMinX, qMinY, qMaxX, qMaxY);
                    final boolean hitRight = nodeIntersects(nodes, rightOff, qMinX, qMinY, qMaxX, qMaxY);
                    if (hitLeft) {
                        if (hitRight) {
                            if (top >= s.length) {
                                s = Arrays.copyOf(s, s.length << 1);
                                stack = s;
                            }
                            s[top++] = rightOff;
                        }
                        nodeOff = leftOff;
                    } else if (hitRight) {
                        nodeOff = rightOff;
                    } else {
                        break;
                    }
                }
            }
            sp = 0;
            return -1;
        }

        void appendScratch(final @Nullable Object value) {
            final int index = scratchCount;
            if (index >= scratch.length) {
                scratch = Arrays.copyOf(scratch, scratch.length << 1);
            }
            scratch[index] = value;
            scratchCount = index + 1;
        }

    }

    private static final class SingleObjectIterator implements Iterator<@Nullable Object> {

        private final @Nullable Object element;

        private boolean consumed;

        SingleObjectIterator(final @Nullable Object element) {
            this.element = element;
        }

        @Override
        public boolean hasNext() {
            return !consumed;
        }

        @Override
        public @Nullable Object next() {
            if (consumed) {
                throw new NoSuchElementException();
            }
            consumed = true;
            return element;
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException();
        }

    }

    private static final class SnapshotIterator implements Iterator<@Nullable Object> {

        private final @Nullable Object[] data;

        private final int size;

        private int cursor;

        SnapshotIterator(final @Nullable Object[] data, final int size) {
            this.data = data;
            this.size = size;
        }

        @Override
        public boolean hasNext() {
            return cursor < size;
        }

        @Override
        public @Nullable Object next() {
            if (cursor >= size) {
                throw new NoSuchElementException();
            }
            return data[cursor++];
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException();
        }

    }

    private static final class SnapshotArrayPool {

        private final Thread ownerThread;

        private final @Nullable Object[] @Nullable [] freeArrays;

        private int freeCount;

        SnapshotArrayPool(final Thread ownerThread) {
            this.ownerThread = ownerThread;
            this.freeArrays = new @Nullable Object[MAX_POOLED_SNAPSHOT_ARRAYS][];
        }

        Iterator<@Nullable Object> acquireIterator(final @Nullable Object[] source, final int count) {
            @Nullable Object[] buf = null;
            if (freeCount > 0) {
                final int idx = --freeCount;
                buf = freeArrays[idx];
                freeArrays[idx] = null;
                if (buf != null && buf.length < count) {
                    int newCap = buf.length << 1;
                    if (newCap < count) {
                        newCap = count;
                    }
                    if (newCap > MAX_POOLED_SNAPSHOT_CAPACITY) {
                        newCap = MAX_POOLED_SNAPSHOT_CAPACITY;
                    }
                    buf = new @Nullable Object[newCap];
                }
            }
            if (buf == null) {
                buf = new @Nullable Object[Math.max(INITIAL_SNAPSHOT_ARRAY_CAP, count)];
            }
            System.arraycopy(source, 0, buf, 0, count);
            return new PooledArraySnapshotIterator(this, ownerThread, buf, count);
        }

        void release(final @Nullable Object[] array) {
            if (freeCount < freeArrays.length) {
                freeArrays[freeCount++] = array;
            }
        }

    }

    private static final class PooledArraySnapshotIterator implements Iterator<@Nullable Object> {

        private final SnapshotArrayPool ownerPool;

        private final Thread ownerThread;

        private @Nullable Object[] items;

        private int index;
        private int size;

        PooledArraySnapshotIterator(final SnapshotArrayPool ownerPool,
                                    final Thread ownerThread,
                                    final @Nullable Object[] items,
                                    final int size) {
            this.ownerPool = ownerPool;
            this.ownerThread = ownerThread;
            this.items = items;
            this.size = size;
        }

        @Override
        public boolean hasNext() {
            if (index < size) {
                return true;
            }
            final @Nullable Object[] buf = items;
            if (buf != EMPTY_OBJECT_ARRAY) {
                final int oldSize = size;
                Arrays.fill(buf, 0, oldSize, null);
                items = EMPTY_OBJECT_ARRAY;
                index = 0;
                size = 0;
                if (Thread.currentThread() == ownerThread) {
                    ownerPool.release(buf);
                }
            }
            return false;
        }

        @Override
        public @Nullable Object next() {
            if (index >= size) {
                throw new NoSuchElementException();
            }
            return items[index++];
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException();
        }

    }

    private static int pooledCapacityFor(final int required) {
        if (required >= MAX_POOLED_ARRAY_CAPACITY) {
            return required;
        }
        final int cap = Math.max(64, required);
        final int rounded = Integer.highestOneBit(cap - 1) << 1;
        return Math.min(rounded, MAX_POOLED_ARRAY_CAPACITY);
    }

    private static final class StoragePool {

        private static final int RAW_RING_MASK = MAX_POOLED_STORAGE_ENTRIES - 1;

        private final @Nullable Object[] @Nullable [] rawObjects;

        private final int[] @Nullable [] rawBounds = new int[MAX_POOLED_STORAGE_ENTRIES][];

        private int rawHead;
        private int rawCount;

        private final @Nullable Object[] @Nullable [] uniqueKeys;

        private final int[] @Nullable [] uniqueIdx = new int[MAX_POOLED_STORAGE_ENTRIES][];

        private int uniqueCount;

        private final int[] @Nullable []  snapLeafBounds        = new int[MAX_POOLED_STORAGE_ENTRIES][];
        private final byte[] @Nullable [] snapLeafFlags         = new byte[MAX_POOLED_STORAGE_ENTRIES][];
        private final int[] @Nullable []  snapLeafEntityIndices = new int[MAX_POOLED_STORAGE_ENTRIES][];
        private final int[] @Nullable []  snapLeafToRaw         = new int[MAX_POOLED_STORAGE_ENTRIES][];
        private final int[] @Nullable []  snapRawToLeaf         = new int[MAX_POOLED_STORAGE_ENTRIES][];

        private final @Nullable Object[] @Nullable [] snapLeafObjects;

        private final int[] @Nullable [] snapNodes       = new int[MAX_POOLED_STORAGE_ENTRIES][];
        private final int[] @Nullable [] snapParentOff   = new int[MAX_POOLED_STORAGE_ENTRIES][];
        private final int[] @Nullable [] snapLeafNodeOff = new int[MAX_POOLED_STORAGE_ENTRIES][];

        private int snapshotCount;

        StoragePool() {
            this.rawObjects = new @Nullable Object[MAX_POOLED_STORAGE_ENTRIES][];
            this.uniqueKeys = new @Nullable Object[MAX_POOLED_STORAGE_ENTRIES][];
            this.snapLeafObjects = new @Nullable Object[MAX_POOLED_STORAGE_ENTRIES][];
        }

        int @Nullable []  claimedLeafBounds;
        byte @Nullable [] claimedLeafFlags;
        int @Nullable []  claimedLeafEntityIndices;
        int @Nullable []  claimedLeafToRaw;
        int @Nullable []  claimedRawToLeaf;
        int @Nullable []  claimedNodes;
        int @Nullable []  claimedParentOff;
        int @Nullable []  claimedLeafNodeOff;

        @Nullable
        Object @Nullable [] claimedLeafObjects;

        void offerRaw(final @Nullable Object[] objects, final int[] bounds, final int usedCount) {
            if (objects.length > MAX_POOLED_ARRAY_CAPACITY || bounds.length != (objects.length << 2)) {
                return;
            }
            final int targetSlot;
            if (rawCount < MAX_POOLED_STORAGE_ENTRIES) {
                targetSlot = (rawHead + rawCount) & RAW_RING_MASK;
                rawCount++;
            } else {
                int smallestSlot = rawHead;
                final @Nullable Object[] headArr = rawObjects[smallestSlot];
                int smallestCap = headArr == null ? 0 : headArr.length;
                for (int i = 1; i < rawCount; i++) {
                    final int slot = (rawHead + i) & RAW_RING_MASK;
                    final @Nullable Object[] slotArr = rawObjects[slot];
                    final int c = slotArr == null ? 0 : slotArr.length;
                    if (c < smallestCap) {
                        smallestCap = c;
                        smallestSlot = slot;
                    }
                }
                if (objects.length <= smallestCap) {
                    return;
                }
                targetSlot = smallestSlot;
            }
            Arrays.fill(objects, 0, Math.min(usedCount, objects.length), null);
            rawObjects[targetSlot] = objects;
            rawBounds[targetSlot] = bounds;
        }

        boolean acquireRaw(final CollisionGridBvh target) {
            if (rawCount == 0) {
                return false;
            }
            final int slot = rawHead;
            final @Nullable Object[] objs = rawObjects[slot];
            final int[] bounds = rawBounds[slot];
            rawObjects[slot] = null;
            rawBounds[slot] = null;
            rawHead = (slot + 1) & RAW_RING_MASK;
            rawCount--;
            if (objs == null || bounds == null) {
                return false;
            }
            target.rawObjects = objs;
            target.rawBounds = bounds;
            return true;
        }

        void offerUniqueSlot(final @Nullable Object[] keys, final int[] idx) {
            if (keys.length != idx.length
                    || keys.length < 16
                    || keys.length > MAX_POOLED_ARRAY_CAPACITY
                    || (keys.length & (keys.length - 1)) != 0) {
                return;
            }
            final int targetSlot;
            if (uniqueCount < MAX_POOLED_STORAGE_ENTRIES) {
                targetSlot = uniqueCount++;
            } else {
                int smallestIdx = 0;
                final @Nullable Object[] firstKeys = uniqueKeys[0];
                int smallestCap = firstKeys == null ? 0 : firstKeys.length;
                for (int i = 1; i < uniqueCount; i++) {
                    final @Nullable Object[] slotKeys = uniqueKeys[i];
                    final int c = slotKeys == null ? 0 : slotKeys.length;
                    if (c < smallestCap) {
                        smallestCap = c;
                        smallestIdx = i;
                    }
                }
                if (keys.length <= smallestCap) {
                    return;
                }
                targetSlot = smallestIdx;
            }
            Arrays.fill(keys, null);
            Arrays.fill(idx, SLOT_EMPTY);
            uniqueKeys[targetSlot] = keys;
            uniqueIdx[targetSlot] = idx;
        }

        boolean acquireUniqueSlot(final CollisionGridBvh target, final int minCap) {
            int bestIdx = -1;
            int bestCap = Integer.MAX_VALUE;
            for (int i = 0; i < uniqueCount; i++) {
                final @Nullable Object[] slotKeys = uniqueKeys[i];
                if (slotKeys == null) {
                    continue;
                }
                final int c = slotKeys.length;
                if (c >= minCap && c < bestCap) {
                    bestCap = c;
                    bestIdx = i;
                }
            }
            if (bestIdx < 0) {
                return false;
            }
            final @Nullable Object[] keys = uniqueKeys[bestIdx];
            final int[] idx = uniqueIdx[bestIdx];
            uniqueCount--;
            uniqueKeys[bestIdx] = uniqueKeys[uniqueCount];
            uniqueIdx[bestIdx] = uniqueIdx[uniqueCount];
            uniqueKeys[uniqueCount] = null;
            uniqueIdx[uniqueCount] = null;
            if (keys == null || idx == null) {
                return false;
            }
            target.uniqueSlotKeys = keys;
            target.uniqueSlotIdx = idx;
            target.uniqueSlotMask = keys.length - 1;
            return true;
        }

        void offerSnapshot(final Snapshot snap, final CollisionGridBvhBuild.CompactTree tree) {
            if (snap.leafObjects.length > MAX_POOLED_ARRAY_CAPACITY
                    || snap.leafBounds.length > (MAX_POOLED_ARRAY_CAPACITY << 2)
                    || snap.leafFlags.length > MAX_POOLED_ARRAY_CAPACITY
                    || snap.leafToRaw.length > MAX_POOLED_ARRAY_CAPACITY
                    || snap.rawToLeaf.length > MAX_POOLED_ARRAY_CAPACITY
                    || (snap.leafEntityIndices != null && snap.leafEntityIndices.length > MAX_POOLED_ARRAY_CAPACITY)
                    || tree.nodes.length > MAX_POOLED_ARRAY_CAPACITY * CollisionGridBvhBuild.NODE_STRIDE
                    || tree.parentOff.length > MAX_POOLED_ARRAY_CAPACITY
                    || tree.leafNodeOff.length > MAX_POOLED_ARRAY_CAPACITY) {
                return;
            }
            final int targetSlot;
            if (snapshotCount < MAX_POOLED_STORAGE_ENTRIES) {
                targetSlot = snapshotCount++;
            } else {
                int smallestIdx = 0;
                final @Nullable Object[] firstObjs = snapLeafObjects[0];
                int smallestCap = firstObjs == null ? 0 : firstObjs.length;
                for (int i = 1; i < snapshotCount; i++) {
                    final @Nullable Object[] slotObjs = snapLeafObjects[i];
                    final int c = slotObjs == null ? 0 : slotObjs.length;
                    if (c < smallestCap) {
                        smallestCap = c;
                        smallestIdx = i;
                    }
                }
                if (snap.leafObjects.length <= smallestCap) {
                    return;
                }
                targetSlot = smallestIdx;
            }
            Arrays.fill(snap.leafObjects, 0, Math.min(snap.leafCount, snap.leafObjects.length), null);
            snapLeafBounds[targetSlot] = snap.leafBounds;
            snapLeafObjects[targetSlot] = snap.leafObjects;
            snapLeafFlags[targetSlot] = snap.leafFlags;
            snapLeafEntityIndices[targetSlot] = snap.leafEntityIndices;
            snapLeafToRaw[targetSlot] = snap.leafToRaw;
            snapRawToLeaf[targetSlot] = snap.rawToLeaf;
            snapNodes[targetSlot] = tree.nodes;
            snapParentOff[targetSlot] = tree.parentOff;
            snapLeafNodeOff[targetSlot] = tree.leafNodeOff;
        }

        boolean claimSnapshot(final int aliveCount, final int total) {
            int bestExactIdx = -1;
            int bestExactCap = Integer.MAX_VALUE;
            int bestLeafIdx = -1;
            int bestLeafCap = Integer.MAX_VALUE;
            for (int i = 0; i < snapshotCount; i++) {
                final @Nullable Object[] slotObjs = snapLeafObjects[i];
                if (slotObjs == null) {
                    continue;
                }
                final int leafCap = slotObjs.length;
                if (leafCap < aliveCount) {
                    continue;
                }
                if (leafCap < bestLeafCap) {
                    bestLeafCap = leafCap;
                    bestLeafIdx = i;
                }
                final int[] slotRawToLeaf = snapRawToLeaf[i];
                if (slotRawToLeaf != null && slotRawToLeaf.length >= total && leafCap < bestExactCap) {
                    bestExactCap = leafCap;
                    bestExactIdx = i;
                }
            }
            final int slot = bestExactIdx >= 0 ? bestExactIdx : bestLeafIdx;
            if (slot < 0) {
                return false;
            }
            claimedLeafBounds = snapLeafBounds[slot];
            claimedLeafObjects = snapLeafObjects[slot];
            claimedLeafFlags = snapLeafFlags[slot];
            claimedLeafEntityIndices = snapLeafEntityIndices[slot];
            claimedLeafToRaw = snapLeafToRaw[slot];
            claimedRawToLeaf = snapRawToLeaf[slot];
            claimedNodes = snapNodes[slot];
            claimedParentOff = snapParentOff[slot];
            claimedLeafNodeOff = snapLeafNodeOff[slot];

            final int last = --snapshotCount;
            if (slot != last) {
                snapLeafBounds[slot] = snapLeafBounds[last];
                snapLeafObjects[slot] = snapLeafObjects[last];
                snapLeafFlags[slot] = snapLeafFlags[last];
                snapLeafEntityIndices[slot] = snapLeafEntityIndices[last];
                snapLeafToRaw[slot] = snapLeafToRaw[last];
                snapRawToLeaf[slot] = snapRawToLeaf[last];
                snapNodes[slot] = snapNodes[last];
                snapParentOff[slot] = snapParentOff[last];
                snapLeafNodeOff[slot] = snapLeafNodeOff[last];
            }
            snapLeafBounds[last] = null;
            snapLeafObjects[last] = null;
            snapLeafFlags[last] = null;
            snapLeafEntityIndices[last] = null;
            snapLeafToRaw[last] = null;
            snapRawToLeaf[last] = null;
            snapNodes[last] = null;
            snapParentOff[last] = null;
            snapLeafNodeOff[last] = null;
            return true;
        }

        void clearClaimedSnapshot() {
            claimedLeafBounds = null;
            claimedLeafObjects = null;
            claimedLeafFlags = null;
            claimedLeafEntityIndices = null;
            claimedLeafToRaw = null;
            claimedRawToLeaf = null;
            claimedNodes = null;
            claimedParentOff = null;
            claimedLeafNodeOff = null;
        }

    }

}

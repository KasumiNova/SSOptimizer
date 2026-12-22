package github.kasuminova.ssoptimizer.common.combat.ai.grid;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.apache.log4j.Logger;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

public final class CollisionGridBvh {
    private static final Logger LOGGER = Logger.getLogger(CollisionGridBvh.class);

    private static final int INITIAL_RAW_CAPACITY       = 64;
    private static final int OVERFLOW_REBUILD_THRESHOLD = 32;

    private static final byte LEAF_FLAG_EMPTY       = 1;
    private static final byte LEAF_FLAG_MULTI_RECT  = 2;
    private static final byte LEAF_FLAG_NEEDS_DEDUP = 4;

    private static final Iterator<Object> EMPTY_ITERATOR = new Iterator<>() {
        @Override
        public boolean hasNext() {
            return false;
        }

        @Override
        public Object next() {
            throw new NoSuchElementException();
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException();
        }
    };

    private static final ThreadLocal<TraversalState> TRAVERSAL_STATE = ThreadLocal.withInitial(TraversalState::new);
    private static volatile PrimaryTraversalState primaryTraversalState;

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

    private static final boolean ENABLED =
            SsoConfig.getBoolean(SsoConfigSchema.COMBAT_COLLISION_BVH);

    static {
        LOGGER.debug("[SSOptimizer] CollisionGrid BVH 查询优化: " + (ENABLED ? "启用" : "关闭（回退 fastutil 网格收集器）"));
    }

    private final int   baseX;
    private final int   baseY;
    private final int   gridWidth;
    private final int   gridHeight;
    private final float cellSize;

    private Object[]      rawObjects = new Object[INITIAL_RAW_CAPACITY];
    private int[]         rawBounds  = new int[INITIAL_RAW_CAPACITY << 2];
    private int[]         rawEntityIndices;
    private boolean[]     rawEmpty;
    private List<int[]>[] rawMultiAvail;
    private volatile int  rawCount;

    private HashMap<Object, IntArrayList> removeIndex;

    private volatile Snapshot snapshot;
    private volatile boolean  built;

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
    }

    public static boolean isEnabled() {
        return ENABLED;
    }

    public void addObject(final Object object,
                          final float centerX,
                          final float centerY,
                          final float width,
                          final float height) {
        addEntry(object, -1, centerX, centerY, width, height);
    }

    /**
     * 写入带紧凑实体下标的对象，供 {@link #queryIndicesAfter} 直接按有序下标检索候选对。
     */
    public void addIndexedObject(final Object object,
                                 final int entityIndex,
                                 final float centerX,
                                 final float centerY,
                                 final float width,
                                 final float height) {
        addEntry(object, entityIndex, centerX, centerY, width, height);
    }

    private void addEntry(final Object object,
                          final int entityIndex,
                          final float centerX,
                          final float centerY,
                          final float width,
                          final float height) {
        if (gridWidth <= 0 || gridHeight <= 0) {
            return;
        }
        int minX = (int) (baseX + (centerX - width / 2.0f) / cellSize);
        int minY = (int) (baseY + (centerY - height / 2.0f) / cellSize);
        int maxX = (int) (baseX + (centerX + width / 2.0f) / cellSize);
        int maxY = (int) (baseY + (centerY + height / 2.0f) / cellSize);
        if (minX < 0) minX = 0;
        if (minY < 0) minY = 0;
        if (maxX >= gridWidth) maxX = gridWidth - 1;
        if (maxY >= gridHeight) maxY = gridHeight - 1;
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
        if (removeIndex != null) {
            removeIndex.computeIfAbsent(object, k -> new IntArrayList(1)).add(idx);
        }
        rawCount = idx + 1;

        final Snapshot snap = snapshot;
        if (built && snap != null && (rawCount - snap.builtRawCount) >= OVERFLOW_REBUILD_THRESHOLD) {
            built = false;
        }
    }

    public void removeObject(final Object object,
                             final float centerX,
                             final float centerY,
                             final float width,
                             final float height) {
        if (gridWidth <= 0 || gridHeight <= 0 || rawCount == 0) {
            return;
        }
        int rMinX = (int) (baseX + (centerX - width / 2.0f) / cellSize);
        int rMinY = (int) (baseY + (centerY - height / 2.0f) / cellSize);
        int rMaxX = (int) (baseX + (centerX + width / 2.0f) / cellSize);
        int rMaxY = (int) (baseY + (centerY + height / 2.0f) / cellSize);
        if (rMinX < 0) rMinX = 0;
        if (rMinY < 0) rMinY = 0;
        if (rMaxX >= gridWidth) rMaxX = gridWidth - 1;
        if (rMaxY >= gridHeight) rMaxY = gridHeight - 1;
        if (rMinX > rMaxX || rMinY > rMaxY) {
            return;
        }

        ensureRemoveIndex();
        final IntArrayList candidates = removeIndex.get(object);
        if (candidates == null || candidates.isEmpty()) {
            return;
        }

        List<int[]> remainingList = null;
        int writePos = 0;
        final int candCount = candidates.size();
        for (int ci = 0; ci < candCount; ci++) {
            final int rawIdx = candidates.getInt(ci);
            if (rawEmpty[rawIdx]) {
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
                    if (ix0 == rMinX && ix1 == rMaxX && iy0 == rMinY && iy1 == rMaxY) {
                        for (int k = ci + 1; k < candCount; k++) {
                            candidates.set(writePos++, candidates.getInt(k));
                        }
                        break;
                    }
                    final List<int[]> remPieces = subtractSingleRect(rMinX, rMinY, rMaxX, rMaxY, ix0, iy0, ix1, iy1);
                    if (remPieces.isEmpty()) {
                        for (int k = ci + 1; k < candCount; k++) {
                            candidates.set(writePos++, candidates.getInt(k));
                        }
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

                final List<int[]> entryPieces = subtractSingleRect(eMinX, eMinY, eMaxX, eMaxY, ix0, iy0, ix1, iy1);
                setRawRects(rawIdx, entryPieces);
                if (!rawEmpty[rawIdx]) {
                    candidates.set(writePos++, rawIdx);
                }
                if (ix0 == rMinX && ix1 == rMaxX && iy0 == rMinY && iy1 == rMaxY) {
                    for (int k = ci + 1; k < candCount; k++) {
                        candidates.set(writePos++, candidates.getInt(k));
                    }
                    break;
                }
                final List<int[]> remPieces = subtractSingleRect(rMinX, rMinY, rMaxX, rMaxY, ix0, iy0, ix1, iy1);
                if (remPieces.isEmpty()) {
                    for (int k = ci + 1; k < candCount; k++) {
                        candidates.set(writePos++, candidates.getInt(k));
                    }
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
                remainingList.add(new int[]{rMinX, rMinY, rMaxX, rMaxY});
            }
            final List<int[]> entryRects = toRawRectList(rawIdx);
            final List<int[]> hit = CollisionGridBvhBuild.intersectRects(entryRects, remainingList);
            if (hit.isEmpty()) {
                candidates.set(writePos++, rawIdx);
                continue;
            }
            setRawRects(rawIdx, CollisionGridBvhBuild.subtractRects(entryRects, hit));
            if (!rawEmpty[rawIdx]) {
                candidates.set(writePos++, rawIdx);
            }
            remainingList = CollisionGridBvhBuild.subtractRects(remainingList, hit);
            if (remainingList.isEmpty()) {
                for (int k = ci + 1; k < candCount; k++) {
                    candidates.set(writePos++, candidates.getInt(k));
                }
                break;
            }
        }
        candidates.size(writePos);
        if (writePos == 0) {
            removeIndex.remove(object);
        }
    }

    /**
     * 主动构建只读 BVH 快照，供主线程在分发并行查询前调用以消除工作线程锁竞争。
     */
    public void ensureBuilt() {
        if (!built) {
            buildIfNeeded();
        }
    }

    public Iterator<Object> getCheckIterator(final float centerX,
                                             final float centerY,
                                             final float width,
                                             final float height) {
        if (gridWidth <= 0 || gridHeight <= 0 || rawCount == 0) {
            return EMPTY_ITERATOR;
        }
        int qMinX = (int) (baseX + (centerX - width / 2.0f) / cellSize);
        int qMinY = (int) (baseY + (centerY - height / 2.0f) / cellSize);
        int qMaxX = (int) (baseX + (centerX + width / 2.0f) / cellSize);
        int qMaxY = (int) (baseY + (centerY + height / 2.0f) / cellSize);
        if (qMinX < 0) qMinX = 0;
        if (qMinY < 0) qMinY = 0;
        if (qMaxX >= gridWidth) qMaxX = gridWidth - 1;
        if (qMaxY >= gridHeight) qMaxY = gridHeight - 1;
        if (qMinX > qMaxX || qMinY > qMaxY) {
            return EMPTY_ITERATOR;
        }

        if (!built) {
            buildIfNeeded();
        }
        final Snapshot snap = snapshot;
        final int totalRaw = rawCount;
        final boolean hasOverflow = snap == null ? totalRaw > 0 : snap.builtRawCount < totalRaw;

        if (!hasOverflow) {
            if (snap == null || snap.tree == null) {
                return EMPTY_ITERATOR;
            }
            final int[] nodes = snap.tree.nodes;
            if (qMinX > nodes[CollisionGridBvhBuild.OFF_MAX_X]
                    || nodes[CollisionGridBvhBuild.OFF_MIN_X] > qMaxX
                    || qMinY > nodes[CollisionGridBvhBuild.OFF_MAX_Y]
                    || nodes[CollisionGridBvhBuild.OFF_MIN_Y] > qMaxY) {
                return EMPTY_ITERATOR;
            }
        }

        final TraversalState state = acquireTraversalState();
        int hitCount = 0;
        try {
            ObjectOpenHashSet<Object> seen = null;
            if (snap != null && snap.tree != null) {
                if (snap.fastUniqueReadOnly && !hasOverflow) {
                    hitCount = traverseFastUniqueToScratch(snap, qMinX, qMinY, qMaxX, qMaxY, state);
                } else {
                    final DedupCollector collector = traverseGeneralToScratch(
                            snap, qMinX, qMinY, qMaxX, qMaxY, state, hasOverflow);
                    hitCount = collector.count;
                    seen = collector.seen;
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
                        seen = new ObjectOpenHashSet<>();
                        for (int k = 0; k < hitCount; k++) {
                            seen.add(state.scratch[k]);
                        }
                    }
                    if (seen.add(obj)) {
                        hitCount = state.appendScratch(hitCount, obj);
                    }
                }
            }

            if (hitCount == 0) {
                return EMPTY_ITERATOR;
            }
            if (hitCount == 1) {
                final Object single = state.scratch[0];
                state.scratch[0] = null;
                return new SingleObjectIterator(single);
            }
            final Object[] result = Arrays.copyOf(state.scratch, hitCount);
            Arrays.fill(state.scratch, 0, hitCount, null);
            return new SnapshotIterator(result, hitCount);
        } finally {
            if (hitCount > 0) {
                Arrays.fill(state.scratch, 0, Math.min(hitCount, state.scratch.length), null);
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
                          final ObjectArrayList<Object> out) {
        out.clear();
        if (gridWidth <= 0 || gridHeight <= 0 || rawCount == 0) {
            return;
        }
        int qMinX = (int) (baseX + (centerX - width / 2.0f) / cellSize);
        int qMinY = (int) (baseY + (centerY - height / 2.0f) / cellSize);
        int qMaxX = (int) (baseX + (centerX + width / 2.0f) / cellSize);
        int qMaxY = (int) (baseY + (centerY + height / 2.0f) / cellSize);
        if (qMinX < 0) qMinX = 0;
        if (qMinY < 0) qMinY = 0;
        if (qMaxX >= gridWidth) qMaxX = gridWidth - 1;
        if (qMaxY >= gridHeight) qMaxY = gridHeight - 1;
        if (qMinX > qMaxX || qMinY > qMaxY) {
            return;
        }

        if (!built) {
            buildIfNeeded();
        }
        final Snapshot snap = snapshot;
        final int totalRaw = rawCount;
        final boolean hasOverflow = snap == null ? totalRaw > 0 : snap.builtRawCount < totalRaw;

        if (!hasOverflow) {
            if (snap == null || snap.tree == null) {
                return;
            }
            final int[] nodes = snap.tree.nodes;
            if (qMinX > nodes[CollisionGridBvhBuild.OFF_MAX_X]
                    || nodes[CollisionGridBvhBuild.OFF_MIN_X] > qMaxX
                    || qMinY > nodes[CollisionGridBvhBuild.OFF_MAX_Y]
                    || nodes[CollisionGridBvhBuild.OFF_MIN_Y] > qMaxY) {
                return;
            }
        }

        final TraversalState state = acquireTraversalState();
        try {
            ObjectOpenHashSet<Object> seen = null;
            if (snap != null && snap.tree != null) {
                if (snap.fastUniqueReadOnly && !hasOverflow) {
                    traverseFastUniqueToList(snap, qMinX, qMinY, qMaxX, qMaxY, state, out);
                } else {
                    seen = traverseGeneralToList(snap, qMinX, qMinY, qMaxX, qMaxY, state, out, hasOverflow);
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
                        seen = new ObjectOpenHashSet<>();
                        for (int k = 0, n = out.size(); k < n; k++) {
                            seen.add(out.get(k));
                        }
                    }
                    if (seen.add(obj)) {
                        out.add(obj);
                    }
                }
            }
        } finally {
            releaseTraversalState(state);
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
        final int totalRaw = rawCount;
        if (gridWidth <= 0 || gridHeight <= 0 || totalRaw == 0 || rawEntityIndices == null) {
            return;
        }
        final int threshold = Math.max(-1, minExclusiveIndex);
        int qMinX = (int) (baseX + (centerX - width / 2.0f) / cellSize);
        int qMinY = (int) (baseY + (centerY - height / 2.0f) / cellSize);
        int qMaxX = (int) (baseX + (centerX + width / 2.0f) / cellSize);
        int qMaxY = (int) (baseY + (centerY + height / 2.0f) / cellSize);
        if (qMinX < 0) qMinX = 0;
        if (qMinY < 0) qMinY = 0;
        if (qMaxX >= gridWidth) qMaxX = gridWidth - 1;
        if (qMaxY >= gridHeight) qMaxY = gridHeight - 1;
        if (qMinX > qMaxX || qMinY > qMaxY) {
            return;
        }

        if (!built) {
            buildIfNeeded();
        }
        final Snapshot snap = snapshot;
        final int currentTotalRaw = rawCount;
        final boolean hasOverflow = snap == null ? currentTotalRaw > 0 : snap.builtRawCount < currentTotalRaw;

        if (!hasOverflow) {
            if (snap == null || snap.tree == null || snap.leafEntityIndices == null) {
                return;
            }
            final int[] nodes = snap.tree.nodes;
            if (qMinX > nodes[CollisionGridBvhBuild.OFF_MAX_X]
                    || nodes[CollisionGridBvhBuild.OFF_MIN_X] > qMaxX
                    || qMinY > nodes[CollisionGridBvhBuild.OFF_MAX_Y]
                    || nodes[CollisionGridBvhBuild.OFF_MIN_Y] > qMaxY) {
                return;
            }
        }

        final TraversalState state = acquireTraversalState();
        try {
            IntOpenHashSet seenIndices = null;
            if (snap != null && snap.tree != null && snap.leafEntityIndices != null) {
                if (snap.fastUniqueReadOnly && !hasOverflow) {
                    traverseFastUniqueIndicesAfter(
                            snap, threshold, qMinX, qMinY, qMaxX, qMaxY, state, outIndices);
                } else {
                    seenIndices = traverseGeneralIndicesAfter(
                            snap, threshold, qMinX, qMinY, qMaxX, qMaxY, state, outIndices, hasOverflow);
                }
            }
            if (hasOverflow) {
                final int startRaw = snap == null ? 0 : snap.builtRawCount;
                for (int i = startRaw; i < currentTotalRaw; i++) {
                    final int entityIdx = rawEntityIndices[i];
                    if (entityIdx <= threshold) {
                        continue;
                    }
                    if (rawEmpty != null && rawEmpty[i]) {
                        continue;
                    }
                    if (!rawEntryIntersects(i, qMinX, qMinY, qMaxX, qMaxY)) {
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
            return new Snapshot(null, null, null, null, null, null, null, total, true);
        }

        final int[] keys = new int[aliveCount];
        final int[] order = new int[aliveCount];
        final int[] aliveBounds = new int[aliveCount << 2];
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
                    if (rect[0] < minX) minX = rect[0];
                    if (rect[1] < minY) minY = rect[1];
                    if (rect[2] > maxX) maxX = rect[2];
                    if (rect[3] > maxY) maxY = rect[3];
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

        final int[] aliveToRaw;
        if (aliveCount == total) {
            aliveToRaw = null;
        } else {
            aliveToRaw = new int[aliveCount];
            int p = 0;
            for (int i = 0; i < total; i++) {
                if (!rawEmpty[i]) {
                    aliveToRaw[p++] = i;
                }
            }
        }

        CollisionGridBvhBuild.radixSortByMorton(keys, order, aliveCount, orKeys);

        final int[] leafBounds = new int[aliveCount << 2];
        final Object[] leafObjects = new Object[aliveCount];
        final byte[] leafFlags = new byte[aliveCount];
        final int[] leafEntityIndices = rawEntityIndices == null ? null : new int[aliveCount];
        final int[] leafToRaw = new int[aliveCount];
        final int[] rawToLeaf = new int[total];
        Arrays.fill(rawToLeaf, -1);

        final int tableCap = tableSizeFor(aliveCount);
        final int tableMask = tableCap - 1;
        final Object[] idTable = new Object[tableCap];
        final int[] idFirstPos = new int[tableCap];
        int firstNullPos = -1;
        boolean fastUnique = true;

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
            if (leafEntityIndices != null) {
                leafEntityIndices[i] = rawEntityIndices[rawIdx];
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

        final CollisionGridBvhBuild.CompactTree compactTree =
                CollisionGridBvhBuild.buildCompactFromOrderedBounds(leafBounds, leafToRaw, aliveCount);
        return new Snapshot(
                compactTree,
                leafBounds,
                leafObjects,
                leafFlags,
                leafEntityIndices,
                leafToRaw,
                rawToLeaf,
                total,
                fastUnique);
    }

    private static int traverseFastUniqueToScratch(final Snapshot snap,
                                                   final int qMinX,
                                                   final int qMinY,
                                                   final int qMaxX,
                                                   final int qMaxY,
                                                   final TraversalState state) {
        final int[] nodes = snap.tree.nodes;
        final int[] leafBounds = snap.leafBounds;
        final Object[] leafObjects = snap.leafObjects;
        int[] stack = state.stack;
        int sp = 0;
        int nodeOff = 0;
        int hitCount = 0;
        while (true) {
            final int count = nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT];
            if (count > 0) {
                final int start = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
                final int end = start + count;
                for (int i = start, b = start << 2; i < end; i++, b += 4) {
                    if (leafBounds[b] <= qMaxX && qMinX <= leafBounds[b + 2]
                            && leafBounds[b + 1] <= qMaxY && qMinY <= leafBounds[b + 3]) {
                        hitCount = state.appendScratch(hitCount, leafObjects[i]);
                    }
                }
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
                continue;
            }

            final int leftOff = nodeOff + CollisionGridBvhBuild.NODE_STRIDE;
            final int rightOff = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
            final boolean hitLeft = qMinX <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            final boolean hitRight = qMinX <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            if (hitLeft) {
                if (hitRight) {
                    if (sp >= stack.length) {
                        stack = Arrays.copyOf(stack, stack.length << 1);
                        state.stack = stack;
                    }
                    stack[sp++] = rightOff;
                }
                nodeOff = leftOff;
            } else if (hitRight) {
                nodeOff = rightOff;
            } else {
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
            }
        }
        return hitCount;
    }

    private DedupCollector traverseGeneralToScratch(final Snapshot snap,
                                                    final int qMinX,
                                                    final int qMinY,
                                                    final int qMaxX,
                                                    final int qMaxY,
                                                    final TraversalState state,
                                                    final boolean forceDedup) {
        final int[] nodes = snap.tree.nodes;
        if (qMinX > nodes[CollisionGridBvhBuild.OFF_MAX_X]
                || nodes[CollisionGridBvhBuild.OFF_MIN_X] > qMaxX
                || qMinY > nodes[CollisionGridBvhBuild.OFF_MAX_Y]
                || nodes[CollisionGridBvhBuild.OFF_MIN_Y] > qMaxY) {
            return new DedupCollector(0, null);
        }

        final int[] leafBounds = snap.leafBounds;
        final Object[] leafObjects = snap.leafObjects;
        final byte[] leafFlags = snap.leafFlags;
        final int[] leafToRaw = snap.leafToRaw;
        int[] stack = state.stack;
        int sp = 0;
        int nodeOff = 0;
        int hitCount = 0;
        ObjectOpenHashSet<Object> seen = null;
        while (true) {
            final int count = nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT];
            if (count > 0) {
                final int start = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
                final int end = start + count;
                for (int i = start, b = start << 2; i < end; i++, b += 4) {
                    final byte flag = leafFlags[i];
                    if ((flag & LEAF_FLAG_EMPTY) != 0) {
                        continue;
                    }
                    final boolean intersects;
                    if ((flag & LEAF_FLAG_MULTI_RECT) == 0) {
                        intersects = leafBounds[b] <= qMaxX && qMinX <= leafBounds[b + 2]
                                && leafBounds[b + 1] <= qMaxY && qMinY <= leafBounds[b + 3];
                    } else {
                        intersects = multiRectIntersects(rawMultiAvail[leafToRaw[i]], qMinX, qMinY, qMaxX, qMaxY);
                    }
                    if (!intersects) {
                        continue;
                    }
                    final Object obj = leafObjects[i];
                    if (!forceDedup && (flag & LEAF_FLAG_NEEDS_DEDUP) == 0) {
                        hitCount = state.appendScratch(hitCount, obj);
                    } else {
                        if (seen == null) {
                            seen = new ObjectOpenHashSet<>();
                        }
                        if (seen.add(obj)) {
                            hitCount = state.appendScratch(hitCount, obj);
                        }
                    }
                }
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
                continue;
            }

            final int leftOff = nodeOff + CollisionGridBvhBuild.NODE_STRIDE;
            final int rightOff = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
            final boolean hitLeft = qMinX <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            final boolean hitRight = qMinX <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            if (hitLeft) {
                if (hitRight) {
                    if (sp >= stack.length) {
                        stack = Arrays.copyOf(stack, stack.length << 1);
                        state.stack = stack;
                    }
                    stack[sp++] = rightOff;
                }
                nodeOff = leftOff;
            } else if (hitRight) {
                nodeOff = rightOff;
            } else {
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
            }
        }
        return new DedupCollector(hitCount, seen);
    }

    private static void traverseFastUniqueToList(final Snapshot snap,
                                                 final int qMinX,
                                                 final int qMinY,
                                                 final int qMaxX,
                                                 final int qMaxY,
                                                 final TraversalState state,
                                                 final ObjectArrayList<Object> out) {
        final int[] nodes = snap.tree.nodes;
        final int[] leafBounds = snap.leafBounds;
        final Object[] leafObjects = snap.leafObjects;
        int[] stack = state.stack;
        int sp = 0;
        int nodeOff = 0;
        while (true) {
            final int count = nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT];
            if (count > 0) {
                final int start = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
                final int end = start + count;
                for (int i = start, b = start << 2; i < end; i++, b += 4) {
                    if (leafBounds[b] <= qMaxX && qMinX <= leafBounds[b + 2]
                            && leafBounds[b + 1] <= qMaxY && qMinY <= leafBounds[b + 3]) {
                        out.add(leafObjects[i]);
                    }
                }
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
                continue;
            }

            final int leftOff = nodeOff + CollisionGridBvhBuild.NODE_STRIDE;
            final int rightOff = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
            final boolean hitLeft = qMinX <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            final boolean hitRight = qMinX <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            if (hitLeft) {
                if (hitRight) {
                    if (sp >= stack.length) {
                        stack = Arrays.copyOf(stack, stack.length << 1);
                        state.stack = stack;
                    }
                    stack[sp++] = rightOff;
                }
                nodeOff = leftOff;
            } else if (hitRight) {
                nodeOff = rightOff;
            } else {
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
            }
        }
    }

    private ObjectOpenHashSet<Object> traverseGeneralToList(final Snapshot snap,
                                                            final int qMinX,
                                                            final int qMinY,
                                                            final int qMaxX,
                                                            final int qMaxY,
                                                            final TraversalState state,
                                                            final ObjectArrayList<Object> out,
                                                            final boolean forceDedup) {
        final int[] nodes = snap.tree.nodes;
        if (qMinX > nodes[CollisionGridBvhBuild.OFF_MAX_X]
                || nodes[CollisionGridBvhBuild.OFF_MIN_X] > qMaxX
                || qMinY > nodes[CollisionGridBvhBuild.OFF_MAX_Y]
                || nodes[CollisionGridBvhBuild.OFF_MIN_Y] > qMaxY) {
            return null;
        }

        final int[] leafBounds = snap.leafBounds;
        final Object[] leafObjects = snap.leafObjects;
        final byte[] leafFlags = snap.leafFlags;
        final int[] leafToRaw = snap.leafToRaw;
        int[] stack = state.stack;
        int sp = 0;
        int nodeOff = 0;
        ObjectOpenHashSet<Object> seen = null;
        while (true) {
            final int count = nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT];
            if (count > 0) {
                final int start = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
                final int end = start + count;
                for (int i = start, b = start << 2; i < end; i++, b += 4) {
                    final byte flag = leafFlags[i];
                    if ((flag & LEAF_FLAG_EMPTY) != 0) {
                        continue;
                    }
                    final boolean intersects;
                    if ((flag & LEAF_FLAG_MULTI_RECT) == 0) {
                        intersects = leafBounds[b] <= qMaxX && qMinX <= leafBounds[b + 2]
                                && leafBounds[b + 1] <= qMaxY && qMinY <= leafBounds[b + 3];
                    } else {
                        intersects = multiRectIntersects(rawMultiAvail[leafToRaw[i]], qMinX, qMinY, qMaxX, qMaxY);
                    }
                    if (!intersects) {
                        continue;
                    }
                    final Object obj = leafObjects[i];
                    if (!forceDedup && (flag & LEAF_FLAG_NEEDS_DEDUP) == 0) {
                        out.add(obj);
                    } else {
                        if (seen == null) {
                            seen = new ObjectOpenHashSet<>();
                        }
                        if (seen.add(obj)) {
                            out.add(obj);
                        }
                    }
                }
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
                continue;
            }

            final int leftOff = nodeOff + CollisionGridBvhBuild.NODE_STRIDE;
            final int rightOff = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
            final boolean hitLeft = qMinX <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            final boolean hitRight = qMinX <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            if (hitLeft) {
                if (hitRight) {
                    if (sp >= stack.length) {
                        stack = Arrays.copyOf(stack, stack.length << 1);
                        state.stack = stack;
                    }
                    stack[sp++] = rightOff;
                }
                nodeOff = leftOff;
            } else if (hitRight) {
                nodeOff = rightOff;
            } else {
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
            }
        }
        return seen;
    }

    private static void traverseFastUniqueIndicesAfter(final Snapshot snap,
                                                       final int minExclusiveIndex,
                                                       final int qMinX,
                                                       final int qMinY,
                                                       final int qMaxX,
                                                       final int qMaxY,
                                                       final TraversalState state,
                                                       final IntArrayList outIndices) {
        final int[] nodes = snap.tree.nodes;
        final int[] leafBounds = snap.leafBounds;
        final int[] leafEntityIndices = snap.leafEntityIndices;
        int[] stack = state.stack;
        int sp = 0;
        int nodeOff = 0;
        while (true) {
            final int count = nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT];
            if (count > 0) {
                final int start = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
                final int end = start + count;
                for (int i = start, b = start << 2; i < end; i++, b += 4) {
                    final int entityIdx = leafEntityIndices[i];
                    if (entityIdx > minExclusiveIndex
                            && leafBounds[b] <= qMaxX && qMinX <= leafBounds[b + 2]
                            && leafBounds[b + 1] <= qMaxY && qMinY <= leafBounds[b + 3]) {
                        outIndices.add(entityIdx);
                    }
                }
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
                continue;
            }

            final int leftOff = nodeOff + CollisionGridBvhBuild.NODE_STRIDE;
            final int rightOff = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
            final boolean hitLeft = qMinX <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            final boolean hitRight = qMinX <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            if (hitLeft) {
                if (hitRight) {
                    if (sp >= stack.length) {
                        stack = Arrays.copyOf(stack, stack.length << 1);
                        state.stack = stack;
                    }
                    stack[sp++] = rightOff;
                }
                nodeOff = leftOff;
            } else if (hitRight) {
                nodeOff = rightOff;
            } else {
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
            }
        }
    }

    private IntOpenHashSet traverseGeneralIndicesAfter(final Snapshot snap,
                                                       final int minExclusiveIndex,
                                                       final int qMinX,
                                                       final int qMinY,
                                                       final int qMaxX,
                                                       final int qMaxY,
                                                       final TraversalState state,
                                                       final IntArrayList outIndices,
                                                       final boolean forceDedup) {
        final int[] nodes = snap.tree.nodes;
        if (qMinX > nodes[CollisionGridBvhBuild.OFF_MAX_X]
                || nodes[CollisionGridBvhBuild.OFF_MIN_X] > qMaxX
                || qMinY > nodes[CollisionGridBvhBuild.OFF_MAX_Y]
                || nodes[CollisionGridBvhBuild.OFF_MIN_Y] > qMaxY) {
            return null;
        }

        final int[] leafBounds = snap.leafBounds;
        final int[] leafEntityIndices = snap.leafEntityIndices;
        final byte[] leafFlags = snap.leafFlags;
        final int[] leafToRaw = snap.leafToRaw;
        int[] stack = state.stack;
        int sp = 0;
        int nodeOff = 0;
        IntOpenHashSet seen = null;
        while (true) {
            final int count = nodes[nodeOff + CollisionGridBvhBuild.OFF_COUNT];
            if (count > 0) {
                final int start = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
                final int end = start + count;
                for (int i = start, b = start << 2; i < end; i++, b += 4) {
                    final int entityIdx = leafEntityIndices[i];
                    if (entityIdx <= minExclusiveIndex) {
                        continue;
                    }
                    final byte flag = leafFlags[i];
                    if ((flag & LEAF_FLAG_EMPTY) != 0) {
                        continue;
                    }
                    final boolean intersects;
                    if ((flag & LEAF_FLAG_MULTI_RECT) == 0) {
                        intersects = leafBounds[b] <= qMaxX && qMinX <= leafBounds[b + 2]
                                && leafBounds[b + 1] <= qMaxY && qMinY <= leafBounds[b + 3];
                    } else {
                        intersects = multiRectIntersects(rawMultiAvail[leafToRaw[i]], qMinX, qMinY, qMaxX, qMaxY);
                    }
                    if (!intersects) {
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
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
                continue;
            }

            final int leftOff = nodeOff + CollisionGridBvhBuild.NODE_STRIDE;
            final int rightOff = nodes[nodeOff + CollisionGridBvhBuild.OFF_RIGHT];
            final boolean hitLeft = qMinX <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[leftOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[leftOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            final boolean hitRight = qMinX <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_X]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_X] <= qMaxX
                    && qMinY <= nodes[rightOff + CollisionGridBvhBuild.OFF_MAX_Y]
                    && nodes[rightOff + CollisionGridBvhBuild.OFF_MIN_Y] <= qMaxY;
            if (hitLeft) {
                if (hitRight) {
                    if (sp >= stack.length) {
                        stack = Arrays.copyOf(stack, stack.length << 1);
                        state.stack = stack;
                    }
                    stack[sp++] = rightOff;
                }
                nodeOff = leftOff;
            } else if (hitRight) {
                nodeOff = rightOff;
            } else {
                if (sp == 0) {
                    break;
                }
                nodeOff = stack[--sp];
            }
        }
        return seen;
    }

    private boolean rawEntryIntersects(final int rawIdx,
                                       final int qMinX,
                                       final int qMinY,
                                       final int qMaxX,
                                       final int qMaxY) {
        final List<int[]> multi = rawMultiAvail == null ? null : rawMultiAvail[rawIdx];
        if (multi == null) {
            final int b = rawIdx << 2;
            return rawBounds[b] <= qMaxX && qMinX <= rawBounds[b + 2]
                    && rawBounds[b + 1] <= qMaxY && qMinY <= rawBounds[b + 3];
        }
        return multiRectIntersects(multi, qMinX, qMinY, qMaxX, qMaxY);
    }

    private static boolean multiRectIntersects(final List<int[]> multi,
                                               final int qMinX,
                                               final int qMinY,
                                               final int qMaxX,
                                               final int qMaxY) {
        if (multi == null) {
            return false;
        }
        for (int i = 0, n = multi.size(); i < n; i++) {
            final int[] rect = multi.get(i);
            if (rect[0] <= qMaxX && qMinX <= rect[2] && rect[1] <= qMaxY && qMinY <= rect[3]) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private void growRawStorage(final int minCap) {
        int newCap = rawObjects.length << 1;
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

    private void ensureRemoveIndex() {
        if (removeIndex != null) {
            return;
        }
        removeIndex = new HashMap<>(Math.max(16, rawCount << 1));
        if (rawEmpty == null) {
            rawEmpty = new boolean[rawObjects.length];
        }
        for (int i = 0; i < rawCount; i++) {
            if (!rawEmpty[i]) {
                removeIndex.computeIfAbsent(rawObjects[i], k -> new IntArrayList(1)).add(i);
            }
        }
    }

    private void markRawEmpty(final int rawIdx) {
        rawEmpty[rawIdx] = true;
        if (rawMultiAvail != null) {
            rawMultiAvail[rawIdx] = null;
        }
        final Snapshot snap = snapshot;
        if (snap != null && snap.rawToLeaf != null && rawIdx < snap.rawToLeaf.length) {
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
        rawEmpty[rawIdx] = false;
        final Snapshot snap = snapshot;
        final int leafPos = (snap != null && snap.rawToLeaf != null && rawIdx < snap.rawToLeaf.length)
                ? snap.rawToLeaf[rawIdx] : -1;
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
            if (leafPos >= 0) {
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
        if (leafPos >= 0) {
            snap.fastUniqueReadOnly = false;
            snap.leafFlags[leafPos] = (byte) ((snap.leafFlags[leafPos] & ~LEAF_FLAG_EMPTY) | LEAF_FLAG_MULTI_RECT);
        }
    }

    private List<int[]> toRawRectList(final int rawIdx) {
        if (rawEmpty != null && rawEmpty[rawIdx]) {
            return Collections.emptyList();
        }
        if (rawMultiAvail != null && rawMultiAvail[rawIdx] != null) {
            return rawMultiAvail[rawIdx];
        }
        final int b = rawIdx << 2;
        final List<int[]> list = new ArrayList<>(1);
        list.add(new int[]{rawBounds[b], rawBounds[b + 1], rawBounds[b + 2], rawBounds[b + 3]});
        return list;
    }

    private static List<int[]> subtractSingleRect(final int minX, final int minY, final int maxX, final int maxY,
                                                  final int ix0, final int iy0, final int ix1, final int iy1) {
        final ArrayList<int[]> out = new ArrayList<>(4);
        if (minX < ix0) {
            out.add(new int[]{minX, minY, ix0 - 1, maxY});
        }
        if (ix1 < maxX) {
            out.add(new int[]{ix1 + 1, minY, maxX, maxY});
        }
        if (minY < iy0) {
            out.add(new int[]{ix0, minY, ix1, iy0 - 1});
        }
        if (iy1 < maxY) {
            out.add(new int[]{ix0, iy1 + 1, ix1, maxY});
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

    private static final class Snapshot {
        final CollisionGridBvhBuild.CompactTree tree;
        final int[]    leafBounds;
        final Object[] leafObjects;
        final byte[]   leafFlags;
        final int[]    leafEntityIndices;
        final int[]    leafToRaw;
        final int[]    rawToLeaf;
        final int      builtRawCount;
        volatile boolean fastUniqueReadOnly;

        Snapshot(final CollisionGridBvhBuild.CompactTree tree,
                 final int[] leafBounds,
                 final Object[] leafObjects,
                 final byte[] leafFlags,
                 final int[] leafEntityIndices,
                 final int[] leafToRaw,
                 final int[] rawToLeaf,
                 final int builtRawCount,
                 final boolean fastUniqueReadOnly) {
            this.tree = tree;
            this.leafBounds = leafBounds;
            this.leafObjects = leafObjects;
            this.leafFlags = leafFlags;
            this.leafEntityIndices = leafEntityIndices;
            this.leafToRaw = leafToRaw;
            this.rawToLeaf = rawToLeaf;
            this.builtRawCount = builtRawCount;
            this.fastUniqueReadOnly = fastUniqueReadOnly;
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
        int[]    stack   = new int[64];
        Object[] scratch = new Object[32];
        boolean  inUse;

        TraversalState() {
            this(true);
        }

        TraversalState(final boolean pooled) {
            this.pooled = pooled;
        }

        int appendScratch(final int index, final Object value) {
            if (index >= scratch.length) {
                scratch = Arrays.copyOf(scratch, scratch.length << 1);
            }
            scratch[index] = value;
            return index + 1;
        }
    }

    private static final class DedupCollector {
        final int                       count;
        final ObjectOpenHashSet<Object> seen;

        DedupCollector(final int count, final ObjectOpenHashSet<Object> seen) {
            this.count = count;
            this.seen = seen;
        }
    }

    private static final class SingleObjectIterator implements Iterator<Object> {
        private final Object  element;
        private       boolean consumed;

        SingleObjectIterator(final Object element) {
            this.element = element;
        }

        @Override
        public boolean hasNext() {
            return !consumed;
        }

        @Override
        public Object next() {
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

    private static final class SnapshotIterator implements Iterator<Object> {
        private final Object[] data;
        private final int      size;
        private       int      cursor;

        SnapshotIterator(final Object[] data, final int size) {
            this.data = data;
            this.size = size;
        }

        @Override
        public boolean hasNext() {
            return cursor < size;
        }

        @Override
        public Object next() {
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
}

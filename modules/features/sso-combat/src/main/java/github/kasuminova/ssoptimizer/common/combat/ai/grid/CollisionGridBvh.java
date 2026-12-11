package github.kasuminova.ssoptimizer.common.combat.ai.grid;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.apache.log4j.Logger;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;

/**
 * 懒构建的扁平 BVH，构建后的新增条目进入溢出区并在查询时补扫。
 * 移除操作按插入顺序消耗条目的可用区域，保留原版幽灵条目行为。
 */
public final class CollisionGridBvh {
    private static final Logger LOGGER = Logger.getLogger(CollisionGridBvh.class);

    private static final int QUERY_COLLECTION_INITIAL_CAPACITY = 16;
    private static final ThreadLocal<int[]> TRAVERSAL_STACK = new ThreadLocal<>();
    private static volatile PrimaryTraversalStack primaryTraversalStack;
    private static final ClassValue<Boolean> USES_OBJECT_EQUALITY_AND_HASH = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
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

    private final ArrayList<Entry> entries = new ArrayList<>();

    private final HashMap<Object, ArrayList<Entry>> entriesByObject = new HashMap<>();

    private CollisionGridBvhBuild.Tree tree;
    private Entry[]                    builtEntries;
    private int                        builtEntryCount;
    private volatile boolean           built;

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
        final ArrayList<Entry> registrations = entriesByObject.computeIfAbsent(object, key -> new ArrayList<>(1));
        final Entry entry = new Entry(object, minX, minY, maxX, maxY, registrations);
        entries.add(entry);
        registrations.add(entry);
    }

    public void removeObject(final Object object,
                             final float centerX,
                             final float centerY,
                             final float width,
                             final float height) {
        if (gridWidth <= 0 || gridHeight <= 0) {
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

        final List<Entry> candidates = entriesByObject.get(object);
        if (candidates == null) {
            return;
        }
        List<int[]> remainingList = null;
        final Iterator<Entry> it = candidates.iterator();
        while (it.hasNext()) {
            final Entry entry = it.next();
            if (entry.empty) {
                it.remove();
                entry.identityRegistrations = null;
                continue;
            }

            if (remainingList == null && entry.multiAvail == null) {
                if (entry.minX > rMaxX || rMinX > entry.maxX || entry.minY > rMaxY || rMinY > entry.maxY) {
                    continue;
                }
                final int ix0 = Math.max(entry.minX, rMinX);
                final int iy0 = Math.max(entry.minY, rMinY);
                final int ix1 = Math.min(entry.maxX, rMaxX);
                final int iy1 = Math.min(entry.maxY, rMaxY);

                // 完全覆盖条目且相等时零分配直接结束。
                if (ix0 == entry.minX && ix1 == entry.maxX && iy0 == entry.minY && iy1 == entry.maxY) {
                    entry.markEmpty();
                    it.remove();
                    entry.identityRegistrations = null;
                    if (ix0 == rMinX && ix1 == rMaxX && iy0 == rMinY && iy1 == rMaxY) {
                        break;
                    }
                    final List<int[]> remPieces = subtractSingleRect(rMinX, rMinY, rMaxX, rMaxY, ix0, iy0, ix1, iy1);
                    if (remPieces.isEmpty()) {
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

                final List<int[]> entryPieces = subtractSingleRect(
                        entry.minX, entry.minY, entry.maxX, entry.maxY, ix0, iy0, ix1, iy1);
                entry.setRects(entryPieces);
                if (entry.empty) {
                    it.remove();
                    entry.identityRegistrations = null;
                }
                if (ix0 == rMinX && ix1 == rMaxX && iy0 == rMinY && iy1 == rMaxY) {
                    break;
                }
                final List<int[]> remPieces = subtractSingleRect(rMinX, rMinY, rMaxX, rMaxY, ix0, iy0, ix1, iy1);
                if (remPieces.isEmpty()) {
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
            final List<int[]> entryRects = entry.toRectList();
            final List<int[]> hit = CollisionGridBvhBuild.intersectRects(entryRects, remainingList);
            if (hit.isEmpty()) {
                continue;
            }
            entry.setRects(CollisionGridBvhBuild.subtractRects(entryRects, hit));
            if (entry.empty) {
                it.remove();
                entry.identityRegistrations = null;
            }
            remainingList = CollisionGridBvhBuild.subtractRects(remainingList, hit);
            if (remainingList.isEmpty()) {
                break;
            }
        }
        if (candidates.isEmpty()) {
            entriesByObject.remove(object);
        }
    }

    public Iterator<Object> getCheckIterator(final float centerX,
                                             final float centerY,
                                             final float width,
                                             final float height) {
        if (gridWidth <= 0 || gridHeight <= 0 || entries.isEmpty()) {
            return new SnapshotIterator(null, 0);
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
            return new SnapshotIterator(null, 0);
        }

        if (!built) buildIfNeeded();

        final ObjectArrayList<Object> ordered = new ObjectArrayList<>(QUERY_COLLECTION_INITIAL_CAPACITY);
        ObjectOpenHashSet<Object> seen = tree == null ? null : traverse(qMinX, qMinY, qMaxX, qMaxY, ordered);
        final int totalEntries = entries.size();
        if (builtEntryCount < totalEntries) {
            for (int i = builtEntryCount; i < totalEntries; i++) {
                seen = collectIfVisible(entries.get(i), qMinX, qMinY, qMaxX, qMaxY, seen, ordered);
            }
        }

        return new SnapshotIterator(ordered.elements(), ordered.size());
    }

    private synchronized void buildIfNeeded() {
        if (!built) {
            buildTree();
            built = true;
        }
    }

    private void buildTree() {
        builtEntryCount = entries.size();

        final ArrayList<Entry> alive = new ArrayList<>(builtEntryCount);
        for (int i = 0; i < builtEntryCount; i++) {
            final Entry entry = entries.get(i);
            if (!entry.empty) {
                alive.add(entry);
            }
        }
        if (alive.isEmpty()) {
            tree = null;
            builtEntries = new Entry[0];
            return;
        }

        final int count = alive.size();
        final int[] minX = new int[count];
        final int[] minY = new int[count];
        final int[] maxX = new int[count];
        final int[] maxY = new int[count];
        builtEntries = alive.toArray(new Entry[0]);
        for (int i = 0; i < count; i++) {
            final Entry entry = builtEntries[i];
            final List<int[]> multi = entry.multiAvail;
            if (multi == null) {
                minX[i] = entry.minX;
                minY[i] = entry.minY;
                maxX[i] = entry.maxX;
                maxY[i] = entry.maxY;
            } else {
                // 叶子包围盒取可用矩形的并集，保证剪枝保守。
                int lo = Integer.MAX_VALUE;
                int to = Integer.MAX_VALUE;
                int hi = Integer.MIN_VALUE;
                int bo = Integer.MIN_VALUE;
                for (int j = 0, m = multi.size(); j < m; j++) {
                    final int[] rect = multi.get(j);
                    lo = Math.min(lo, rect[0]);
                    to = Math.min(to, rect[1]);
                    hi = Math.max(hi, rect[2]);
                    bo = Math.max(bo, rect[3]);
                }
                minX[i] = lo;
                minY[i] = to;
                maxX[i] = hi;
                maxY[i] = bo;
            }
        }
        tree = CollisionGridBvhBuild.build(minX, minY, maxX, maxY, count);
    }

    private static PrimaryTraversalStack bindPrimaryStack(final Thread current) {
        synchronized (CollisionGridBvh.class) {
            PrimaryTraversalStack primary = primaryTraversalStack;
            if (primary == null) {
                primary = new PrimaryTraversalStack(current);
                primaryTraversalStack = primary;
            }
            return primary;
        }
    }

    private ObjectOpenHashSet<Object> traverse(final int qMinX,
                                               final int qMinY,
                                               final int qMaxX,
                                               final int qMaxY,
                                               final ObjectArrayList<Object> ordered) {
        ObjectOpenHashSet<Object> seen = null;
        final CollisionGridBvhBuild.Tree t = tree;
        final Thread current = Thread.currentThread();
        PrimaryTraversalStack primary = primaryTraversalStack;
        if (primary == null) {
            primary = bindPrimaryStack(current);
        }
        final boolean usePrimary = primary.owner == current && !primary.inUse;
        int[] stack;
        if (usePrimary) {
            // 实体的 hashCode 或 equals 可能触发嵌套查询，活动栈必须独占。
            primary.inUse = true;
            stack = primary.stack;
        } else {
            stack = TRAVERSAL_STACK.get();
            if (stack == null) {
                stack = new int[64];
            } else {
                TRAVERSAL_STACK.set(null);
            }
        }
        try {
            int sp = 0;
            stack[sp++] = 0;
            while (sp > 0) {
                final int node = stack[--sp];
                if (qMinX > t.nMaxX[node] || t.nMinX[node] > qMaxX
                        || qMinY > t.nMaxY[node] || t.nMinY[node] > qMaxY) {
                    continue;
                }

                if (t.nLeft[node] < 0) {
                    final int start = t.nEntryStart[node];
                    final int end = start + t.nEntryCount[node];
                    for (int i = start; i < end; i++) {
                        seen = collectIfVisible(builtEntries[t.entryOrder[i]], qMinX, qMinY, qMaxX, qMaxY, seen, ordered);
                    }
                    continue;
                }

                if (sp + 2 > stack.length) {
                    stack = Arrays.copyOf(stack, stack.length * 2);
                }
                stack[sp++] = t.nLeft[node];
                stack[sp++] = t.nRight[node];
            }
            return seen;
        } finally {
            if (usePrimary) {
                primary.stack = stack;
                primary.inUse = false;
            } else {
                TRAVERSAL_STACK.set(stack);
            }
        }
    }

    private static ObjectOpenHashSet<Object> collectIfVisible(final Entry entry,
                                                              final int qMinX,
                                                              final int qMinY,
                                                              final int qMaxX,
                                                              final int qMaxY,
                                                              ObjectOpenHashSet<Object> seen,
                                                              final ObjectArrayList<Object> ordered) {
        if (entry.empty) {
            return seen;
        }
        final List<int[]> multi = entry.multiAvail;
        if (multi == null) {
            if (entry.minX > qMaxX || qMinX > entry.maxX || entry.minY > qMaxY || qMinY > entry.maxY) {
                return seen;
            }
            if (entry.identityRegistrations != null && entry.identityRegistrations.size() == 1) {
                ordered.add(entry.object);
            } else {
                if (seen == null) {
                    seen = new ObjectOpenHashSet<>();
                }
                if (seen.add(entry.object)) {
                    ordered.add(entry.object);
                }
            }
            return seen;
        }
        for (int i = 0, n = multi.size(); i < n; i++) {
            final int[] rect = multi.get(i);
            if (rect[0] > qMaxX || qMinX > rect[2] || rect[1] > qMaxY || qMinY > rect[3]) {
                continue;
            }
            if (entry.identityRegistrations != null && entry.identityRegistrations.size() == 1) {
                ordered.add(entry.object);
            } else {
                if (seen == null) {
                    seen = new ObjectOpenHashSet<>();
                }
                if (seen.add(entry.object)) {
                    ordered.add(entry.object);
                }
            }
            break;
        }
        return seen;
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

    private static final class PrimaryTraversalStack {
        final Thread owner;
        int[] stack = new int[64];
        boolean inUse;

        PrimaryTraversalStack(final Thread owner) {
            this.owner = owner;
        }
    }

    private static final class Entry {
        final Object object;
        ArrayList<Entry> identityRegistrations;
        int minX;
        int minY;
        int maxX;
        int maxY;
        boolean empty;
        List<int[]> multiAvail;

        Entry(final Object object,
              final int minX, final int minY, final int maxX, final int maxY,
              final ArrayList<Entry> registrations) {
            this.object = object;
            this.identityRegistrations = object == null || USES_OBJECT_EQUALITY_AND_HASH.get(object.getClass())
                    ? registrations : null;
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
        }

        void markEmpty() {
            empty = true;
            multiAvail = null;
        }

        void setRects(final List<int[]> rects) {
            if (rects.isEmpty()) {
                markEmpty();
            } else if (rects.size() == 1) {
                final int[] r = rects.get(0);
                minX = r[0];
                minY = r[1];
                maxX = r[2];
                maxY = r[3];
                empty = false;
                multiAvail = null;
            } else {
                empty = false;
                multiAvail = rects;
            }
        }

        List<int[]> toRectList() {
            if (empty) {
                return Collections.emptyList();
            }
            if (multiAvail != null) {
                return multiAvail;
            }
            final List<int[]> list = new ArrayList<>(1);
            list.add(new int[]{minX, minY, maxX, maxY});
            return list;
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
            return data[cursor++];
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException();
        }
    }
}

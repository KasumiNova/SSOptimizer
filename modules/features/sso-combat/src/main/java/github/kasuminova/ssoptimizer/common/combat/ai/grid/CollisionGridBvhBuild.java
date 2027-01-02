package github.kasuminova.ssoptimizer.common.combat.ai.grid;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class CollisionGridBvhBuild {

    static final int LEAF_CAPACITY = 4;
    static final int NODE_STRIDE   = 6;

    static final int OFF_MIN_X = 0;
    static final int OFF_MIN_Y = 1;
    static final int OFF_MAX_X = 2;
    static final int OFF_MAX_Y = 3;
    static final int OFF_RIGHT = 4;
    static final int OFF_COUNT = 5;

    private CollisionGridBvhBuild() {
    }

    /**
     * 将世界坐标矩形转换为网格内的闭区间，坐标向零截断并逐边界限制范围。
     * 空区间或完全越界时返回 {@code null}。
     */
    public static int @Nullable [] clampedCellRange(final int baseX,
                                                    final int baseY,
                                                    final int gridWidth,
                                                    final int gridHeight,
                                                    final float cellSize,
                                                    final float centerX,
                                                    final float centerY,
                                                    final float width,
                                                    final float height) {
        if (gridWidth <= 0 || gridHeight <= 0) {
            return null;
        }
        int minX = (int) (baseX + (centerX - width / 2.0f) / cellSize);
        int minY = (int) (baseY + (centerY - height / 2.0f) / cellSize);
        int maxX = (int) (baseX + (centerX + width / 2.0f) / cellSize);
        int maxY = (int) (baseY + (centerY + height / 2.0f) / cellSize);
        if (minX < 0) {
            minX = 0;
        }
        if (minY < 0) {
            minY = 0;
        }
        if (maxX >= gridWidth) {
            maxX = gridWidth - 1;
        }
        if (maxY >= gridHeight) {
            maxY = gridHeight - 1;
        }
        if (minX > maxX || minY > maxY) {
            return null;
        }
        return new int[] {minX, minY, maxX, maxY};
    }

    public static boolean rectsIntersect(final int[] a, final int[] b) {
        return a[0] <= b[2] && b[0] <= a[2] && a[1] <= b[3] && b[1] <= a[3];
    }

    public static List<int[]> intersectRects(final List<int[]> a, final List<int[]> b) {
        final List<int[]> result = new ArrayList<>();
        for (final int[] ra : a) {
            for (final int[] rb : b) {
                if (!rectsIntersect(ra, rb)) {
                    continue;
                }
                result.add(new int[] {
                        Math.max(ra[0], rb[0]),
                        Math.max(ra[1], rb[1]),
                        Math.min(ra[2], rb[2]),
                        Math.min(ra[3], rb[3])});
            }
        }
        return result;
    }

    public static List<int[]> subtractRects(final List<int[]> a, final List<int[]> b) {
        List<int[]> remaining = new ArrayList<>(a.size());
        for (final int[] rect : a) {
            remaining.add(new int[] {rect[0], rect[1], rect[2], rect[3]});
        }
        for (final int[] cutter : b) {
            final List<int[]> next = new ArrayList<>(remaining.size());
            for (final int[] rect : remaining) {
                subtractOne(rect, cutter, next);
            }
            remaining = next;
            if (remaining.isEmpty()) {
                break;
            }
        }
        return remaining;
    }

    private static void subtractOne(final int[] rect, final int[] cutter, final List<int[]> out) {
        if (!rectsIntersect(rect, cutter)) {
            out.add(rect);
            return;
        }
        final int ix0 = Math.max(rect[0], cutter[0]);
        final int iy0 = Math.max(rect[1], cutter[1]);
        final int ix1 = Math.min(rect[2], cutter[2]);
        final int iy1 = Math.min(rect[3], cutter[3]);
        if (rect[0] < ix0) {
            out.add(new int[] {rect[0], rect[1], ix0 - 1, rect[3]});
        }
        if (ix1 < rect[2]) {
            out.add(new int[] {ix1 + 1, rect[1], rect[2], rect[3]});
        }
        if (rect[1] < iy0) {
            out.add(new int[] {ix0, rect[1], ix1, iy0 - 1});
        }
        if (iy1 < rect[3]) {
            out.add(new int[] {ix0, iy1 + 1, ix1, rect[3]});
        }
    }

    /**
     * 使用各数组前 {@code count} 项构建紧凑扁平 BVH；无条目时返回 {@code null}。
     * 所有节点按 DFS 先序连续存放在单个 {@code int[]} 中，左子节点恒为 {@code nodeOff + 6}。
     */
    public static @Nullable CompactTree buildCompact(final int[] entryMinX,
                                                     final int[] entryMinY,
                                                     final int[] entryMaxX,
                                                     final int[] entryMaxY,
                                                     final int count) {
        if (count <= 0) {
            return null;
        }
        final int[] keys = new int[count];
        final int[] order = new int[count];
        int orKeys = 0;
        for (int i = 0; i < count; i++) {
            final int cx = (entryMinX[i] + entryMaxX[i]) >>> 1;
            final int cy = (entryMinY[i] + entryMaxY[i]) >>> 1;
            final int code = morton2D(cx, cy);
            keys[i] = code;
            order[i] = i;
            orKeys |= code;
        }
        radixSortByMorton(keys, order, count, orKeys);

        final int[] leafBounds = new int[count << 2];
        for (int i = 0; i < count; i++) {
            final int e = order[i];
            final int b = i << 2;
            leafBounds[b] = entryMinX[e];
            leafBounds[b + 1] = entryMinY[e];
            leafBounds[b + 2] = entryMaxX[e];
            leafBounds[b + 3] = entryMaxY[e];
        }
        return buildCompactFromOrderedBounds(leafBounds, order, count);
    }

    /**
     * 按传入 Morton 键对 {@code order} 做稳定基数排序（常规网格 16-bit Morton 码仅需 2 遍 8-bit 桶排序）。
     */
    static void radixSortByMorton(final int[] keys, final int[] order, final int count, final int orKeys) {
        if (count <= 16) {
            insertionSortUnsigned(keys, order, count);
            return;
        }
        radixSortByMorton(keys, order, count, orKeys, new int[count], new int[count], new int[256]);
    }

    static void radixSortByMorton(final int[] keys,
                                  final int[] order,
                                  final int count,
                                  final int orKeys,
                                  final int[] scratchKeys,
                                  final int[] scratchOrder,
                                  final int[] counts) {
        if (count <= 16) {
            insertionSortUnsigned(keys, order, count);
            return;
        }
        final int passes;
        if ((orKeys >>> 16) == 0) {
            passes = 2;
        } else if ((orKeys >>> 24) == 0) {
            passes = 3;
        } else {
            passes = 4;
        }
        int[] srcKeys = keys;
        int[] srcOrder = order;
        int[] dstKeys = scratchKeys;
        int[] dstOrder = scratchOrder;
        for (int pass = 0; pass < passes; pass++) {
            final int shift = pass << 3;
            Arrays.fill(counts, 0);
            for (int i = 0; i < count; i++) {
                counts[(srcKeys[i] >>> shift) & 0xFF]++;
            }
            int sum = 0;
            for (int b = 0; b < 256; b++) {
                final int c = counts[b];
                counts[b] = sum;
                sum += c;
            }
            for (int i = 0; i < count; i++) {
                final int k = srcKeys[i];
                final int pos = counts[(k >>> shift) & 0xFF]++;
                dstKeys[pos] = k;
                dstOrder[pos] = srcOrder[i];
            }
            final int[] tk = srcKeys;
            srcKeys = dstKeys;
            dstKeys = tk;
            final int[] to = srcOrder;
            srcOrder = dstOrder;
            dstOrder = to;
        }
        if (srcOrder != order) {
            System.arraycopy(srcOrder, 0, order, 0, count);
        }
    }

    private static void insertionSortUnsigned(final int[] keys, final int[] order, final int count) {
        for (int i = 1; i < count; i++) {
            final int k = keys[i];
            final int o = order[i];
            int j = i - 1;
            while (j >= 0 && Integer.compareUnsigned(keys[j], k) > 0) {
                keys[j + 1] = keys[j];
                order[j + 1] = order[j];
                j--;
            }
            keys[j + 1] = k;
            order[j + 1] = o;
        }
    }

    static @Nullable CompactTree buildCompactFromOrderedBounds(final int[] leafBounds,
                                                               final int[] entryOrder,
                                                               final int count) {
        if (count <= 0) {
            return null;
        }
        return buildCompactFromOrderedBounds(
                leafBounds, entryOrder, count,
                new int[count * NODE_STRIDE], new int[count], new int[count]);
    }

    static @Nullable CompactTree buildCompactFromOrderedBounds(final int[] leafBounds,
                                                               final int[] entryOrder,
                                                               final int count,
                                                               final int[] nodes,
                                                               final int[] parentOff,
                                                               final int[] leafNodeOff) {
        if (count <= 0) {
            return null;
        }
        final int nextOff = buildCompactNode(nodes, parentOff, leafNodeOff, leafBounds, 0, count, 0, -1);
        return new CompactTree(nextOff / NODE_STRIDE, nodes, parentOff, leafNodeOff, leafBounds, entryOrder);
    }

    private static int buildCompactNode(final int[] nodes,
                                        final int[] parentOff,
                                        final int[] leafNodeOff,
                                        final int[] leafBounds,
                                        final int lo,
                                        final int hi,
                                        final int off,
                                        final int parent) {
        parentOff[off / NODE_STRIDE] = parent;
        final int len = hi - lo;
        if (len <= LEAF_CAPACITY) {
            int minX = Integer.MAX_VALUE;
            int minY = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int maxY = Integer.MIN_VALUE;
            for (int i = lo, b = lo << 2; i < hi; i++, b += 4) {
                leafNodeOff[i] = off;
                final int x0 = leafBounds[b];
                final int y0 = leafBounds[b + 1];
                final int x1 = leafBounds[b + 2];
                final int y1 = leafBounds[b + 3];
                if (x0 < minX) {
                    minX = x0;
                }
                if (y0 < minY) {
                    minY = y0;
                }
                if (x1 > maxX) {
                    maxX = x1;
                }
                if (y1 > maxY) {
                    maxY = y1;
                }
            }
            nodes[off + OFF_MIN_X] = minX;
            nodes[off + OFF_MIN_Y] = minY;
            nodes[off + OFF_MAX_X] = maxX;
            nodes[off + OFF_MAX_Y] = maxY;
            nodes[off + OFF_RIGHT] = lo;
            nodes[off + OFF_COUNT] = len;
            return off + NODE_STRIDE;
        }

        final int mid = (lo + hi) >>> 1;
        final int leftOff = off + NODE_STRIDE;
        final int rightOff = buildCompactNode(nodes, parentOff, leafNodeOff, leafBounds, lo, mid, leftOff, off);
        final int nextOff = buildCompactNode(nodes, parentOff, leafNodeOff, leafBounds, mid, hi, rightOff, off);
        nodes[off + OFF_MIN_X] = Math.min(nodes[leftOff + OFF_MIN_X], nodes[rightOff + OFF_MIN_X]);
        nodes[off + OFF_MIN_Y] = Math.min(nodes[leftOff + OFF_MIN_Y], nodes[rightOff + OFF_MIN_Y]);
        nodes[off + OFF_MAX_X] = Math.max(nodes[leftOff + OFF_MAX_X], nodes[rightOff + OFF_MAX_X]);
        nodes[off + OFF_MAX_Y] = Math.max(nodes[leftOff + OFF_MAX_Y], nodes[rightOff + OFF_MAX_Y]);
        nodes[off + OFF_RIGHT] = rightOff;
        nodes[off + OFF_COUNT] = 0;
        return nextOff;
    }

    public static @Nullable Tree build(final int[] entryMinX,
                                       final int[] entryMinY,
                                       final int[] entryMaxX,
                                       final int[] entryMaxY,
                                       final int count) {
        final CompactTree compact = buildCompact(entryMinX, entryMinY, entryMaxX, entryMaxY, count);
        if (compact == null) {
            return null;
        }
        final int n = compact.nodeCount;
        final int[] nMinX = new int[n];
        final int[] nMinY = new int[n];
        final int[] nMaxX = new int[n];
        final int[] nMaxY = new int[n];
        final int[] nLeft = new int[n];
        final int[] nRight = new int[n];
        final int[] nEntryStart = new int[n];
        final int[] nEntryCount = new int[n];
        final int[] nodes = compact.nodes;
        for (int i = 0, off = 0; i < n; i++, off += NODE_STRIDE) {
            nMinX[i] = nodes[off + OFF_MIN_X];
            nMinY[i] = nodes[off + OFF_MIN_Y];
            nMaxX[i] = nodes[off + OFF_MAX_X];
            nMaxY[i] = nodes[off + OFF_MAX_Y];
            final int leafCount = nodes[off + OFF_COUNT];
            if (leafCount > 0) {
                nLeft[i] = -1;
                nRight[i] = -1;
                nEntryStart[i] = nodes[off + OFF_RIGHT];
                nEntryCount[i] = leafCount;
            } else {
                nLeft[i] = i + 1;
                nRight[i] = nodes[off + OFF_RIGHT] / NODE_STRIDE;
                nEntryStart[i] = 0;
                nEntryCount[i] = 0;
            }
        }
        return new Tree(n, nMinX, nMinY, nMaxX, nMaxY, nLeft, nRight, nEntryStart, nEntryCount, compact.entryOrder);
    }

    /**
     * 仅支持网格范围限制后的 16 位坐标。
     */
    static int morton2D(final int x, final int y) {
        return (part1By1(x) | (part1By1(y) << 1));
    }

    private static int part1By1(int v) {
        v &= 0x0000FFFF;
        v = (v | (v << 8)) & 0x00FF00FF;
        v = (v | (v << 4)) & 0x0F0F0F0F;
        v = (v | (v << 2)) & 0x33333333;
        v = (v | (v << 1)) & 0x55555555;
        return v;
    }

    /**
     * 单数组紧凑扁平树。每个节点占 6 个 {@code int}：
     * {@code [minX, minY, maxX, maxY, rightOffOrLeafStart, leafCount]}。
     * 内部节点 {@code leafCount == 0}，左子节点偏移为 {@code nodeOff + 6}，右子节点偏移为 {@code rightOffOrLeafStart}；
     * 叶子节点 {@code leafCount > 0}，对应连续叶子数组的 {@code [leafStart, leafStart + leafCount)}。
     */
    public static final class CompactTree {

        final int   nodeCount;
        final int[] nodes;
        final int[] parentOff;
        final int[] leafNodeOff;
        final int[] leafBounds;
        final int[] entryOrder;

        CompactTree(final int nodeCount,
                    final int[] nodes,
                    final int[] parentOff,
                    final int[] leafNodeOff,
                    final int[] leafBounds,
                    final int[] entryOrder) {
            this.nodeCount = nodeCount;
            this.nodes = nodes;
            this.parentOff = parentOff;
            this.leafNodeOff = leafNodeOff;
            this.leafBounds = leafBounds;
            this.entryOrder = entryOrder;
        }

        public int nodeCount() {
            return nodeCount;
        }

    }

    public static final class Tree {

        final int[] nMinX;
        final int[] nMinY;
        final int[] nMaxX;
        final int[] nMaxY;
        final int[] nLeft;
        final int[] nRight;
        final int[] nEntryStart;
        final int[] nEntryCount;
        final int[] entryOrder;
        final int   nodeCount;

        Tree(final int nodeCount,
             final int[] nMinX, final int[] nMinY, final int[] nMaxX, final int[] nMaxY,
             final int[] nLeft, final int[] nRight,
             final int[] nEntryStart, final int[] nEntryCount,
             final int[] entryOrder) {
            this.nodeCount = nodeCount;
            this.nMinX = nMinX;
            this.nMinY = nMinY;
            this.nMaxX = nMaxX;
            this.nMaxY = nMaxY;
            this.nLeft = nLeft;
            this.nRight = nRight;
            this.nEntryStart = nEntryStart;
            this.nEntryCount = nEntryCount;
            this.entryOrder = entryOrder;
        }

        public int nodeCount() {
            return nodeCount;
        }

    }

}

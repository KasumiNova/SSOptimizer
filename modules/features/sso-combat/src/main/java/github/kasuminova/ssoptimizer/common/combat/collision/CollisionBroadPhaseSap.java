package github.kasuminova.ssoptimizer.common.combat.collision;

import it.unimi.dsi.fastutil.ints.IntArrayList;

import java.util.Arrays;

/**
 * 基于精确浮点坐标的 1D Sweep-and-Prune 宽阶段索引，支持全对全有序候选对生成与光束射线 Slab 剪枝。
 * 实例级缓冲跨帧复用，常规战斗帧内不产生额外对象分配。仅限主线程单线程调用。
 */
public final class CollisionBroadPhaseSap {

    private static final int INITIAL_CAPACITY         = 256;
    private static final int INITIAL_EDGE_CAPACITY    = 1024;
    private static final int INSERTION_SORT_THRESHOLD = 32;

    private static final double SLAB_EPSILON = 1.0e-6;

    private float[] inMinX      = new float[INITIAL_CAPACITY];
    private float[] inMinY      = new float[INITIAL_CAPACITY];
    private float[] inMaxX      = new float[INITIAL_CAPACITY];
    private float[] inMaxY      = new float[INITIAL_CAPACITY];
    private int[]   inEntityIdx = new int[INITIAL_CAPACITY];

    private int[]       sortKeys   = new int[INITIAL_CAPACITY];
    private int[]       sortOrder  = new int[INITIAL_CAPACITY];
    private int[]       tmpKeys    = new int[INITIAL_CAPACITY];
    private int[]       tmpOrder   = new int[INITIAL_CAPACITY];
    private final int[] histograms = new int[256 * 4];

    private float[] sortedMinP      = new float[INITIAL_CAPACITY];
    private float[] sortedMaxP      = new float[INITIAL_CAPACITY];
    private float[] sortedMinS      = new float[INITIAL_CAPACITY];
    private float[] sortedMaxS      = new float[INITIAL_CAPACITY];
    private float[] prefixMaxP      = new float[INITIAL_CAPACITY];
    private int[]   sortedEntityIdx = new int[INITIAL_CAPACITY];

    private int[] pairHead     = new int[INITIAL_CAPACITY];
    private int[] pairNext     = new int[INITIAL_EDGE_CAPACITY];
    private int[] pairTarget   = new int[INITIAL_EDGE_CAPACITY];
    private int[] entityToSlot = new int[INITIAL_CAPACITY];
    private int   entityToSlotLimit;
    private int   pairHeadLimit;
    private int   pairCount;

    private int    count;
    private int    maxEntityIdx;
    private double sumX;
    private double sumX2;
    private double sumY;
    private double sumY2;

    private boolean useYAxis;
    private boolean built;

    public CollisionBroadPhaseSap() {
        Arrays.fill(this.entityToSlot, -1);
    }

    public void beginFrame(final int expectedCapacity) {
        if (expectedCapacity > inMinX.length) {
            growEntityStorage(expectedCapacity);
        }
        this.count = 0;
        this.maxEntityIdx = -1;
        this.sumX = 0.0;
        this.sumX2 = 0.0;
        this.sumY = 0.0;
        this.sumY2 = 0.0;
        this.pairCount = 0;
        this.pairHeadLimit = 0;
        if (this.entityToSlotLimit > 0) {
            Arrays.fill(this.entityToSlot, 0, this.entityToSlotLimit, -1);
            this.entityToSlotLimit = 0;
        }
        this.useYAxis = false;
        this.built = false;
    }

    public void clear() {
        this.count = 0;
        this.maxEntityIdx = -1;
        this.pairCount = 0;
        this.pairHeadLimit = 0;
        if (this.entityToSlotLimit > 0) {
            Arrays.fill(this.entityToSlot, 0, this.entityToSlotLimit, -1);
            this.entityToSlotLimit = 0;
        }
        this.built = false;
    }

    /**
     * 以精确浮点包围盒登记一个实体。若任一坐标非有限或区间倒置则忽略。
     */
    public void addEntityBounds(final int entityIndex,
                                final float minX,
                                final float minY,
                                final float maxX,
                                final float maxY) {
        if (entityIndex < 0
                || !Float.isFinite(minX) || !Float.isFinite(minY)
                || !Float.isFinite(maxX) || !Float.isFinite(maxY)
                || minX > maxX || minY > maxY) {
            return;
        }
        final int n = this.count;
        if (n >= inMinX.length) {
            growEntityStorage(n + 1);
        }
        inMinX[n] = minX;
        inMinY[n] = minY;
        inMaxX[n] = maxX;
        inMaxY[n] = maxY;
        inEntityIdx[n] = entityIndex;
        if (entityIndex >= entityToSlot.length) {
            final int oldLen = entityToSlot.length;
            final int newLen = Math.max(entityIndex + 1, oldLen << 1);
            entityToSlot = Arrays.copyOf(entityToSlot, newLen);
            Arrays.fill(entityToSlot, oldLen, newLen, -1);
        }
        entityToSlot[entityIndex] = n;
        if (entityIndex >= this.entityToSlotLimit) {
            this.entityToSlotLimit = entityIndex + 1;
        }
        if (entityIndex > this.maxEntityIdx) {
            this.maxEntityIdx = entityIndex;
        }

        final double cx = 0.5 * ((double) minX + (double) maxX);
        final double cy = 0.5 * ((double) minY + (double) maxY);
        this.sumX += cx;
        this.sumX2 += cx * cx;
        this.sumY += cy;
        this.sumY2 += cy * cy;
        this.count = n + 1;
    }

    /**
     * 登记实体基础圆及可选护盾圆的精确并集 AABB，屏蔽非有限坐标与负半径。
     */
    public void addEntityCircle(final int entityIndex,
                                final float x,
                                final float y,
                                final float radius,
                                final boolean hasShield,
                                final float shieldX,
                                final float shieldY,
                                final float shieldRadius) {
        if (entityIndex < 0 || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(radius)) {
            return;
        }
        final float r = radius > 0.0f ? radius : 0.0f;
        float minX = x - r;
        float minY = y - r;
        float maxX = x + r;
        float maxY = y + r;

        if (hasShield && Float.isFinite(shieldX) && Float.isFinite(shieldY) && Float.isFinite(shieldRadius)) {
            final float sr = shieldRadius > 0.0f ? shieldRadius : 0.0f;
            final float sMinX = shieldX - sr;
            final float sMinY = shieldY - sr;
            final float sMaxX = shieldX + sr;
            final float sMaxY = shieldY + sr;
            if (sMinX < minX) {
                minX = sMinX;
            }
            if (sMinY < minY) {
                minY = sMinY;
            }
            if (sMaxX > maxX) {
                maxX = sMaxX;
            }
            if (sMaxY > maxY) {
                maxY = sMaxY;
            }
        }

        addEntityBounds(entityIndex, minX, minY, maxX, maxY);
    }

    /**
     * 选择方差更大的轴作为主轴，完成有序数组与前缀最大值构建，并一次性扫出全部重叠对。
     */
    public void build() {
        final int n = this.count;
        this.pairCount = 0;
        if (n == 0) {
            this.pairHeadLimit = 0;
            this.built = true;
            return;
        }

        if (n == 1) {
            this.useYAxis = false;
            sortedMinP[0] = inMinX[0];
            sortedMaxP[0] = inMaxX[0];
            sortedMinS[0] = inMinY[0];
            sortedMaxS[0] = inMaxY[0];
            prefixMaxP[0] = inMaxX[0];
            sortedEntityIdx[0] = inEntityIdx[0];
            this.pairHeadLimit = 0;
            this.built = true;
            return;
        }

        final double invN = 1.0 / n;
        final double varX = this.sumX2 - this.sumX * this.sumX * invN;
        final double varY = this.sumY2 - this.sumY * this.sumY * invN;
        final boolean yAxis = varY > varX;
        this.useYAxis = yAxis;

        final float[] primaryMin = yAxis ? inMinY : inMinX;
        final float[] primaryMax = yAxis ? inMaxY : inMaxX;
        final float[] secondaryMin = yAxis ? inMinX : inMinY;
        final float[] secondaryMax = yAxis ? inMaxX : inMaxY;

        final int[] keys = this.sortKeys;
        final int[] order = this.sortOrder;
        for (int i = 0; i < n; i++) {
            keys[i] = floatToSortableInt(primaryMin[i]);
            order[i] = i;
        }
        sortByUnsignedKeys(keys, order, n);

        float runningMax = Float.NEGATIVE_INFINITY;
        for (int k = 0; k < n; k++) {
            final int src = order[k];
            final float pMax = primaryMax[src];
            sortedMinP[k] = primaryMin[src];
            sortedMaxP[k] = pMax;
            sortedMinS[k] = secondaryMin[src];
            sortedMaxS[k] = secondaryMax[src];
            sortedEntityIdx[k] = inEntityIdx[src];
            if (pMax > runningMax) {
                runningMax = pMax;
            }
            prefixMaxP[k] = runningMax;
        }

        final int headLimit = this.maxEntityIdx + 1;
        if (headLimit > pairHead.length) {
            pairHead = new int[Math.max(headLimit, pairHead.length << 1)];
        }
        Arrays.fill(pairHead, 0, headLimit, -1);
        this.pairHeadLimit = headLimit;

        sweepPairs(n);
        this.built = true;
    }

    private void sweepPairs(final int n) {
        final float[] sMinP = this.sortedMinP;
        final float[] sMaxP = this.sortedMaxP;
        final float[] sMinS = this.sortedMinS;
        final float[] sMaxS = this.sortedMaxS;
        final int[] sEntityIdx = this.sortedEntityIdx;

        for (int a = 0; a < n; a++) {
            final float aMaxP = sMaxP[a];
            final float aMinS = sMinS[a];
            final float aMaxS = sMaxS[a];
            final int idxA = sEntityIdx[a];
            for (int b = a + 1; b < n; b++) {
                if (sMinP[b] > aMaxP) {
                    break;
                }
                if (sMinS[b] <= aMaxS && sMaxS[b] >= aMinS) {
                    final int idxB = sEntityIdx[b];
                    if (idxA < idxB) {
                        addPairEdge(idxA, idxB);
                    } else if (idxB < idxA) {
                        addPairEdge(idxB, idxA);
                    }
                }
            }
        }
    }

    private void addPairEdge(final int u, final int v) {
        final int edge = this.pairCount;
        if (edge >= pairNext.length) {
            final int newCap = pairNext.length << 1;
            pairNext = Arrays.copyOf(pairNext, newCap);
            pairTarget = Arrays.copyOf(pairTarget, newCap);
        }
        pairTarget[edge] = v;
        pairNext[edge] = pairHead[u];
        pairHead[u] = edge;
        this.pairCount = edge + 1;
    }

    public int firstCandidateEdge(final int entityIndex) {
        if (!this.built || entityIndex < 0 || entityIndex >= this.pairHeadLimit) {
            return -1;
        }
        return pairHead[entityIndex];
    }

    public int candidateTarget(final int edge) {
        return pairTarget[edge];
    }

    public int nextCandidateEdge(final int edge) {
        return pairNext[edge];
    }

    public void collectCandidatesAfter(final int entityIndex, final IntArrayList outIndices) {
        outIndices.clear();
        for (int edge = firstCandidateEdge(entityIndex); edge >= 0; edge = pairNext[edge]) {
            outIndices.add(pairTarget[edge]);
        }
    }

    public boolean isCircleWithinRecordedBounds(final int entityIndex,
                                                final float x,
                                                final float y,
                                                final float radius,
                                                final boolean hasShield,
                                                final float shieldX,
                                                final float shieldY,
                                                final float shieldRadius) {
        if (!this.built || entityIndex < 0 || entityIndex >= this.entityToSlotLimit) {
            return false;
        }
        final int slot = this.entityToSlot[entityIndex];
        if (slot < 0) {
            return false;
        }
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(radius)) {
            return true;
        }
        final float r = radius > 0.0f ? radius : 0.0f;
        float minX = x - r;
        float minY = y - r;
        float maxX = x + r;
        float maxY = y + r;
        if (hasShield && Float.isFinite(shieldX) && Float.isFinite(shieldY) && Float.isFinite(shieldRadius)) {
            final float sr = shieldRadius > 0.0f ? shieldRadius : 0.0f;
            final float sMinX = shieldX - sr;
            final float sMinY = shieldY - sr;
            final float sMaxX = shieldX + sr;
            final float sMaxY = shieldY + sr;
            if (sMinX < minX) {
                minX = sMinX;
            }
            if (sMinY < minY) {
                minY = sMinY;
            }
            if (sMaxX > maxX) {
                maxX = sMaxX;
            }
            if (sMaxY > maxY) {
                maxY = sMaxY;
            }
        }
        return minX >= inMinX[slot] && minY >= inMinY[slot]
                && maxX <= inMaxX[slot] && maxY <= inMaxY[slot];
    }

    public void queryCircleCandidatesAfter(final int minExclusiveIndex,
                                           final float x,
                                           final float y,
                                           final float radius,
                                           final boolean hasShield,
                                           final float shieldX,
                                           final float shieldY,
                                           final float shieldRadius,
                                           final IntArrayList outIndices) {
        outIndices.clear();
        final int n = this.count;
        if (!this.built || n == 0 || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(radius)) {
            return;
        }
        final float r = radius > 0.0f ? radius : 0.0f;
        float minX = x - r;
        float minY = y - r;
        float maxX = x + r;
        float maxY = y + r;
        if (hasShield && Float.isFinite(shieldX) && Float.isFinite(shieldY) && Float.isFinite(shieldRadius)) {
            final float sr = shieldRadius > 0.0f ? shieldRadius : 0.0f;
            final float sMinX = shieldX - sr;
            final float sMinY = shieldY - sr;
            final float sMaxX = shieldX + sr;
            final float sMaxY = shieldY + sr;
            if (sMinX < minX) {
                minX = sMinX;
            }
            if (sMinY < minY) {
                minY = sMinY;
            }
            if (sMaxX > maxX) {
                maxX = sMaxX;
            }
            if (sMaxY > maxY) {
                maxY = sMaxY;
            }
        }
        final float qMinP = this.useYAxis ? minY : minX;
        final float qMaxP = this.useYAxis ? maxY : maxX;
        final float qMinS = this.useYAxis ? minX : minY;
        final float qMaxS = this.useYAxis ? maxX : maxY;

        final int lo = lowerBoundPrefixMax(qMinP, n);
        if (lo >= n) {
            return;
        }
        final int hi = upperBoundSortedMin(qMaxP, lo, n);
        if (hi < lo) {
            return;
        }
        final float[] sMaxP = this.sortedMaxP;
        final float[] sMinS = this.sortedMinS;
        final float[] sMaxS = this.sortedMaxS;
        final int[] sEntityIdx = this.sortedEntityIdx;
        for (int k = lo; k <= hi; k++) {
            final int targetIdx = sEntityIdx[k];
            if (targetIdx > minExclusiveIndex
                    && sMaxP[k] >= qMinP
                    && sMinS[k] <= qMaxS
                    && sMaxS[k] >= qMinS) {
                outIndices.add(targetIdx);
            }
        }
    }

    /**
     * 查询与光束线段相交的候选实体下标。
     * 当 {@code minReach > 0} 且线段长度短于 {@code minReach} 时，沿光束方向延伸至 {@code minReach}
     * 以覆盖近距护盾检测点，避免短光束漏判。
     */
    public void queryBeamCandidates(final float fromX,
                                    final float fromY,
                                    final float toX,
                                    final float toY,
                                    final float minReach,
                                    final IntArrayList outIndices) {
        outIndices.clear();
        final int n = this.count;
        if (!this.built || n == 0
                || !Float.isFinite(fromX) || !Float.isFinite(fromY)
                || !Float.isFinite(toX) || !Float.isFinite(toY)) {
            return;
        }

        float endX = toX;
        float endY = toY;
        if (minReach > 0.0f) {
            final float rdx = toX - fromX;
            final float rdy = toY - fromY;
            final float lenSq = rdx * rdx + rdy * rdy;
            if (lenSq > Float.MIN_VALUE && lenSq < minReach * minReach) {
                final float scale = minReach / (float) Math.sqrt(lenSq);
                endX = fromX + rdx * scale;
                endY = fromY + rdy * scale;
            }
        }

        final float p0;
        final float p1;
        final float s0;
        final float s1;
        if (this.useYAxis) {
            p0 = fromY;
            p1 = endY;
            s0 = fromX;
            s1 = endX;
        } else {
            p0 = fromX;
            p1 = endX;
            s0 = fromY;
            s1 = endY;
        }

        final float bMinP = p0 <= p1 ? p0 : p1;
        final float bMaxP = p0 <= p1 ? p1 : p0;
        final float bMinS = s0 <= s1 ? s0 : s1;
        final float bMaxS = s0 <= s1 ? s1 : s0;

        final int lo = lowerBoundPrefixMax(bMinP, n);
        if (lo >= n) {
            return;
        }
        final int hi = upperBoundSortedMin(bMaxP, lo, n);
        if (hi < lo) {
            return;
        }

        final float[] sMinP = this.sortedMinP;
        final float[] sMaxP = this.sortedMaxP;
        final float[] sMinS = this.sortedMinS;
        final float[] sMaxS = this.sortedMaxS;
        final int[] sEntityIdx = this.sortedEntityIdx;

        final double dp = (double) p1 - (double) p0;
        final double ds = (double) s1 - (double) s0;
        if (dp == 0.0 || ds == 0.0) {
            for (int k = lo; k <= hi; k++) {
                if (sMaxP[k] >= bMinP && sMinS[k] <= bMaxS && sMaxS[k] >= bMinS) {
                    outIndices.add(sEntityIdx[k]);
                }
            }
            return;
        }

        final double invDp = 1.0 / dp;
        final double invDs = 1.0 / ds;
        final double dp0 = p0;
        final double ds0 = s0;
        for (int k = lo; k <= hi; k++) {
            final float boxMaxP = sMaxP[k];
            if (boxMaxP < bMinP) {
                continue;
            }
            final float boxMinS = sMinS[k];
            final float boxMaxS = sMaxS[k];
            if (boxMinS > bMaxS || boxMaxS < bMinS) {
                continue;
            }

            final double tP0 = (sMinP[k] - dp0) * invDp;
            final double tP1 = (boxMaxP - dp0) * invDp;
            final double tPMin = tP0 <= tP1 ? tP0 : tP1;
            final double tPMax = tP0 <= tP1 ? tP1 : tP0;

            final double tS0 = (boxMinS - ds0) * invDs;
            final double tS1 = (boxMaxS - ds0) * invDs;
            final double tSMin = tS0 <= tS1 ? tS0 : tS1;
            final double tSMax = tS0 <= tS1 ? tS1 : tS0;

            final double tEnter = tPMin >= tSMin ? tPMin : tSMin;
            final double tExit = tPMax <= tSMax ? tPMax : tSMax;
            if (tEnter <= tExit + SLAB_EPSILON && tExit >= -SLAB_EPSILON && tEnter <= 1.0 + SLAB_EPSILON) {
                outIndices.add(sEntityIdx[k]);
            }
        }
    }

    private int lowerBoundPrefixMax(final float targetMinP, final int n) {
        final float[] pref = this.prefixMaxP;
        int lo = 0;
        int hi = n;
        while (lo < hi) {
            final int mid = (lo + hi) >>> 1;
            if (pref[mid] < targetMinP) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private int upperBoundSortedMin(final float targetMaxP, final int startLo, final int n) {
        final float[] mins = this.sortedMinP;
        int lo = startLo;
        int hi = n;
        while (lo < hi) {
            final int mid = (lo + hi) >>> 1;
            if (mins[mid] <= targetMaxP) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo - 1;
    }

    private void sortByUnsignedKeys(final int[] keys, final int[] order, final int n) {
        if (n <= INSERTION_SORT_THRESHOLD) {
            insertionSortUnsigned(keys, order, n);
            return;
        }

        final int[] hist = this.histograms;
        Arrays.fill(hist, 0);
        for (int i = 0; i < n; i++) {
            final int k = keys[i];
            hist[k & 0xFF]++;
            hist[256 + ((k >>> 8) & 0xFF)]++;
            hist[512 + ((k >>> 16) & 0xFF)]++;
            hist[768 + ((k >>> 24) & 0xFF)]++;
        }

        final int firstKey = keys[0];
        int[] srcKeys = keys;
        int[] srcOrder = order;
        int[] dstKeys = this.tmpKeys;
        int[] dstOrder = this.tmpOrder;

        for (int pass = 0; pass < 4; pass++) {
            final int base = pass << 8;
            final int shift = pass << 3;
            if (hist[base + ((firstKey >>> shift) & 0xFF)] == n) {
                continue;
            }
            int sum = 0;
            for (int b = 0; b < 256; b++) {
                final int c = hist[base + b];
                hist[base + b] = sum;
                sum += c;
            }
            for (int i = 0; i < n; i++) {
                final int k = srcKeys[i];
                final int pos = hist[base + ((k >>> shift) & 0xFF)]++;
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
            System.arraycopy(srcOrder, 0, order, 0, n);
        }
    }

    private static void insertionSortUnsigned(final int[] keys, final int[] order, final int n) {
        for (int i = 1; i < n; i++) {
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

    private static int floatToSortableInt(final float v) {
        final int bits = Float.floatToRawIntBits(v == 0.0f ? 0.0f : v);
        return bits ^ ((bits >> 31) | 0x80000000);
    }

    private void growEntityStorage(final int minCap) {
        int newCap = inMinX.length << 1;
        if (newCap < minCap) {
            newCap = minCap;
        }
        inMinX = Arrays.copyOf(inMinX, newCap);
        inMinY = Arrays.copyOf(inMinY, newCap);
        inMaxX = Arrays.copyOf(inMaxX, newCap);
        inMaxY = Arrays.copyOf(inMaxY, newCap);
        inEntityIdx = Arrays.copyOf(inEntityIdx, newCap);

        sortKeys = new int[newCap];
        sortOrder = new int[newCap];
        tmpKeys = new int[newCap];
        tmpOrder = new int[newCap];

        sortedMinP = new float[newCap];
        sortedMaxP = new float[newCap];
        sortedMinS = new float[newCap];
        sortedMaxS = new float[newCap];
        prefixMaxP = new float[newCap];
        sortedEntityIdx = new int[newCap];
    }

    boolean isUsingYAxis() {
        return this.useYAxis;
    }

    int entityCount() {
        return this.count;
    }

    int pairEdgeCount() {
        return this.pairCount;
    }

}

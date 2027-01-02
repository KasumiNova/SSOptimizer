package github.kasuminova.ssoptimizer.common.render.entity;

import java.util.Arrays;

/**
 * 战斗实体跨层强屏障规划状态机：
 * <ul>
 * <li>将连续图层中的条目按 {@link ModernEntityKind#STRONG_BARRIER} 切分为若干无强屏障区间；</li>
 * <li>区间内跳过 {@link ModernEntityKind#SKIP}，将相邻 {@link ModernEntityKind#PARALLEL_LIGHT}
 * 打包为连续微块、将相邻 {@link ModernEntityKind#SAFE_SERIAL} 合并为连续串行段，
 * 每个重实体、轻量微块和串行段均按原始出现顺序获得唯一逻辑输出槽位；</li>
 * <li>并行任务按预估耗时降序（LPT：重实体优先、轻量微块殿后）生成派发索引表，
 * 屏障结束后主线程严格按 {@code 0 .. slotCount - 1} 还原精确渲染顺序。</li>
 * </ul>
 */
public final class ModernEntityPlan {

    public static final byte SLOT_PARALLEL    = 1;
    public static final byte SLOT_SAFE_SERIAL = 2;

    public static final int DEFAULT_LIGHT_CHUNK_SIZE   = 32;
    public static final int DEFAULT_LIGHT_CHUNK_WEIGHT = 64;

    private final int lightChunkSize;
    private final int lightChunkMaxWeight;

    // 原始条目平坦表（当前累积区间内的全部参与实体，不含 SKIP 与 STRONG_BARRIER）。
    private int[] itemLayerOrdinals = new int[256];

    private Object[] items = new Object[256];
    private int      itemCount;

    // 逻辑输出槽位表（0 .. slotCount - 1 严格保持原始顺序）。
    private byte[] slotTypes     = new byte[128];
    private int[]  slotItemStart = new int[128];
    private int[]  slotItemCount = new int[128];
    private int[]  slotWeight    = new int[128];
    private int    slotCount;

    // 并行任务派发表（LPT 排序后的槽位下标，长度 = parallelTaskCount）。
    private int[] parallelSlots = new int[128];
    private int   parallelTaskCount;

    // 安全串行任务表（保持原始顺序的槽位下标，长度 = serialTaskCount）。
    private int[] serialSlots = new int[64];
    private int   serialTaskCount;

    // 当前是否正在累积相邻轻实体微块或连续安全串行段。
    private int openLightSlot  = -1;
    private int openLightLayer = -1;
    private int openSerialSlot = -1;
    private int totalParallelWeight;

    public ModernEntityPlan() {
        this(DEFAULT_LIGHT_CHUNK_SIZE, DEFAULT_LIGHT_CHUNK_WEIGHT);
    }

    public ModernEntityPlan(final int lightChunkSize) {
        this(lightChunkSize, Integer.MAX_VALUE);
    }

    public ModernEntityPlan(final int lightChunkSize, final int lightChunkMaxWeight) {
        if (lightChunkSize < 1) {
            throw new IllegalArgumentException("lightChunkSize 必须为正整数: " + lightChunkSize);
        }
        if (lightChunkMaxWeight < 1) {
            throw new IllegalArgumentException("lightChunkMaxWeight 必须为正整数: " + lightChunkMaxWeight);
        }
        this.lightChunkSize = lightChunkSize;
        this.lightChunkMaxWeight = lightChunkMaxWeight;
    }

    public void reset() {
        if (itemCount > 0) {
            Arrays.fill(items, 0, itemCount, null);
            itemCount = 0;
        }
        slotCount = 0;
        parallelTaskCount = 0;
        serialTaskCount = 0;
        openLightSlot = -1;
        openLightLayer = -1;
        openSerialSlot = -1;
        totalParallelWeight = 0;
    }

    public boolean isEmpty() {
        return slotCount == 0;
    }

    /**
     * 向当前区间追加一个已分类条目。
     * {@link ModernEntityKind#STRONG_BARRIER} 由调用方先执行并清空当前区间后再单独处理。
     */
    public void append(final int layerOrdinal,
                       final Object item,
                       final ModernEntityKind kind,
                       final int estimatedWeight) {
        if (kind == ModernEntityKind.SKIP) {
            return;
        }
        if (kind == ModernEntityKind.STRONG_BARRIER) {
            throw new IllegalArgumentException("STRONG_BARRIER 必须由调用方在区间边界单独执行");
        }
        final int itemIdx = appendItem(layerOrdinal, item);
        if (kind == ModernEntityKind.PARALLEL_LIGHT) {
            openSerialSlot = -1;
            final int w = Math.max(1, estimatedWeight);
            totalParallelWeight += w;
            if (openLightSlot >= 0
                    && openLightLayer == layerOrdinal
                    && slotItemCount[openLightSlot] < lightChunkSize
                    && slotWeight[openLightSlot] <= lightChunkMaxWeight - w) {
                slotItemCount[openLightSlot]++;
                slotWeight[openLightSlot] += w;
                return;
            }
            final int slotIdx = appendSlot(SLOT_PARALLEL, itemIdx, 1, w);
            appendParallelTask(slotIdx);
            openLightSlot = slotIdx;
            openLightLayer = layerOrdinal;
            return;
        }

        openLightSlot = -1;
        openLightLayer = -1;
        if (kind == ModernEntityKind.PARALLEL_HEAVY) {
            openSerialSlot = -1;
            final int w = Math.max(100, estimatedWeight);
            totalParallelWeight += w;
            final int slotIdx = appendSlot(SLOT_PARALLEL, itemIdx, 1, w);
            appendParallelTask(slotIdx);
            return;
        }
        if (openSerialSlot >= 0) {
            slotItemCount[openSerialSlot]++;
            return;
        }
        final int slotIdx = appendSlot(SLOT_SAFE_SERIAL, itemIdx, 1, 0);
        appendSerialTask(slotIdx);
        openSerialSlot = slotIdx;
    }

    /**
     * 结束当前区间收集并按预估权重降序对并行派发表做原地插入排序（稳定且无堆分配）。
     */
    public void finalizeInterval() {
        openLightSlot = -1;
        openLightLayer = -1;
        openSerialSlot = -1;
        for (int i = 1; i < parallelTaskCount; i++) {
            final int keySlot = parallelSlots[i];
            final int keyWeight = slotWeight[keySlot];
            int j = i - 1;
            while (j >= 0 && slotWeight[parallelSlots[j]] < keyWeight) {
                parallelSlots[j + 1] = parallelSlots[j];
                j--;
            }
            parallelSlots[j + 1] = keySlot;
        }
    }

    public int slotCount() {
        return slotCount;
    }

    public byte slotType(final int slotIndex) {
        return slotTypes[slotIndex];
    }

    public int slotItemStart(final int slotIndex) {
        return slotItemStart[slotIndex];
    }

    public int slotItemCount(final int slotIndex) {
        return slotItemCount[slotIndex];
    }

    public int parallelTaskCount() {
        return parallelTaskCount;
    }

    public int parallelSlotAt(final int taskIndex) {
        return parallelSlots[taskIndex];
    }

    public int serialTaskCount() {
        return serialTaskCount;
    }

    public int serialSlotAt(final int serialIndex) {
        return serialSlots[serialIndex];
    }

    public int totalParallelWeight() {
        return totalParallelWeight;
    }

    public Object itemAt(final int itemIndex) {
        return items[itemIndex];
    }

    public int itemLayerOrdinalAt(final int itemIndex) {
        return itemLayerOrdinals[itemIndex];
    }

    private int appendItem(final int layerOrdinal, final Object item) {
        final int idx = itemCount;
        if (idx == items.length) {
            final int next = items.length << 1;
            items = Arrays.copyOf(items, next);
            itemLayerOrdinals = Arrays.copyOf(itemLayerOrdinals, next);
        }
        items[idx] = item;
        itemLayerOrdinals[idx] = layerOrdinal;
        itemCount = idx + 1;
        return idx;
    }

    private int appendSlot(final byte type, final int start, final int count, final int weight) {
        final int idx = slotCount;
        if (idx == slotTypes.length) {
            final int next = slotTypes.length << 1;
            slotTypes = Arrays.copyOf(slotTypes, next);
            slotItemStart = Arrays.copyOf(slotItemStart, next);
            slotItemCount = Arrays.copyOf(slotItemCount, next);
            slotWeight = Arrays.copyOf(slotWeight, next);
        }
        slotTypes[idx] = type;
        slotItemStart[idx] = start;
        slotItemCount[idx] = count;
        slotWeight[idx] = weight;
        slotCount = idx + 1;
        return idx;
    }

    private void appendParallelTask(final int slotIdx) {
        final int idx = parallelTaskCount;
        if (idx == parallelSlots.length) {
            parallelSlots = Arrays.copyOf(parallelSlots, parallelSlots.length << 1);
        }
        parallelSlots[idx] = slotIdx;
        parallelTaskCount = idx + 1;
    }

    private void appendSerialTask(final int slotIdx) {
        final int idx = serialTaskCount;
        if (idx == serialSlots.length) {
            serialSlots = Arrays.copyOf(serialSlots, serialSlots.length << 1);
        }
        serialSlots[idx] = slotIdx;
        serialTaskCount = idx + 1;
    }

}

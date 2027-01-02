package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.combat.ai.AI;
import com.fs.starfarer.combat.ai.FighterWing;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * 仅限主线程使用的 AI 任务规划器。
 * 负责将单帧白名单任务按舰船复杂度降序（LPT）、战机按 {@link FighterWing} 聚合、
 * 制导导弹按固定批量聚合后拼装为连续任务数组，同时暂存延迟至屏障后串行执行的模组 AI。
 */
final class AiTaskBatchPlanner {

    static final int MISSILE_BATCH_SIZE = 32;

    private static final Runnable NOOP_TASK = () -> {};

    private final ArrayList<WeightedTask> shipTaskPool = new ArrayList<>(64);

    private int activeShipTasks;

    private final IdentityHashMap<FighterWing, FighterWingBatch> wingIndex = new IdentityHashMap<>(32);

    private final ArrayList<FighterWingBatch> wingBatchPool = new ArrayList<>(32);

    private int activeWingBatches;

    private final ArrayList<MissileAiBatch> missileBatchPool = new ArrayList<>(16);

    private int activeMissileBatches;

    private @Nullable MissileAiBatch currentMissileBatch;

    private @Nullable AI[]       deferredAis;
    private @Nullable Class<?>[] deferredProbeClasses;

    private float[] deferredAmounts = new float[32];
    private int     deferredCount;

    private Runnable[] dispatchBuffer = new Runnable[128];
    private int        dispatchCount;

    AiTaskBatchPlanner() {
        this.deferredAis = new @Nullable AI[32];
        this.deferredProbeClasses = new @Nullable Class<?>[32];
    }

    void addShipTask(final AI ai, final float amount, final int weight) {
        final WeightedTask task = borrowShipTask(activeShipTasks++);
        task.reset(ai, amount, weight);
    }

    void addFighterTask(final @Nullable FighterWing wing, final AI ai, final float amount) {
        if (wing == null) {
            addShipTask(ai, amount, 2);
            return;
        }
        FighterWingBatch batch = wingIndex.get(wing);
        if (batch == null) {
            batch = borrowWingBatch(activeWingBatches++);
            wingIndex.put(wing, batch);
        }
        batch.add(ai, amount);
    }

    void addMissileTask(final AI ai, final float amount) {
        MissileAiBatch batch = currentMissileBatch;
        if (batch == null || batch.isFull()) {
            batch = borrowMissileBatch(activeMissileBatches++);
            currentMissileBatch = batch;
        }
        batch.add(ai, amount);
    }

    void addDeferredSerial(final AI ai, final float amount) {
        addDeferredSerial(ai, amount, null);
    }

    void addDeferredSerial(final AI ai, final float amount, final @Nullable Class<?> probeClass) {
        if (deferredCount == deferredAis.length) {
            final int nextCap = deferredAis.length * 2;
            deferredAis = Arrays.copyOf(deferredAis, nextCap);
            deferredAmounts = Arrays.copyOf(deferredAmounts, nextCap);
            deferredProbeClasses = Arrays.copyOf(deferredProbeClasses, nextCap);
        }
        deferredAis[deferredCount] = ai;
        deferredAmounts[deferredCount] = amount;
        deferredProbeClasses[deferredCount] = probeClass;
        deferredCount++;
    }

    int prepareDispatchTasks() {
        final int total = activeShipTasks + activeWingBatches + activeMissileBatches;
        dispatchCount = total;
        if (total == 0) {
            return 0;
        }
        if (dispatchBuffer.length < total) {
            dispatchBuffer = new Runnable[Math.max(total, dispatchBuffer.length * 2)];
        }
        if (activeShipTasks > 1) {
            sortWeightedPrefixDescending(shipTaskPool, activeShipTasks);
        }
        int out = 0;
        // 重船优先（LPT），其后放战机联队批任务，最后放细粒度制导导弹批任务填缝。
        for (int i = 0; i < activeShipTasks; i++) {
            dispatchBuffer[out++] = shipTaskPool.get(i);
        }
        if (activeWingBatches > 1) {
            sortWeightedPrefixDescending(wingBatchPool, activeWingBatches);
        }
        for (int i = 0; i < activeWingBatches; i++) {
            dispatchBuffer[out++] = wingBatchPool.get(i);
        }
        for (int i = 0; i < activeMissileBatches; i++) {
            dispatchBuffer[out++] = missileBatchPool.get(i);
        }
        return total;
    }

    Runnable[] dispatchBuffer() {
        return dispatchBuffer;
    }

    int dispatchCount() {
        return dispatchCount;
    }

    void runDeferredSerial() {
        for (int i = 0; i < deferredCount; i++) {
            final AI ai = deferredAis[i];
            final float amount = deferredAmounts[i];
            final Class<?> probeClass = deferredProbeClasses[i];
            deferredAis[i] = null;
            deferredProbeClasses[i] = null;
            if (ai == null) {
                continue;
            }
            if (probeClass != null && ModAiParallelBridge.isProbing(probeClass)) {
                ModAiParallelBridge.runWithProbe(probeClass, ai, amount);
            } else {
                ai.advance(amount);
            }
        }
        deferredCount = 0;
    }

    void resetAll() {
        for (int i = 0; i < activeShipTasks; i++) {
            shipTaskPool.get(i).clear();
        }
        activeShipTasks = 0;

        for (int i = 0; i < activeWingBatches; i++) {
            wingBatchPool.get(i).clear();
        }
        activeWingBatches = 0;
        wingIndex.clear();

        for (int i = 0; i < activeMissileBatches; i++) {
            missileBatchPool.get(i).clear();
        }
        activeMissileBatches = 0;
        currentMissileBatch = null;

        for (int i = 0; i < dispatchCount; i++) {
            dispatchBuffer[i] = NOOP_TASK;
        }
        dispatchCount = 0;

        for (int i = 0; i < deferredCount; i++) {
            deferredAis[i] = null;
            deferredProbeClasses[i] = null;
        }
        deferredCount = 0;
    }

    /**
     * 按权重降序对前 {@code count} 个元素执行稳定插入排序或快排，避免产生子列表或装箱分配。
     */
    static <T extends WeightedItem> void sortWeightedPrefixDescending(final List<T> items, final int count) {
        if (count <= 1) {
            return;
        }
        if (count <= 32) {
            for (int i = 1; i < count; i++) {
                final T key = items.get(i);
                final int keyWeight = key.weight();
                int j = i - 1;
                while (j >= 0 && items.get(j).weight() < keyWeight) {
                    items.set(j + 1, items.get(j));
                    j--;
                }
                items.set(j + 1, key);
            }
            return;
        }
        items.subList(0, count).sort((a, b) -> Integer.compare(b.weight(), a.weight()));
    }

    /**
     * 按对象引用将元素分组并保持组内原始顺序，供测试与规划共用。
     */
    static <K, V> List<List<V>> groupByIdentityKey(final List<K> keys, final List<V> values) {
        final int n = Math.min(keys.size(), values.size());
        final IdentityHashMap<K, List<V>> map = new IdentityHashMap<>(n);
        final List<List<V>> groups = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            final K key = keys.get(i);
            final V value = values.get(i);
            if (key == null) {
                final List<V> single = new ArrayList<>(1);
                single.add(value);
                groups.add(single);
            } else {
                List<V> bucket = map.get(key);
                if (bucket == null) {
                    bucket = new ArrayList<>(4);
                    map.put(key, bucket);
                    groups.add(bucket);
                }
                bucket.add(value);
            }
        }
        return groups;
    }

    static int computeMissileBatchCount(final int missileCount) {
        if (missileCount <= 0) {
            return 0;
        }
        return (missileCount + MISSILE_BATCH_SIZE - 1) / MISSILE_BATCH_SIZE;
    }

    /**
     * 按重船 LPT 优先、战机联队按规模降序、导弹批任务排在末尾的顺序拼装执行队列。
     */
    static <T extends WeightedItem, W extends WeightedItem> List<Object> assembleDispatchOrder(
            final List<T> ships,
            final List<W> wings,
            final List<?> missileBatches) {
        final List<T> shipCopy = new ArrayList<>(ships);
        final List<W> wingCopy = new ArrayList<>(wings);
        sortWeightedPrefixDescending(shipCopy, shipCopy.size());
        sortWeightedPrefixDescending(wingCopy, wingCopy.size());
        final List<Object> out = new ArrayList<>(shipCopy.size() + wingCopy.size() + missileBatches.size());
        out.addAll(shipCopy);
        out.addAll(wingCopy);
        out.addAll(missileBatches);
        return out;
    }

    private WeightedTask borrowShipTask(final int index) {
        if (index < shipTaskPool.size()) {
            return shipTaskPool.get(index);
        }
        final WeightedTask created = new WeightedTask();
        shipTaskPool.add(created);
        return created;
    }

    private FighterWingBatch borrowWingBatch(final int index) {
        if (index < wingBatchPool.size()) {
            final FighterWingBatch reused = wingBatchPool.get(index);
            reused.clear();
            return reused;
        }
        final FighterWingBatch created = new FighterWingBatch();
        wingBatchPool.add(created);
        return created;
    }

    private MissileAiBatch borrowMissileBatch(final int index) {
        if (index < missileBatchPool.size()) {
            final MissileAiBatch reused = missileBatchPool.get(index);
            reused.clear();
            return reused;
        }
        final MissileAiBatch created = new MissileAiBatch();
        missileBatchPool.add(created);
        return created;
    }

    interface WeightedItem { int weight(); }

    private static final class WeightedTask implements Runnable, WeightedItem {

        private @Nullable AI ai;

        private float amount;
        private int   weight;

        void reset(final AI ai, final float amount, final int weight) {
            this.ai = ai;
            this.amount = amount;
            this.weight = weight;
        }

        void clear() {
            this.ai = null;
            this.amount = 0.0f;
            this.weight = 0;
        }

        @Override
        public int weight() {
            return weight;
        }

        @Override
        public void run() {
            final AI taskAi = this.ai;
            if (taskAi != null) {
                taskAi.advance(amount);
            }
        }

    }

    private static final class FighterWingBatch implements Runnable, WeightedItem {

        private @Nullable AI[] ais = new @Nullable AI[6];

        private float[] amounts = new float[6];
        private int     size;

        void add(final AI ai, final float amount) {
            if (size == ais.length) {
                final int nextCap = ais.length * 2;
                ais = Arrays.copyOf(ais, nextCap);
                amounts = Arrays.copyOf(amounts, nextCap);
            }
            ais[size] = ai;
            amounts[size] = amount;
            size++;
        }

        void clear() {
            for (int i = 0; i < size; i++) {
                ais[i] = null;
            }
            size = 0;
        }

        @Override
        public int weight() {
            return size;
        }

        @Override
        public void run() {
            for (int i = 0; i < size; i++) {
                final AI ai = ais[i];
                if (ai != null) {
                    ai.advance(amounts[i]);
                }
            }
        }

    }

    private static final class MissileAiBatch implements Runnable {

        private final @Nullable AI[] ais = new @Nullable AI[MISSILE_BATCH_SIZE];

        private final float[] amounts = new float[MISSILE_BATCH_SIZE];
        private int           size;

        boolean isFull() {
            return size >= MISSILE_BATCH_SIZE;
        }

        void add(final AI ai, final float amount) {
            ais[size] = ai;
            amounts[size] = amount;
            size++;
        }

        void clear() {
            for (int i = 0; i < size; i++) {
                ais[i] = null;
            }
            size = 0;
        }

        @Override
        public void run() {
            for (int i = 0; i < size; i++) {
                final AI ai = ais[i];
                if (ai != null) {
                    ai.advance(amounts[i]);
                }
            }
        }

    }

}

package github.kasuminova.ssoptimizer.common.combat;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class LayeredRendererIndexTest {

    private enum TestLayer {
        UNDER,
        HULL,
        ABOVE,
        FX,
        UI
    }

    @Test
    void addRemoveAndClearLayerMaintainOrderAndReverseIndex() {
        final LayeredRendererIndex<TestLayer, String> index = new LayeredRendererIndex<>(TestLayer.class);
        final Map<TestLayer, List<String>> layers = new HashMap<>();

        index.add("s1", EnumSet.of(TestLayer.HULL, TestLayer.FX), layers);
        index.add("s2", EnumSet.of(TestLayer.HULL), layers);
        // 重复添加已存在层必须幂等且不改变顺序，新层追加到尾部。
        index.add("s1", EnumSet.of(TestLayer.HULL, TestLayer.ABOVE), layers);

        assertEquals(List.of("s1", "s2"), layers.get(TestLayer.HULL));
        assertEquals(List.of("s1"), layers.get(TestLayer.FX));
        assertEquals(List.of("s1"), layers.get(TestLayer.ABOVE));
        assertEquals(2, index.indexedItemCount());

        // 清空单层仅移除该层登记，保留其他层与反向索引。
        index.clearLayer(TestLayer.HULL, layers);
        assertEquals(List.of(), layers.get(TestLayer.HULL));
        assertEquals(1, index.indexedItemCount());

        // 此时 s2 已完全移除，s1 仍在 FX 与 ABOVE。
        index.remove("s1", layers);
        assertEquals(List.of(), layers.get(TestLayer.FX));
        assertEquals(List.of(), layers.get(TestLayer.ABOVE));
        assertEquals(0, index.indexedItemCount());
    }

    @Test
    void batchRemoveFlushAndReAddMatchImmediateSemantics() {
        final LayeredRendererIndex<TestLayer, String> index = new LayeredRendererIndex<>(TestLayer.class);
        final Map<TestLayer, List<String>> layers = new HashMap<>();

        index.add("a", EnumSet.of(TestLayer.HULL, TestLayer.FX), layers);
        index.add("b", EnumSet.of(TestLayer.HULL), layers);
        index.add("c", EnumSet.of(TestLayer.HULL, TestLayer.FX), layers);

        index.beginBatchRemove();
        index.beginBatchRemove();
        index.remove("a", layers);
        index.remove("c", layers);

        // 读取单层触发该层即时压缩，另一层待批末压缩。
        index.flushLayerIfDirty(TestLayer.HULL, layers);
        assertEquals(List.of("b"), layers.get(TestLayer.HULL));
        final List<String> fxLayer = layers.get(TestLayer.FX);
        assertNotNull(fxLayer);
        assertEquals(2, fxLayer.size());

        // 批内重加已删除元素，先压缩旧层再追加。
        index.add("a", EnumSet.of(TestLayer.HULL, TestLayer.FX), layers);
        assertEquals(List.of("b", "a"), layers.get(TestLayer.HULL));
        assertEquals(List.of("a"), layers.get(TestLayer.FX));

        index.endBatchRemove(layers);
        index.endBatchRemove(layers);

        assertEquals(List.of("b", "a"), layers.get(TestLayer.HULL));
        assertEquals(List.of("a"), layers.get(TestLayer.FX));
    }

    @Test
    void backfillFromExistingLayersSupportsSubsequentAddAndRemove() {
        final Map<TestLayer, List<String>> layers = new HashMap<>();
        layers.put(TestLayer.HULL, new ArrayList<>(List.of("pre1", "pre2")));
        layers.put(TestLayer.FX, new ArrayList<>(List.of("pre1")));

        final LayeredRendererIndex<TestLayer, String> index = new LayeredRendererIndex<>(TestLayer.class);
        index.backfillFromLayers(layers);
        assertEquals(2, index.indexedItemCount());

        // 重复添加既有元素保持幂等，新增层正常追加。
        index.add("pre1", EnumSet.of(TestLayer.HULL, TestLayer.ABOVE), layers);
        assertEquals(List.of("pre1", "pre2"), layers.get(TestLayer.HULL));
        assertEquals(List.of("pre1"), layers.get(TestLayer.ABOVE));

        // 移除回填元素能准确覆盖其原有与新增的全部层。
        index.remove("pre1", layers);
        assertEquals(List.of("pre2"), layers.get(TestLayer.HULL));
        assertEquals(List.of(), layers.get(TestLayer.FX));
        assertEquals(List.of(), layers.get(TestLayer.ABOVE));
        assertEquals(1, index.indexedItemCount());
    }

    @Test
    void randomizedOperationsMatchNaiveReference() {
        final Random rng = new Random(2026121102L);
        final Map<TestLayer, List<String>> refLayers = new EnumMap<>(TestLayer.class);
        final Map<TestLayer, List<String>> actualLayers = new HashMap<>();
        final LayeredRendererIndex<TestLayer, String> index = new LayeredRendererIndex<>(TestLayer.class);
        final TestLayer[] allLayers = TestLayer.values();

        int openBatchDepth = 0;
        for (int step = 0; step < 2500; step++) {
            final int op = rng.nextInt(10);
            final String item = "r" + rng.nextInt(30);
            switch (op) {
                case 0, 1, 2 -> {
                    final EnumSet<TestLayer> set = randomLayerSet(rng, allLayers);
                    naiveAdd(refLayers, item, set);
                    index.add(item, set, actualLayers);
                }
                case 3, 4, 5 -> {
                    naiveRemove(refLayers, item);
                    index.remove(item, actualLayers);
                }
                case 6 -> {
                    final TestLayer layer = allLayers[rng.nextInt(allLayers.length)];
                    refLayers.computeIfAbsent(layer, k -> new ArrayList<>()).clear();
                    index.clearLayer(layer, actualLayers);
                }
                case 7 -> {
                    if (rng.nextBoolean()) {
                        index.beginBatchRemove();
                        openBatchDepth++;
                    } else if (openBatchDepth > 0) {
                        index.endBatchRemove(actualLayers);
                        openBatchDepth--;
                    }
                }
                case 8 -> {
                    final TestLayer layer = allLayers[rng.nextInt(allLayers.length)];
                    index.flushLayerIfDirty(layer, actualLayers);
                    assertEquals(
                            refLayers.getOrDefault(layer, List.of()),
                            actualLayers.getOrDefault(layer, List.of()),
                            "step=" + step + " layer=" + layer);
                }
                default -> {
                    if (rng.nextInt(30) == 0) {
                        for (final List<String> list : refLayers.values()) {
                            list.clear();
                        }
                        index.clearAll(actualLayers);
                    }
                }
            }
        }
        while (openBatchDepth > 0) {
            index.endBatchRemove(actualLayers);
            openBatchDepth--;
        }
        for (final TestLayer layer : allLayers) {
            assertEquals(
                    refLayers.getOrDefault(layer, List.of()),
                    actualLayers.getOrDefault(layer, List.of()),
                    "final layer=" + layer);
        }
    }

    @Test
    void foreignThreadFlushLayerIfDirtyDoesNotMutateOrThrowCmeDuringBatch() throws InterruptedException {
        final LayeredRendererIndex<TestLayer, String> index = new LayeredRendererIndex<>(TestLayer.class);
        final Map<TestLayer, List<String>> layers = new EnumMap<>(TestLayer.class);
        for (final TestLayer layer : TestLayer.values()) {
            layers.put(layer, new ArrayList<>());
        }
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicReference<Throwable> readerError = new AtomicReference<>();

        final Thread reader = new Thread(() -> {
            try {
                while (running.get()) {
                    for (final TestLayer layer : TestLayer.values()) {
                        index.flushLayerIfDirty(layer, layers);
                    }
                    index.compactDirtyLayers(layers);
                }
            } catch (Throwable t) {
                readerError.set(t);
            }
        }, "layered-renderer-foreign-reader");
        reader.start();

        try {
            final EnumSet<TestLayer> all = EnumSet.allOf(TestLayer.class);
            for (int round = 0; round < 300; round++) {
                index.clearAll(layers);
                for (int i = 0; i < 30; i++) {
                    index.add("r-" + round + "-" + i, all, layers);
                }
                index.beginBatchRemove();
                for (int i = 0; i < 30; i += 2) {
                    index.remove("r-" + round + "-" + i, layers);
                }
                index.endBatchRemove(layers);
                for (final TestLayer layer : TestLayer.values()) {
                    final List<String> layerItems = layers.get(layer);
                    assertNotNull(layerItems);
                    assertEquals(15, layerItems.size());
                }
            }
        } finally {
            running.set(false);
            reader.join(5000);
        }
        assertNull(readerError.get(), "后台线程不应触发异常");
    }

    private static EnumSet<TestLayer> randomLayerSet(final Random rng, final TestLayer[] allLayers) {
        final EnumSet<TestLayer> set = EnumSet.noneOf(TestLayer.class);
        for (final TestLayer layer : allLayers) {
            if (rng.nextInt(3) == 0) {
                set.add(layer);
            }
        }
        return set;
    }

    private static void naiveAdd(final Map<TestLayer, List<String>> layers,
                                 final String item,
                                 final EnumSet<TestLayer> active) {
        for (final TestLayer layer : active) {
            final List<String> list = layers.computeIfAbsent(layer, k -> new ArrayList<>());
            if (!list.contains(item)) {
                list.add(item);
            }
        }
    }

    private static void naiveRemove(final Map<TestLayer, List<String>> layers, final String item) {
        for (final List<String> list : layers.values()) {
            list.remove(item);
        }
    }

}

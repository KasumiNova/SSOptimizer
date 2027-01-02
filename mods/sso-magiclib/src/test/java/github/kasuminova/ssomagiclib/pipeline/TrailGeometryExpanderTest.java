package github.kasuminova.ssomagiclib.pipeline;

import github.kasuminova.ssoptimizer.api.concurrent.FrameRangeScheduler;
import github.kasuminova.ssoptimizer.api.concurrent.IntRangeConsumer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TrailGeometryExpanderTest {

    @Test
    void expandsForwardRibbonWithExactNormalsUvAndEndpointAlpha() {
        TrailFrameData data = new TrailFrameData();
        data.reset(-1000.0f, -1000.0f, 2000.0f, 2000.0f, true);

        // 4 个段沿 +X 排列，间距 20，宽度 10 (half=5)，angle=0 (cos=1, sin=0)
        // angle - 90 = (x, y - 5), angle + 90 = (x, y + 5)
        int start = data.reserveParts(4);
        for (int i = 0; i < 4; i++) {
            data.setPart(start + i, i * 20.0f, 10.0f, 5.0f, 1.0f, 0.0f, 0xFF8040, 1.0f, 40.0f);
        }
        data.addTrail(start, 4, 770, 771, 7, 0.25f, 0.1f, true);

        TrailBatchPlanner planner = new TrailBatchPlanner();
        planner.plan(data, 16);
        TrailGeometryExpander.expandAll(data, null);

        assertEquals(3, data.orderedWrittenQuads(0));
        int[] words = data.vertexWordsArray();

        // Quad 0: part 0 (x=0, alphaFactor=0.0) -> part 1 (x=20, alphaFactor=0.5)
        // vA = 0.1 + 0.25 = 0.35, vB = (0.1 + 20/40) + 0.25 = 0.85
        assertVertex(words, 0, 0.0f, 5.0f, 0.0f, 0.35f, TrailPartMath.packRgba(0xFF8040, 0), 0);
        assertVertex(words, 1, 0.0f, 15.0f, 1.0f, 0.35f, TrailPartMath.packRgba(0xFF8040, 0), 0);
        assertVertex(words, 2, 20.0f, 15.0f, 1.0f, 0.85f, TrailPartMath.packRgba(0xFF8040, 127), 0);
        assertVertex(words, 3, 20.0f, 5.0f, 0.0f, 0.85f, TrailPartMath.packRgba(0xFF8040, 127), 0);

        // Quad 1: part 1 (alpha=0.5) -> part 2 (alpha=0.5), vA=0.85, vB=1.35
        assertVertex(words, 4, 20.0f, 5.0f, 0.0f, 0.85f, TrailPartMath.packRgba(0xFF8040, 127), 0);
        assertVertex(words, 6, 40.0f, 15.0f, 1.0f, 1.35f, TrailPartMath.packRgba(0xFF8040, 127), 0);

        // Quad 2: part 2 (alpha=0.5) -> part 3 (alpha=0.0), vA=1.35, vB=1.85
        assertVertex(words, 10, 60.0f, 15.0f, 1.0f, 1.85f, TrailPartMath.packRgba(0xFF8040, 0), 0);
    }

    @Test
    void expandsBackwardRibbonWithExactNormalsUvAndEndpointAlpha() {
        TrailFrameData data = new TrailFrameData();
        data.reset(-1000.0f, -1000.0f, 2000.0f, 2000.0f, true);

        // 4 个段沿 +Y 排列，间距 20，宽度 10 (half=5)，angle=90 (cos=0, sin=1)
        // angle - 90 = (x + 5, y), angle + 90 = (x - 5, y)
        int start = data.reserveParts(4);
        for (int i = 0; i < 4; i++) {
            data.setPart(start + i, 10.0f, i * 20.0f, 5.0f, 0.0f, 1.0f, 0x4080FF, 1.0f, 40.0f);
        }
        data.addTrail(start, 4, 770, 1, 9, 0.5f, 0.2f, false);

        TrailBatchPlanner planner = new TrailBatchPlanner();
        planner.plan(data, 16);
        TrailGeometryExpander.expandAll(data, null);

        assertEquals(3, data.orderedWrittenQuads(0));
        int[] words = data.vertexWordsArray();

        // Quad 0: part 3 (y=60, alphaFactor=0.0) -> part 2 (y=40, alphaFactor=0.5)
        // vA = 0.2 + 0.5 = 0.7, vB = (0.2 + 20/40) + 0.5 = 1.2
        assertVertex(words, 0, 15.0f, 60.0f, 0.0f, 0.7f, TrailPartMath.packRgba(0x4080FF, 0), 0);
        assertVertex(words, 1, 5.0f, 60.0f, 1.0f, 0.7f, TrailPartMath.packRgba(0x4080FF, 0), 0);
        assertVertex(words, 2, 5.0f, 40.0f, 1.0f, 1.2f, TrailPartMath.packRgba(0x4080FF, 127), 0);
        assertVertex(words, 3, 15.0f, 40.0f, 0.0f, 1.2f, TrailPartMath.packRgba(0x4080FF, 127), 0);

        // Quad 2: part 1 (y=20, alphaFactor=0.5) -> part 0 (y=0, alphaFactor=0.0), vA=1.7, vB=2.2
        assertVertex(words, 8, 15.0f, 20.0f, 0.0f, 1.7f, TrailPartMath.packRgba(0x4080FF, 127), 0);
        assertVertex(words, 10, 5.0f, 0.0f, 1.0f, 2.2f, TrailPartMath.packRgba(0x4080FF, 0), 0);
    }

    @Test
    void negativeTextureLoopLengthAndSegmentCullingAdvanceUvConsistently() {
        TrailFrameData data = new TrailFrameData();
        data.reset(70.0f, -50.0f, 50.0f, 100.0f, false);

        int start = data.reserveParts(4);
        data.setPart(start, 0.0f, 0.0f, 4.0f, 1.0f, 0.0f, 0x00FF00, 1.0f, -1.0f);
        data.setPart(start + 1, 20.0f, 0.0f, 4.0f, 1.0f, 0.0f, 0x00FF00, 1.0f, -1.0f);
        data.setPart(start + 2, 40.0f, 0.0f, 4.0f, 1.0f, 0.0f, 0x00FF00, 1.0f, -1.0f);
        data.setPart(start + 3, 200.0f, 0.0f, 4.0f, 1.0f, 0.0f, 0x00FF00, 1.0f, -1.0f);
        // 正向传播：i=0 (x=0, pad=40) 与 i=1 (x=20, pad=40) 位于 x=70 视口外被剔除，但 UV 依次推进至 0.25、0.5；
        // i=2 (x=40, dist=160, pad=320) 可见，输出段 UV 为 [0.5, 0.75]。
        data.addTrail(start, 4, 770, 771, 3, 0.0f, 0.0f, true);

        TrailBatchPlanner planner = new TrailBatchPlanner();
        planner.plan(data, 16);
        TrailGeometryExpander.expandAll(data, null);

        assertEquals(1, data.orderedWrittenQuads(0));
        int[] words = data.vertexWordsArray();
        assertEquals(0.5f, Float.intBitsToFloat(words[3]), 1e-6f);
        assertEquals(0.75f, Float.intBitsToFloat(words[15]), 1e-6f);
    }

    @Test
    void parallelExpansionMatchesSerialBitForBit() throws Exception {
        TrailFrameData serial = buildStressFrame();
        TrailFrameData parallel = buildStressFrame();

        TrailBatchPlanner planner = new TrailBatchPlanner();
        planner.plan(serial, 8);
        planner.plan(parallel, 8);

        TrailGeometryExpander.expandAll(serial, null);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            FrameRangeScheduler scheduler = new FrameRangeScheduler() {

                @Override
                public int workerCount() {
                    return 4;
                }

                @Override
                public void executeRanges(int count, int minGrain, IntRangeConsumer consumer) {
                    List<Callable<@Nullable Void>> tasks = new ArrayList<>();
                    int chunk = Math.max(minGrain, (count + 3) / 4);
                    for (int s = 0; s < count; s += chunk) {
                        int start = s;
                        int end = Math.min(count, s + chunk);
                        tasks.add(() -> {
                            consumer.accept(start, end);
                            return null;
                        });
                    }
                    try {
                        for (Future<@Nullable Void> f : pool.invokeAll(tasks)) {
                            f.get();
                        }
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }

            };
            TrailGeometryExpander.expandAll(parallel, scheduler);
        } finally {
            pool.shutdownNow();
        }

        assertEquals(serial.totalMaxQuads(), parallel.totalMaxQuads());
        int usedWords = serial.totalMaxQuads() * TrailFrameData.QUAD_WORDS;
        int[] serialSlice = new int[usedWords];
        int[] parallelSlice = new int[usedWords];
        System.arraycopy(serial.vertexWordsArray(), 0, serialSlice, 0, usedWords);
        System.arraycopy(parallel.vertexWordsArray(), 0, parallelSlice, 0, usedWords);
        assertArrayEquals(serialSlice, parallelSlice);
        for (int o = 0; o < serial.trailCount(); o++) {
            assertEquals(serial.orderedWrittenQuads(o), parallel.orderedWrittenQuads(o));
        }
    }

    private static TrailFrameData buildStressFrame() {
        TrailFrameData data = new TrailFrameData();
        data.reset(-200.0f, -200.0f, 600.0f, 600.0f, false);
        for (int t = 0; t < 40; t++) {
            int count = 6 + (t % 7);
            int start = data.reserveParts(count);
            for (int i = 0; i < count; i++) {
                float angle = (t * 17.0f + i * 11.0f) * TrailPartMath.DEG_TO_RAD;
                data.setPart(
                        start + i,
                        t * 12.0f + i * 18.0f - 100.0f,
                        (t % 5) * 30.0f + i * 7.0f,
                        4.0f + i * 0.5f,
                        (float) Math.cos(angle),
                        (float) Math.sin(angle),
                        ((t * 37) & 0xFF) << 16 | ((i * 29) & 0xFF) << 8 | 0xA0,
                        0.8f,
                        (t % 3 == 0) ? -1.0f : 64.0f);
            }
            data.addTrail(
                    start,
                    count,
                    770,
                    (t % 2 == 0) ? 771 : 1,
                    1 + (t % 12),
                    t * 0.05f,
                    t * 0.1f,
                    (t % 3 == 1));
        }
        return data;
    }

    private static void assertVertex(int[] words, int vertexIndex,
                                     float x, float y, float u, float v,
                                     int rgba, int texSlot) {
        int base = vertexIndex * TrailFrameData.VERTEX_WORDS;
        assertEquals(x, Float.intBitsToFloat(words[base]), 1e-5f);
        assertEquals(y, Float.intBitsToFloat(words[base + 1]), 1e-5f);
        assertEquals(u, Float.intBitsToFloat(words[base + 2]), 1e-5f);
        assertEquals(v, Float.intBitsToFloat(words[base + 3]), 1e-5f);
        assertEquals(rgba, words[base + 4]);
        assertEquals(texSlot, words[base + 5]);
    }

}

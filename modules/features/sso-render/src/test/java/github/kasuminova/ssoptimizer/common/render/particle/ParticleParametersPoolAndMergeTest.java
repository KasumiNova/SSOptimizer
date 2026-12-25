package github.kasuminova.ssoptimizer.common.render.particle;

import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Kind;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Vertices;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParticleParametersPoolAndMergeTest {

    @Test
    void lockFreePoolEnforcesCapacityAndDropsOversizedBuffers() throws Exception {
        Kind kind = Kind.GENERIC;
        drainPool(kind);

        // 超大缓冲释放后不得常驻池中
        ParticleParameters oversized = kind.acquire();
        int targetCount = ParticleParameters.MAX_POOLED_PARTICLES + 10;
        for (int i = 0; i < targetCount; i++) {
            oversized.generic(0xFFFFFFFF, i, i, 0f, 0f, 0f, 4f, 4f, 1f, 1f, 0, 1);
        }
        assertTrue(oversized.wordCapacity() > kind.maxPooledWords);
        oversized.release();
        assertEquals(0, kind.pooledCount());

        // 并发借用归还不超过池容量上限
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    List<ParticleParameters> held = new ArrayList<>(32);
                    for (int round = 0; round < 200; round++) {
                        ParticleParameters p = kind.acquire();
                        p.generic(0x11223344, round, 1f, 0f, 0f, 0f, 2f, 2f, 1f, 1f, 0, 1);
                        held.add(p);
                        if (held.size() == 24) {
                            for (ParticleParameters item : held) {
                                item.release();
                            }
                            held.clear();
                        }
                    }
                    for (ParticleParameters item : held) {
                        item.release();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertTrue(kind.pooledCount() <= ParticleParameters.POOL_CAPACITY);
    }

    @Test
    void drainMergedSegmentsPreservesExactOrderBlendSwitchesAndQuadLimit() {
        ParticleChunkBuffer[] chunks = new ParticleChunkBuffer[]{
                new ParticleChunkBuffer(),
                new ParticleChunkBuffer(),
                new ParticleChunkBuffer()
        };
        chunks[0].reset(Kind.GENERIC);
        chunks[1].reset(Kind.GENERIC);
        chunks[2].reset(Kind.GENERIC);

        // chunk 0: 2 颗常规混合 + 1 颗加法混合
        chunks[0].addGeneric(ParticleParameters.rgba(10, 20, 30, 40),
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, 1f, 2f, 0f, -1f, -1f, 4f, 4f, 1f, 1f, 1);
        chunks[0].addGeneric(ParticleParameters.rgba(50, 60, 70, 80),
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, 3f, 4f, 15f, -2f, -2f, 6f, 6f, 0.5f, 0.5f, 1);
        chunks[0].addGeneric(ParticleParameters.rgba(90, 100, 110, 120),
                GL11.GL_SRC_ALPHA, GL11.GL_ONE, 5f, 6f, 30f, -1f, -1f, 5f, 5f, 1f, 1f, 2);

        // chunk 1: 延续 chunk 0 末尾的加法混合（应与前段合并）
        chunks[1].addGeneric(ParticleParameters.rgba(130, 140, 150, 160),
                GL11.GL_SRC_ALPHA, GL11.GL_ONE, 7f, 8f, 45f, -3f, -3f, 8f, 8f, 1f, 1f, 1);

        // chunk 2: 切回常规混合
        chunks[2].addGeneric(ParticleParameters.rgba(170, 180, 190, 200),
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, 9f, 10f, 60f, -1f, -1f, 3f, 3f, 1f, 1f, 1);

        List<Integer> submittedSrc = new ArrayList<>();
        List<Integer> submittedDst = new ArrayList<>();
        List<Integer> submittedQuads = new ArrayList<>();
        List<byte[]> submittedColors = new ArrayList<>();
        List<float[]> submittedPositions = new ArrayList<>();

        ParticleParallelCoordinator.drainMergedSegments(chunks, 0, chunks.length, true, (src, dst, params) -> {
            try {
                submittedSrc.add(src);
                submittedDst.add(dst);
                submittedQuads.add(params.quadCount());
                Vertices v = params.expand();
                submittedColors.add(copyBytes(v.colors()));
                submittedPositions.add(copyFloats(v.positions()));
            } finally {
                params.release();
            }
        });

        // 应合并为 3 段：常规(2 quads) -> 加法(2 + 1 = 3 quads) -> 常规(1 quad)
        assertEquals(List.of(GL11.GL_SRC_ALPHA, GL11.GL_SRC_ALPHA, GL11.GL_SRC_ALPHA), submittedSrc);
        assertEquals(List.of(GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA), submittedDst);
        assertEquals(List.of(2, 3, 1), submittedQuads);

        // 验证合并后的加法段与单线程顺序写入逐字节等价
        ParticleParameters expectedAdd = Kind.GENERIC.acquire();
        try {
            expectedAdd.generic(ParticleParameters.rgba(90, 100, 110, 120),
                    5f, 6f, 30f, -1f, -1f, 5f, 5f, 1f, 1f, 0, 2);
            expectedAdd.generic(ParticleParameters.rgba(130, 140, 150, 160),
                    7f, 8f, 45f, -3f, -3f, 8f, 8f, 1f, 1f, 0, 1);
            Vertices expectedVerts = expectedAdd.expand();
            byte[] expColors = copyBytes(expectedVerts.colors());
            float[] expPos = copyFloats(expectedVerts.positions());
            assertEquals(expColors.length, submittedColors.get(1).length);
            for (int i = 0; i < expColors.length; i++) {
                assertEquals(expColors[i], submittedColors.get(1)[i], "color byte " + i);
            }
            assertEquals(expPos.length, submittedPositions.get(1).length);
            for (int i = 0; i < expPos.length; i++) {
                assertEquals(expPos[i], submittedPositions.get(1)[i], 0.0f, "pos float " + i);
            }
        } finally {
            expectedAdd.release();
        }
    }

    @Test
    void drainMergedSegmentsSplitsAtMaxParticlesAndReleasesOnFailure() {
        ParticleChunkBuffer[] chunks = new ParticleChunkBuffer[]{
                new ParticleChunkBuffer(),
                new ParticleChunkBuffer()
        };
        chunks[0].reset(Kind.SMOOTH);
        chunks[1].reset(Kind.SMOOTH);
        for (int i = 0; i < 10000; i++) {
            chunks[0].addSmooth(0xFFFFFFFF, i, i, 2f);
        }
        for (int i = 0; i < 10000; i++) {
            chunks[1].addSmooth(0xFFFFFFFF, i, i, 2f);
        }

        List<Integer> counts = new ArrayList<>();
        ParticleParallelCoordinator.drainMergedSegments(chunks, 0, 2, false, (src, dst, params) -> {
            try {
                counts.add(params.quadCount());
            } finally {
                params.release();
            }
        });
        // 10000 + 10000 > MAX_PARTICLES(16384)，不得越界合并
        assertEquals(List.of(10000, 10000), counts);

        // 验证 consumer 抛异常时剩余段归还对象池
        drainPool(Kind.NEGATIVE);
        ParticleChunkBuffer[] failing = new ParticleChunkBuffer[]{
                new ParticleChunkBuffer(),
                new ParticleChunkBuffer()
        };
        failing[0].reset(Kind.NEGATIVE);
        failing[1].reset(Kind.NEGATIVE);
        failing[0].addNegative(0x11223344, 1f, 2f, 3f);
        failing[1].addNegative(0x55667788, 4f, 5f, 6f);
        assertThrows(IllegalStateException.class, () ->
                ParticleParallelCoordinator.drainMergedSegments(failing, 0, 2, false, (src, dst, params) -> {
                    params.release();
                    throw new IllegalStateException("simulated submit error");
                }));
        assertEquals(0, failing[0].segmentCount());
        assertEquals(0, failing[1].segmentCount());
        assertTrue(Kind.NEGATIVE.pooledCount() >= 1);
    }

    @Test
    void brightnessRgbaFromArgbMatchesColorOverload() {
        Color[] colors = {
                new Color(0, 0, 0, 0),
                new Color(255, 128, 64, 200),
                new Color(12, 34, 56, 255),
                new Color(255, 255, 255, 1)
        };
        float[] factors = {-1f, 0f, 0.25f, 0.5f, 1.0f, 2.5f, Float.NaN, Float.POSITIVE_INFINITY};
        for (Color c : colors) {
            int argb = c.getRGB();
            for (float f : factors) {
                assertEquals(
                        ParticleBatchHelper.brightnessRgba(c, f),
                        ParticleBatchHelper.brightnessRgbaFromArgb(argb, f),
                        "color=" + c + " brightness=" + f
                );
            }
        }
    }

    private static void drainPool(Kind kind) {
        while (kind.idle.poll() != null) {
            // 清空待测类型池
        }
    }

    private static byte[] copyBytes(ByteBuffer buf) {
        byte[] arr = new byte[buf.remaining()];
        buf.duplicate().get(arr);
        return arr;
    }

    private static float[] copyFloats(FloatBuffer buf) {
        float[] arr = new float[buf.remaining()];
        buf.duplicate().get(arr);
        return arr;
    }
}

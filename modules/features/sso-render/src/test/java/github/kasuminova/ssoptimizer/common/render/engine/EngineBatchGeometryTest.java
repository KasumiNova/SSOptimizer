package github.kasuminova.ssoptimizer.common.render.engine;

import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CollectedBatch;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreInstance;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.GlowGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.GlowInstance;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripInstance;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EngineBatchGeometryTest {

    @Test
    void staticIndexBuffersCoverMaxChunkWithoutUnsignedShortOverflow() {
        final int maxStrips = EngineNativeExecutor.MAX_STRIP_INSTANCES_PER_CHUNK;
        final ByteBuffer stripBuf = EngineNativeExecutor.buildStripIndexBuffer(maxStrips);
        assertEquals(maxStrips * EngineInstanceCollector.STRIP_INDICES * Short.BYTES, stripBuf.remaining());
        assertStripIndicesAt(stripBuf, 0, 0);
        assertStripIndicesAt(stripBuf, maxStrips - 1, (maxStrips - 1) * EngineInstanceCollector.STRIP_VERTICES);
        assertTrue((maxStrips - 1) * EngineInstanceCollector.STRIP_VERTICES + 5 <= 65535);

        final int maxCores = EngineNativeExecutor.MAX_CORE_INSTANCES_PER_CHUNK;
        final ByteBuffer coreBuf = EngineNativeExecutor.buildCoreIndexBuffer(maxCores);
        assertEquals(maxCores * EngineInstanceCollector.CORE_INDICES * Short.BYTES, coreBuf.remaining());
        assertCoreIndicesAt(coreBuf, 0, 0);
        assertCoreIndicesAt(coreBuf, maxCores - 1, (maxCores - 1) * EngineInstanceCollector.CORE_VERTICES);
        assertTrue((maxCores - 1) * EngineInstanceCollector.CORE_VERTICES + 3 <= 65535);

        final int maxGlows = EngineNativeExecutor.MAX_GLOW_INSTANCES_PER_CHUNK;
        final ByteBuffer glowBuf = EngineNativeExecutor.buildGlowIndexBuffer(maxGlows);
        assertEquals(maxGlows * EngineInstanceCollector.GLOW_INDICES * Short.BYTES, glowBuf.remaining());
        assertGlowIndicesAt(glowBuf, 0, 0);
        assertGlowIndicesAt(glowBuf, maxGlows - 1, (maxGlows - 1) * EngineInstanceCollector.GLOW_VERTICES);
        assertTrue((maxGlows - 1) * EngineInstanceCollector.GLOW_VERTICES + 3 <= 65535);
    }

    @Test
    void writeBatchVerticesWritesContiguousSliceWithoutMutatingPosition() {
        final StripInstance stripA = new StripInstance(
                10.0f, -5.0f, 35.0f, 4.0f, -2.5f, 1.5f, 0.8f, 0.6f,
                4.5f, 3.0f, 18.0f, 0.25f, 0.15f, 0.7f,
                255, 180, 90, 20, 120, 11);
        final StripInstance stripB = new StripInstance(
                -12.0f, 8.0f, 120.0f, -3.0f, 1.0f, 0.5f, 1.0f, 0.9f,
                6.0f, 4.0f, 22.0f, 0.5f, 0.2f, 0.9f,
                100, 200, 255, 10, 95, 12);
        final CoreInstance core = new CoreInstance(
                3.0f, 4.0f, 45.0f, 0.2f, -0.1f, 7.0f, 3.5f,
                255, 128, 64, 40, 21);
        final GlowInstance glow = new GlowInstance(
                -7.0f, 14.0f, 90.0f, 0.3f, 0.9f, 24.0f,
                0.0f, 0.0f, 0.5f, 0.75f,
                220, 230, 240, 160, 31);

        final CollectedBatch batch = new CollectedBatch();
        batch.strips.add(new StripGroup(11, List.of(stripA)));
        batch.strips.add(new StripGroup(12, List.of(stripB)));
        batch.cores.add(new CoreGroup(21, List.of(core)));
        batch.glows.add(new GlowGroup(31, List.of(glow)));

        final int totalVertices = EngineInstanceCollector.totalVertexCount(batch);
        assertEquals(6 + 6 + 4 + 4, totalVertices);
        final int totalBytes = EngineInstanceCollector.expandedVertexBytes(batch);
        assertEquals(totalVertices * EngineInstanceCollector.VERTEX_BYTES, totalBytes);

        final int startOffset = 60;
        final ByteBuffer ring = ByteBuffer.allocateDirect(startOffset + totalBytes + 40)
                .order(ByteOrder.nativeOrder());
        ring.position(7);
        ring.limit(ring.capacity() - 13);

        final int endOffset = EngineInstanceCollector.writeBatchVertices(batch, ring, startOffset);
        assertEquals(startOffset + totalBytes, endOffset);
        assertEquals(7, ring.position());
        assertEquals(ring.capacity() - 13, ring.limit());

        final ByteBuffer expected = ByteBuffer.allocate(totalBytes).order(ByteOrder.nativeOrder());
        EngineInstanceCollector.expandStripVertices(stripA, expected);
        EngineInstanceCollector.expandStripVertices(stripB, expected);
        EngineInstanceCollector.expandCoreVertices(core, expected);
        EngineInstanceCollector.expandGlowVertices(glow, expected);
        expected.flip();

        for (int i = 0; i < totalBytes; i++) {
            assertEquals(expected.get(i), ring.get(startOffset + i), "偏移 " + i + " 处字节不一致");
        }
    }

    private static void assertStripIndicesAt(final ByteBuffer buf, final int instanceIndex, final int base) {
        final int byteOffset = instanceIndex * EngineInstanceCollector.STRIP_INDICES * Short.BYTES;
        final int[] expected = {
                base, base + 1, base + 3,
                base, base + 3, base + 2,
                base + 2, base + 3, base + 5,
                base + 2, base + 5, base + 4
        };
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], Short.toUnsignedInt(buf.getShort(byteOffset + i * Short.BYTES)));
        }
    }

    private static void assertCoreIndicesAt(final ByteBuffer buf, final int instanceIndex, final int base) {
        final int byteOffset = instanceIndex * EngineInstanceCollector.CORE_INDICES * Short.BYTES;
        final int[] expected = {
                base, base + 1, base + 3,
                base, base + 3, base + 2
        };
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], Short.toUnsignedInt(buf.getShort(byteOffset + i * Short.BYTES)));
        }
    }

    private static void assertGlowIndicesAt(final ByteBuffer buf, final int instanceIndex, final int base) {
        final int byteOffset = instanceIndex * EngineInstanceCollector.GLOW_INDICES * Short.BYTES;
        final int[] expected = {
                base, base + 1, base + 2,
                base, base + 2, base + 3
        };
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], Short.toUnsignedInt(buf.getShort(byteOffset + i * Short.BYTES)));
        }
    }
}

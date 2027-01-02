package github.kasuminova.ssoptimizer.common.render.engine;

import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.DirectFrameCursor;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.FlatBatch;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EngineInstanceCollectorTest {

    private static DirectFrameCursor shipCursor(final boolean omegaMode, final boolean fighter) {
        final DirectFrameCursor cursor = new DirectFrameCursor();
        cursor.set(1.0f, 5.0f, omegaMode, true, fighter, false, false,
                0.7f, 0.5f, false, 0.0f, 0.0f, 0.0f,
                11, 22, 33, 44, 1.0f, 1.0f);
        return cursor;
    }

    private static void collectDefaultSlot(final DirectFrameCursor cursor,
                                           final FlatBatch batch,
                                           final boolean primaryGlowType,
                                           final float maxSpread) {
        cursor.collectSlot(batch,
                0.5f, 0.5f, 0.3f, 0.2f, maxSpread == 0.0f ? 0.0f : 10.0f,
                3.0f, 4.0f, 45.0f, maxSpread, 30.0f, 10.0f,
                255, 128, 64, 255,
                255, 128, 64, 255,
                1.2f, primaryGlowType);
    }

    private static void assertFloatBits(final float expected, final float actual, final String field) {
        assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual),
                field + " 应与原版公式逐位一致（expected=" + expected + ", actual=" + actual + "）");
    }

    private static float[] refRotate(final float x, final float y, final float deg) {
        final float radians = deg * 0.017453292519943295769f;
        final float sin = (float) Math.sin(radians);
        final float cos = (float) Math.cos(radians);
        return new float[] {x * cos - y * sin, x * sin + y * cos};
    }

    @Test
    void shipStripCoreAndGlowFormulasMatchVanillaAndGroupingOrder() {
        final DirectFrameCursor cursor = shipCursor(false, false);
        final FlatBatch batch = new FlatBatch();
        collectDefaultSlot(cursor, batch, true, 20.0f);
        collectDefaultSlot(cursor, batch, false, 20.0f);
        collectDefaultSlot(cursor, batch, true, 20.0f);

        assertEquals(2, batch.stripGroupCount());
        assertEquals(11, batch.stripTextureId(0));
        assertEquals(22, batch.stripTextureId(1));
        assertEquals(12, batch.stripCount(0));
        assertEquals(6, batch.stripCount(1));

        assertEquals(1, batch.coreGroupCount());
        assertEquals(33, batch.coreTextureId(0));
        assertEquals(3, batch.coreCount(0));
        final float[] core = batch.coreData(0);
        assertEquals(25, (int) core[10]);

        assertEquals(1, batch.glowGroupCount());
        assertEquals(44, batch.glowTextureId(0));
        assertEquals(6, batch.glowCount(0));
        final float[] glow = batch.glowData(0);
        assertFloatBits(0.9f, glow[4], "ship glow scaleX");
        assertFloatBits(0.2f, glow[3], "ship glow coreRotation");
        assertEquals(255, (int) glow[FlatBatch.GLOW_STRIDE + 10]);
        assertEquals(255, (int) glow[FlatBatch.GLOW_STRIDE + 11]);
        assertEquals(255, (int) glow[FlatBatch.GLOW_STRIDE + 12]);
    }

    @Test
    void omegaAndFighterModesEmitExpectedPassCountsAndSkipCoreForFighters() {
        final DirectFrameCursor omegaCursor = shipCursor(true, false);
        final FlatBatch omegaBatch = new FlatBatch();
        collectDefaultSlot(omegaCursor, omegaBatch, true, 20.0f);
        assertEquals(2, omegaBatch.stripCount(0));
        final float[] omegaStrip = omegaBatch.stripData(0);
        assertEquals(0.0f, omegaStrip[4]);
        final float expectedRot1 = Math.signum(-5.0f)
                * (float) Math.pow(Math.min(1.0f, 5.0f / 120.0f), 2) * 10.0f;
        assertEquals(expectedRot1, omegaStrip[3], 1e-6f);

        final DirectFrameCursor fighterCursor = shipCursor(false, true);
        final FlatBatch fighterBatch = new FlatBatch();
        collectDefaultSlot(fighterCursor, fighterBatch, false, 20.0f);
        assertEquals(3, fighterBatch.stripCount(0));
        assertEquals(22, fighterBatch.stripTextureId(0));
        assertEquals(0, fighterBatch.coreGroupCount());
        assertEquals(2, fighterBatch.glowCount(0));
        assertFloatBits(1.0f, fighterBatch.glowData(0)[4], "fighter glow scaleX");
        assertFloatBits(0.0f, fighterBatch.glowData(0)[3], "fighter glow coreRotation");
    }

    @Test
    void glowSkippedWhenMaxSpreadZeroByNaNPropagation() {
        final DirectFrameCursor cursor = shipCursor(false, false);
        final FlatBatch batch = new FlatBatch();
        collectDefaultSlot(cursor, batch, true, 0.0f);

        assertEquals(0, batch.glowGroupCount());
        assertEquals(1, batch.stripGroupCount());
        assertTrue(Float.isNaN(batch.stripData(0)[8]));
    }

    @Test
    void glColorByteReplicatesVanillaTruncationAndWrap() {
        assertEquals(254, EngineInstanceCollector.glColorByte(254.99999f));
        assertEquals(255, EngineInstanceCollector.glColorByte(255.0f));
        assertEquals(0, EngineInstanceCollector.glColorByte(0.999f));
        assertEquals(0, EngineInstanceCollector.glColorByte(-0.5f));
        assertEquals(0, EngineInstanceCollector.glColorByte(256.0f));
        assertEquals(44, EngineInstanceCollector.glColorByte(300.5f));
        assertEquals(255, EngineInstanceCollector.glColorByte(-1.5f));
    }

    @Test
    void quadExpansionMatchesVanillaMatrixChainsBitExact() {
        final FlatBatch batch = new FlatBatch();
        batch.addStrip(3.0f, 4.0f, 45.0f, -0.5f, 2.0f, 0.3f, 0.75f, 0.8f,
                3.5f, 1.7f, 7.0f, 0.3f, 0.25f, 0.5f, 255, 128, 64, 15, 100, 11);
        batch.addCore(3.0f, 4.0f, 45.0f, 0.2f, -0.1f, 7.0f, 3.5f, 255, 128, 64, 25, 33);
        batch.addGlow(3.0f, 4.0f, 45.0f, 0.2f, 0.9f, 40.0f, 0.0f, 0.0f, 1.0f, 1.0f, 255, 128, 64, 114, 44);

        final ByteBuffer stripBuf = ByteBuffer.allocate(8 * EngineInstanceCollector.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        batch.writeStripQuadRange(0, 0, 1, stripBuf, 0);
        final int[] stripQuadSlots = {0, 1, 3, 2, 7, 6};
        for (int vi = 0; vi < 6; vi++) {
            final float px = vi < 2 ? 0.0f : (vi < 4 ? 1.7f : 7.0f);
            final float py = (vi & 1) == 0 ? -3.5f : 3.5f;
            float[] p = refRotate(px * 0.75f + 0.3f, py * 0.8f, 2.0f);
            p = refRotate(p[0], p[1], -0.5f);
            p = refRotate(p[0], p[1], 45.0f);
            final int base = stripQuadSlots[vi] * EngineInstanceCollector.VERTEX_BYTES;
            assertFloatBits(3.0f + p[0], stripBuf.getFloat(base), "strip x[" + vi + "]");
            assertFloatBits(4.0f + p[1], stripBuf.getFloat(base + 4), "strip y[" + vi + "]");
            assertFloatBits(vi < 2 ? 0.3f : (vi < 4 ? 0.55f : 0.8f), stripBuf.getFloat(base + 8), "strip u[" + vi + "]");
            assertFloatBits((vi & 1) == 0 ? 0.01f : 0.99f, stripBuf.getFloat(base + 12), "strip v[" + vi + "]");
            assertEquals((byte) (vi < 2 ? 15 : (vi < 4 ? 100 : 0)), stripBuf.get(base + 19));
        }

        final ByteBuffer coreBuf = ByteBuffer.allocate(4 * EngineInstanceCollector.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        batch.writeCoreQuadRange(0, 0, 1, coreBuf, 0);
        final int[] coreQuadSlots = {0, 1, 3, 2};
        for (int vi = 0; vi < 4; vi++) {
            final float px = vi < 2 ? 0.0f : 7.0f;
            final float py = (vi & 1) == 0 ? -3.5f : 3.5f;
            float[] p = refRotate(px, py, -0.1f);
            p[0] *= 0.9f;
            p = refRotate(p[0], p[1], 0.2f);
            p = refRotate(p[0], p[1], 45.0f);
            final int base = coreQuadSlots[vi] * EngineInstanceCollector.VERTEX_BYTES;
            assertFloatBits(3.0f + p[0], coreBuf.getFloat(base), "core x[" + vi + "]");
            assertFloatBits(4.0f + p[1], coreBuf.getFloat(base + 4), "core y[" + vi + "]");
            assertEquals((byte) 25, coreBuf.get(base + 19));
        }

        final ByteBuffer glowBuf = ByteBuffer.allocate(4 * EngineInstanceCollector.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        batch.writeGlowQuadRange(0, 0, 1, glowBuf, 0);
        for (int vi = 0; vi < 4; vi++) {
            final float cx = vi == 2 || vi == 3 ? 40.0f : 0.0f;
            final float cy = vi == 1 || vi == 2 ? 40.0f : 0.0f;
            float[] p = refRotate((cx - 20.0f) * 0.9f, cy - 20.0f, 0.2f);
            p = refRotate(p[0], p[1], 45.0f);
            final int base = vi * EngineInstanceCollector.VERTEX_BYTES;
            assertFloatBits(3.0f + p[0], glowBuf.getFloat(base), "glow x[" + vi + "]");
            assertFloatBits(4.0f + p[1], glowBuf.getFloat(base + 4), "glow y[" + vi + "]");
            assertEquals((byte) 114, glowBuf.get(base + 19));
        }
    }

    @Test
    void flatBatchReuseReassignsTextureBucketsWithoutAccumulatingStaleBuckets() {
        final FlatBatch batch = new FlatBatch();
        for (int tex = 1; tex <= 20; tex++) {
            batch.addStrip(0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 0, 0.5f, 1, 255, 255, 255, 10, 50, tex);
        }
        assertEquals(20, batch.stripGroupCount());
        batch.clear();
        assertTrue(batch.isEmpty());
        assertEquals(0, batch.stripGroupCount());
        assertTrue(batch.allocatedStripBucketCount() < 20);

        batch.addStrip(0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 0, 0.5f, 1, 255, 255, 255, 10, 50, 999);
        assertFalse(batch.isEmpty());
        assertEquals(1, batch.stripGroupCount());
        assertEquals(999, batch.stripTextureId(0));
    }

}

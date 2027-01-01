package github.kasuminova.ssoptimizer.common.render.engine;

import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CollectedBatch;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreInstance;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.FlatBatch;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.FrameInput;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.GlowInstance;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.SlotInput;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripInstance;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EngineInstanceCollectorFlatEquivalenceTest {

    private static FrameInput frame(boolean omega, boolean fighter, float angularVelocity) {
        return new FrameInput(
                0.9f, angularVelocity,
                omega, true, fighter, false, false,
                0.7f, 0.5f,
                false, 0.1f, -0.05f, 0.03f,
                11, 22, 33, 44, 1.0f, 1.0f);
    }

    private static SlotInput slot(boolean primaryGlowType, float posX, float posY) {
        return new SlotInput(
                0.5f, 0.65f,
                0.3f, 0.2f, 10.0f,
                posX, posY, 45.0f,
                20.0f, 30.0f, 10.0f,
                new Color(255, 128, 64, 220), new Color(30, 60, 90, 128),
                1.2f, primaryGlowType);
    }

    private static void assertFlatMatchesLegacy(FrameInput frame, List<SlotInput> slots) {
        CollectedBatch legacy = new CollectedBatch();
        EngineInstanceCollector.collect(frame, slots, legacy);
        FlatBatch flat = new FlatBatch();
        EngineInstanceCollector.collectFlat(frame, slots, flat);

        assertEquals(legacy.strips.size(), flat.stripGroupCount(), "strip group count");
        for (int g = 0; g < legacy.strips.size(); g++) {
            assertEquals(legacy.strips.get(g).textureId(), flat.stripTextureId(g), "strip texture id");
            int count = legacy.strips.get(g).instances().size();
            assertEquals(count, flat.stripCount(g), "strip instance count");
            ByteBuffer buf = ByteBuffer.allocate(count * 8 * EngineInstanceCollector.VERTEX_BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN);
            int pos = 0;
            for (StripInstance in : legacy.strips.get(g).instances()) {
                pos = EngineInstanceCollector.writeStripAsQuads(in, buf, pos);
            }
            assertEquals(count * 8 * EngineInstanceCollector.VERTEX_BYTES, pos);
            flat.packStrips(g);
            byte[] expected = Arrays.copyOf(buf.array(), pos);
            byte[] actual = Arrays.copyOf(flat.strips.get(g).packed, pos);
            assertArrayEquals(expected, actual, "strip bytes group " + g);
        }

        assertEquals(legacy.cores.size(), flat.coreGroupCount(), "core group count");
        for (int g = 0; g < legacy.cores.size(); g++) {
            assertEquals(legacy.cores.get(g).textureId(), flat.coreTextureId(g), "core texture id");
            int count = legacy.cores.get(g).instances().size();
            assertEquals(count, flat.coreCount(g), "core instance count");
            ByteBuffer buf = ByteBuffer.allocate(count * 4 * EngineInstanceCollector.VERTEX_BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN);
            int pos = 0;
            for (CoreInstance in : legacy.cores.get(g).instances()) {
                pos = EngineInstanceCollector.writeCoreAsQuads(in, buf, pos);
            }
            assertEquals(count * 4 * EngineInstanceCollector.VERTEX_BYTES, pos);
            flat.packCores(g);
            byte[] expected = Arrays.copyOf(buf.array(), pos);
            byte[] actual = Arrays.copyOf(flat.cores.get(g).packed, pos);
            assertArrayEquals(expected, actual, "core bytes group " + g);
        }

        assertEquals(legacy.glows.size(), flat.glowGroupCount(), "glow group count");
        for (int g = 0; g < legacy.glows.size(); g++) {
            assertEquals(legacy.glows.get(g).textureId(), flat.glowTextureId(g), "glow texture id");
            int count = legacy.glows.get(g).instances().size();
            assertEquals(count, flat.glowCount(g), "glow instance count");
            ByteBuffer buf = ByteBuffer.allocate(count * 4 * EngineInstanceCollector.VERTEX_BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN);
            int pos = 0;
            for (GlowInstance in : legacy.glows.get(g).instances()) {
                pos = EngineInstanceCollector.writeGlowVertices(in, buf, pos);
            }
            assertEquals(count * 4 * EngineInstanceCollector.VERTEX_BYTES, pos);
            flat.packGlows(g);
            byte[] expected = Arrays.copyOf(buf.array(), pos);
            byte[] actual = Arrays.copyOf(flat.glows.get(g).packed, pos);
            assertArrayEquals(expected, actual, "glow bytes group " + g);
        }
    }

    @Test
    void flatShipBatchMatchesLegacyRecordExpansionBitExact() {
        List<SlotInput> slots = List.of(
                slot(true, 3.0f, 4.0f),
                slot(false, -7.5f, 2.25f),
                slot(true, 11.0f, -6.0f));
        assertFlatMatchesLegacy(frame(false, false, 5.0f), slots);
    }

    @Test
    void flatOmegaAndFighterBatchesMatchLegacyRecordExpansionBitExact() {
        assertFlatMatchesLegacy(frame(true, false, -8.0f), List.of(
                slot(true, 1.0f, 2.0f), slot(false, -2.0f, 3.0f)));
        assertFlatMatchesLegacy(frame(false, true, 3.0f), List.of(
                slot(true, 0.5f, -0.5f), slot(true, 4.0f, 6.0f)));
    }

    @Test
    void flatBatchClearKeepsGroupsButReportsEmpty() {
        FlatBatch flat = new FlatBatch();
        EngineInstanceCollector.collectFlat(frame(false, false, 5.0f),
                List.of(slot(true, 3.0f, 4.0f)), flat);
        assertFalse(flat.isEmpty());
        flat.clear();
        assertTrue(flat.isEmpty(), "clear() 后旧组计数必须归零，空帧不得被误判为非空");
        int groups = flat.stripGroupCount() + flat.coreGroupCount() + flat.glowGroupCount();
        assertTrue(groups > 0, "clear() 应保留组对象以复用容量");
        flat.packStrips(0);
        flat.packCores(0);
        flat.packGlows(0);
    }
}

package github.kasuminova.ssoptimizer.common.render.engine;

import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CollectedBatch;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreInstance;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.DirectFrameCursor;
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

    @Test
    void directFrameCursorMatchesCollectFlatBitExactAcrossReuse() {
        DirectFrameCursor cursor = new DirectFrameCursor();
        FlatBatch direct = new FlatBatch();
        FrameInput[] frames = {
                frame(false, false, 5.0f),
                frame(true, false, -8.0f),
                frame(false, true, 3.0f),
                new FrameInput(0.75f, 12.0f, false, false, false, true, true,
                        0.4f, 0.8f, true, 0.2f, 0.15f, -0.1f, 11, 22, 33, 44, 0.5f, 0.75f)
        };
        List<SlotInput> slots = List.of(
                slot(true, 3.0f, 4.0f),
                new SlotInput(0.8f, 0.9f, 0.1f, 0.4f, 15.0f, -5.0f, 7.0f, 120.0f,
                        25.0f, 40.0f, 12.0f, new Color(180, 90, 210, 200), null, 1.5f, false));
        for (FrameInput f : frames) {
            FlatBatch expected = new FlatBatch();
            EngineInstanceCollector.collectFlat(f, slots, expected);
            direct.clear();
            cursor.set(f.alphaScale(), f.angularVelocity(), f.omegaMode(), f.withSpread(),
                    f.fighter(), f.missile(), f.boostedFlameMode(),
                    f.primaryBrightness(), f.secondaryBrightness(), f.shiftersShifted(),
                    f.lengthShiftCurr(), f.widthShiftCurr(), f.glowShiftCurr(),
                    f.stripPrimaryTextureId(), f.stripSecondaryTextureId(), f.flameTextureId(),
                    f.glowSpriteTextureId(), f.glowSpriteUScale(), f.glowSpriteVScale());
            for (SlotInput s : slots) {
                Color c = s.color();
                Color g = s.glowColor() != null ? s.glowColor() : c;
                cursor.collectSlot(direct, s.flameLevel(), s.adjustedLevel(), s.texU(), s.coreRotation(),
                        s.spread(), s.posX(), s.posY(), s.midArcAngle(), s.maxSpread(),
                        s.slotLength(), s.slotWidth(),
                        c.getRed(), c.getGreen(), c.getBlue(), c.getAlpha(),
                        g.getRed(), g.getGreen(), g.getBlue(), g.getAlpha(),
                        s.glowSizeMult(), s.primaryGlowType());
            }
            assertEquals(expected.stripGroupCount(), direct.stripGroupCount());
            for (int i = 0; i < expected.stripGroupCount(); i++) {
                assertEquals(expected.stripCount(i), direct.stripCount(i));
                expected.packStrips(i);
                direct.packStrips(i);
                int bytes = expected.stripCount(i) * 8 * EngineInstanceCollector.VERTEX_BYTES;
                assertArrayEquals(Arrays.copyOf(expected.strips.get(i).packed, bytes),
                        Arrays.copyOf(direct.strips.get(i).packed, bytes));
            }
            // clear() 保留已有空组桶：对 fighter 帧核对所有保留组均为空，对 ship 帧逐组字节等价
            for (int i = 0; i < direct.coreGroupCount(); i++) {
                int expCount = i < expected.coreGroupCount() ? expected.coreCount(i) : 0;
                assertEquals(expCount, direct.coreCount(i));
                if (expCount > 0) {
                    expected.packCores(i);
                    direct.packCores(i);
                    int bytes = expCount * 4 * EngineInstanceCollector.VERTEX_BYTES;
                    assertArrayEquals(Arrays.copyOf(expected.cores.get(i).packed, bytes),
                            Arrays.copyOf(direct.cores.get(i).packed, bytes));
                }
            }
            assertEquals(expected.glowGroupCount(), direct.glowGroupCount());
            for (int i = 0; i < expected.glowGroupCount(); i++) {
                assertEquals(expected.glowCount(i), direct.glowCount(i));
                expected.packGlows(i);
                direct.packGlows(i);
                int bytes = expected.glowCount(i) * 4 * EngineInstanceCollector.VERTEX_BYTES;
                assertArrayEquals(Arrays.copyOf(expected.glows.get(i).packed, bytes),
                        Arrays.copyOf(direct.glows.get(i).packed, bytes));
            }
        }
    }
}

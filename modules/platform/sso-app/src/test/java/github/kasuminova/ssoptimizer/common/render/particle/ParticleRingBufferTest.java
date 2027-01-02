package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.particle.BaseParticle;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParticleRingBufferTest {

    @Test
    void overwritesOldestAtLimitAndPreservesOrderAcrossWrapAndGrow() {
        ParticleRingBuffer ring = new ParticleRingBuffer(4);
        for (int i = 0; i < 10; i++) {
            ring.add(particle(i, 10.0f), 4);
        }
        assertEquals(4, ring.size());
        assertEquals(4, ring.nonNullSlotCount());
        assertEquals(List.of(6, 7, 8, 9), idsOf(ring));
        assertTrue(ring.headIndex() > 0, "环形覆盖后 head 应已前移回绕");

        // 提高上限触发跨回绕扩容，逻辑顺序必须保持不变。
        for (int i = 10; i < 15; i++) {
            ring.add(particle(i, 10.0f), 16);
        }
        assertEquals(9, ring.size());
        assertEquals(9, ring.nonNullSlotCount());
        assertEquals(List.of(6, 7, 8, 9, 10, 11, 12, 13, 14), idsOf(ring));
    }

    @Test
    void advanceCompactsInPlaceClearsExpiredSlotsAndMatchesLinkedListReference() {
        Random random = new Random(0x5A17_BEEFL);
        ParticleRingBuffer ring = new ParticleRingBuffer(8);
        LinkedList<BaseParticle> reference = new LinkedList<>();
        int limit = 25;

        for (int step = 0; step < 80; step++) {
            int toAdd = random.nextInt(7);
            for (int i = 0; i < toAdd; i++) {
                float maxAge = 0.2f + random.nextFloat() * 1.5f;
                int id = step * 100 + i;
                TestParticle p1 = particle(id, maxAge);
                TestParticle p2 = particle(id, maxAge);
                ring.add(p1, limit);
                if (reference.size() >= limit) {
                    reference.removeFirst();
                }
                reference.add(p2);
            }

            float dt = 0.1f + random.nextFloat() * 0.4f;
            ring.advance(dt);
            DynamicParticleGroupRenderHelper.advanceListInPlace(reference, dt);

            assertEquals(reference.size(), ring.size(), "step " + step);
            assertEquals(ring.size(), ring.nonNullSlotCount(), "过期槽位必须置空防止引用泄漏");
            for (int i = 0; i < reference.size(); i++) {
                TestParticle expected = (TestParticle) reference.get(i);
                TestParticle actual = (TestParticle) ring.get(i);
                assertEquals(expected.id, actual.id, "step " + step + " idx " + i);
                assertEquals(Float.floatToRawIntBits(expected.getAge()), Float.floatToRawIntBits(actual.getAge()));
            }
        }
    }

    @Test
    void drainToAndLoadFromRoundTripPreservesOrderAndClearsSource() {
        ParticleRingBuffer ring = new ParticleRingBuffer(4);
        for (int i = 0; i < 7; i++) {
            ring.add(particle(i, 5.0f), 4);
        }
        assertEquals(List.of(3, 4, 5, 6), idsOf(ring));

        LinkedList<BaseParticle> list = new LinkedList<>();
        ring.drainTo(list);
        assertTrue(ring.isEmpty());
        assertEquals(0, ring.nonNullSlotCount());
        assertEquals(List.of(3, 4, 5, 6), idsOf(list));

        ParticleRingBuffer restored = new ParticleRingBuffer(2);
        restored.loadFrom(list);
        assertTrue(list.isEmpty());
        assertEquals(List.of(3, 4, 5, 6), idsOf(restored));
        assertEquals(4, restored.nonNullSlotCount());
    }

    @Test
    void isParticleVisibleHandlesMarginsOffsetAndNan() {
        float viewMinX = 100f;
        float viewMinY = 200f;
        float viewMaxX = 1100f;
        float viewMaxY = 1000f;
        float margin = 1024f;

        assertTrue(ParticleRingBuffer.isParticleVisible(
                500f, 500f, 0f, 0f, viewMinX, viewMinY, viewMaxX, viewMaxY, margin));
        assertTrue(ParticleRingBuffer.isParticleVisible(
                viewMinX - margin, viewMinY - margin, 0f, 0f, viewMinX, viewMinY, viewMaxX, viewMaxY, margin));
        assertFalse(ParticleRingBuffer.isParticleVisible(
                viewMinX - margin - 1.0f, 500f, 0f, 0f, viewMinX, viewMinY, viewMaxX, viewMaxY, margin));
        assertFalse(ParticleRingBuffer.isParticleVisible(
                500f, viewMaxY + margin + 1.0f, 0f, 0f, viewMinX, viewMinY, viewMaxX, viewMaxY, margin));

        // 带偏移量 dx/dy 将屏外坐标拉回视口内。
        assertTrue(ParticleRingBuffer.isParticleVisible(
                -2000f, 500f, 2200f, 0f, viewMinX, viewMinY, viewMaxX, viewMaxY, margin));

        // NaN 坐标必须保守保留可见。
        assertTrue(ParticleRingBuffer.isParticleVisible(
                Float.NaN, 500f, 0f, 0f, viewMinX, viewMinY, viewMaxX, viewMaxY, margin));
        assertTrue(ParticleRingBuffer.isParticleVisible(
                500f, Float.NaN, 0f, 0f, viewMinX, viewMinY, viewMaxX, viewMaxY, margin));
    }

    private static TestParticle particle(int id, float maxAge) {
        TestParticle p = new TestParticle(id);
        p.setMaxAge(maxAge);
        return p;
    }

    private static List<Integer> idsOf(ParticleRingBuffer ring) {
        List<Integer> out = new ArrayList<>(ring.size());
        for (int i = 0; i < ring.size(); i++) {
            out.add(((TestParticle) ring.get(i)).id);
        }
        return out;
    }

    private static List<Integer> idsOf(List<BaseParticle> list) {
        List<Integer> out = new ArrayList<>(list.size());
        for (BaseParticle p : list) {
            out.add(((TestParticle) p).id);
        }
        return out;
    }

    private static final class TestParticle extends BaseParticle {

        final int id;

        TestParticle(int id) {
            this.id = id;
        }

        @Override
        public void preBatch() {
        }

        @Override
        public void preBatch(int mode) {
        }

        @Override
        public void postBatch() {
        }

        @Override
        public void render() {
        }

    }

}

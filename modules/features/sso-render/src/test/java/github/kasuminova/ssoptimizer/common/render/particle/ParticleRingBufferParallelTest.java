package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.particle.BaseParticle;
import github.kasuminova.stride.JobScheduler;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParticleRingBufferParallelTest {

    @Test
    void parallelAdvanceRangeAndCompactMatchesSerialAcrossWrapAndEviction() throws Exception {
        final int limit = 600;
        final ParticleRingBuffer serial = new ParticleRingBuffer(16);
        final ParticleRingBuffer parallel = new ParticleRingBuffer(16);
        final Random rng = new Random(20261225L);

        try (JobScheduler scheduler = JobScheduler.builder()
                .name("Test-ParticleRingParallel")
                .workerCount(4)
                .daemon(true)
                .build()) {
            int nextId = 0;
            for (int step = 0; step < 30; step++) {
                int toAdd = 40 + rng.nextInt(120);
                for (int i = 0; i < toAdd; i++) {
                    int id = nextId++;
                    float maxAge = 0.05f + rng.nextFloat() * 0.8f;
                    float vx = (rng.nextFloat() - 0.5f) * 200.0f;
                    float vy = (rng.nextFloat() - 0.5f) * 200.0f;
                    float rot = (rng.nextFloat() - 0.5f) * 360.0f;
                    serial.add(new TestParticle(id, maxAge, vx, vy, rot), limit);
                    parallel.add(new TestParticle(id, maxAge, vx, vy, rot), limit);
                }

                float dt = 0.02f + rng.nextFloat() * 0.08f;
                serial.advance(dt);

                int count = parallel.size();
                int chunkSize = 64;
                int chunks = (count + chunkSize - 1) / chunkSize;
                if (chunks > 0) {
                    scheduler.executeRanges(chunks, 1, (lo, hi) -> {
                        for (int c = lo; c < hi; c++) {
                            int start = c * chunkSize;
                            int end = Math.min(count, start + chunkSize);
                            parallel.advanceRange(start, end, dt);
                        }
                    });
                }
                parallel.compactExpired();

                assertEquals(serial.size(), parallel.size(), "step=" + step);
                assertEquals(parallel.size(), parallel.nonNullSlotCount(), "step=" + step);
                assertEquals(serial.size(), serial.nonNullSlotCount(), "step=" + step);

                List<TestParticle> serialItems = snapshotLinearSegments(serial);
                List<TestParticle> parallelItems = snapshotLinearSegments(parallel);
                assertEquals(serialItems.size(), parallelItems.size());
                for (int i = 0; i < serialItems.size(); i++) {
                    TestParticle a = serialItems.get(i);
                    TestParticle b = parallelItems.get(i);
                    assertEquals(a.id, b.id, "id mismatch at step=" + step + " idx=" + i);
                    assertEquals(a.getAge(), b.getAge(), 1e-6f);
                    assertEquals(a.getX(), b.getX(), 1e-5f);
                    assertEquals(a.getY(), b.getY(), 1e-5f);
                    assertEquals(a.getAngle(), b.getAngle(), 1e-5f);
                }
            }
        }
    }

    @Test
    void unknownParticleTrackingHandlesEvictionExpiryDrainAndLoad() {
        ParticleRingBuffer ring = new ParticleRingBuffer(4);
        assertTrue(ring.isAllKnownPureParticles());

        TestParticle customA = new TestParticle(1, 0.2f, 0, 0, 0);
        TestParticle customB = new TestParticle(2, 1.0f, 0, 0, 0);
        ring.add(customA, 2);
        assertFalse(ring.isAllKnownPureParticles());

        ring.add(customB, 2);
        assertFalse(ring.isAllKnownPureParticles());

        // 覆盖 customA 后，仅剩 customB
        ring.add(new TestParticle(3, 0.1f, 0, 0, 0), 2);
        assertFalse(ring.isAllKnownPureParticles());

        // 推进使 custom3 过期，仍剩 customB
        ring.advance(0.15f);
        assertEquals(1, ring.size());
        assertFalse(ring.isAllKnownPureParticles());

        // 推进使 customB 过期，缓冲为空后恢复全已知状态
        ring.advance(1.0f);
        assertEquals(0, ring.size());
        assertTrue(ring.isAllKnownPureParticles());

        // loadFrom 和 drainTo 正确维护计数
        LinkedList<BaseParticle> list = new LinkedList<>();
        list.add(new TestParticle(4, 1.0f, 0, 0, 0));
        ring.loadFrom(list);
        assertFalse(ring.isAllKnownPureParticles());

        LinkedList<BaseParticle> drained = new LinkedList<>();
        ring.drainTo(drained);
        assertEquals(1, drained.size());
        assertTrue(ring.isAllKnownPureParticles());
    }

    private static List<TestParticle> snapshotLinearSegments(ParticleRingBuffer ring) {
        int size = ring.size();
        BaseParticle[] arr = ring.rawElements();
        int head = ring.rawHead();
        int firstEnd = Math.min(arr.length, head + size);
        int secondEnd = size - (firstEnd - head);
        List<TestParticle> out = new ArrayList<>(size);
        for (int i = head; i < firstEnd; i++) {
            out.add((TestParticle) arr[i]);
        }
        for (int i = 0; i < secondEnd; i++) {
            out.add((TestParticle) arr[i]);
        }
        return out;
    }

    private static final class TestParticle extends BaseParticle {
        final int id;

        TestParticle(int id, float maxAge, float dx, float dy, float rotSpeed) {
            this.id = id;
            setMaxAge(maxAge);
            setVel(dx, dy);
            setRotationSpeed(rotSpeed);
        }

        @Override
        public void preBatch() {
        }

        @Override
        public void preBatch(int unused) {
        }

        @Override
        public void postBatch() {
        }

        @Override
        public void render() {
        }
    }
}

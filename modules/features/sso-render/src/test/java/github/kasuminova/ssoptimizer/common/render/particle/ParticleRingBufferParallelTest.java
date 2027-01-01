package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.particle.GenericTextureParticle;
import com.fs.graphics.particle.NebulaParticle;
import com.fs.graphics.particle.NegativeParticle;
import com.fs.graphics.particle.SmokeParticle;
import com.fs.graphics.particle.SmoothParticle;
import com.fs.starfarer.combat.entities.ContrailParticle;
import com.fs.starfarer.loading.specs.EngineSlot;
import com.fs.starfarer.renderers.fx.DetailedSmokeParticle;
import github.kasuminova.stride.JobScheduler;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
                    parallel.beginParallelRead();
                    try {
                        scheduler.executeRanges(chunks, 1, (lo, hi) -> {
                            for (int c = lo; c < hi; c++) {
                                int start = c * chunkSize;
                                int end = Math.min(count, start + chunkSize);
                                parallel.advanceRange(start, end, dt);
                            }
                        });
                    } finally {
                        parallel.endParallelRead();
                    }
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

        ring.add(new TestParticle(3, 0.1f, 0, 0, 0), 2);
        assertFalse(ring.isAllKnownPureParticles());

        ring.advance(0.15f);
        assertEquals(1, ring.size());
        assertFalse(ring.isAllKnownPureParticles());

        ring.advance(1.0f);
        assertEquals(0, ring.size());
        assertTrue(ring.isAllKnownPureParticles());

        LinkedList<BaseParticle> list = new LinkedList<>();
        list.add(new TestParticle(4, 1.0f, 0, 0, 0));
        ring.loadFrom(list);
        assertFalse(ring.isAllKnownPureParticles());

        LinkedList<BaseParticle> drained = new LinkedList<>();
        ring.drainTo(drained);
        assertEquals(1, drained.size());
        assertTrue(ring.isAllKnownPureParticles());
    }

    @Test
    void concurrentAddsAcrossGrowAndEvictionNeverLeaveNullHoles() throws Exception {
        final int threads = 6;
        final int perThread = 2_000;
        final ParticleRingBuffer unlimited = new ParticleRingBuffer(4);
        final ParticleRingBuffer bounded = new ParticleRingBuffer(8);
        final int limit = 128;

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch startGate = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>(threads);
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                futures.add(pool.submit(() -> {
                    try {
                        startGate.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                    for (int i = 0; i < perThread; i++) {
                        int id = tid * perThread + i;
                        unlimited.add(new TestParticle(id, 10.0f, 1.0f, -1.0f, 0.0f), Integer.MAX_VALUE);
                        bounded.add(new TestParticle(id, 10.0f, 1.0f, -1.0f, 0.0f), limit);
                    }
                }));
            }
            startGate.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(threads * perThread, unlimited.size());
        assertEquals(unlimited.size(), unlimited.nonNullSlotCount());
        List<TestParticle> unlimitedItems = snapshotLinearSegments(unlimited);
        assertEquals(threads * perThread, unlimitedItems.size());
        for (TestParticle p : unlimitedItems) {
            assertNotNull(p);
        }

        assertEquals(limit, bounded.size());
        assertEquals(limit, bounded.nonNullSlotCount());
        List<TestParticle> boundedItems = snapshotLinearSegments(bounded);
        assertEquals(limit, boundedItems.size());
        for (TestParticle p : boundedItems) {
            assertNotNull(p);
        }
    }

    @Test
    void parallelReadLockIsolatesSliceReadsAndAdvanceRangeFromConcurrentWriters() throws Exception {
        final ParticleRingBuffer ring = new ParticleRingBuffer(16);
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicReference<Throwable> writerFailure = new AtomicReference<>();
        final AtomicReference<Throwable> readerFailure = new AtomicReference<>();

        int writerThreads = 3;
        ExecutorService writers = Executors.newFixedThreadPool(writerThreads);
        try (JobScheduler scheduler = JobScheduler.builder()
                .name("Test-ParticleRingReadWrite")
                .workerCount(4)
                .daemon(true)
                .build()) {
            List<Future<?>> futures = new ArrayList<>(writerThreads);
            for (int w = 0; w < writerThreads; w++) {
                final int wid = w;
                futures.add(writers.submit(() -> {
                    int seq = 0;
                    try {
                        while (running.get()) {
                            ring.add(new TestParticle(wid * 1_000_000 + seq++, 0.25f, 2.0f, 3.0f, 1.0f), 1024);
                        }
                    } catch (Throwable t) {
                        writerFailure.compareAndSet(null, t);
                    }
                }));
            }

            for (int frame = 0; frame < 60 && readerFailure.get() == null; frame++) {
                ring.beginParallelRead();
                try {
                    int count = ring.sizeUnlocked();
                    int chunks = (count + 63) / 64;
                    if (chunks > 0) {
                        scheduler.executeRanges(chunks, 1, (lo, hi) -> {
                            for (int c = lo; c < hi; c++) {
                                int start = c * 64;
                                int end = Math.min(count, start + 64);
                                ring.advanceRange(start, end, 0.05f);
                            }
                        });
                    }
                } catch (Throwable t) {
                    readerFailure.compareAndSet(null, t);
                } finally {
                    ring.endParallelRead();
                }
                ring.compactExpired();

                ring.beginParallelRead();
                try {
                    int count = ring.sizeUnlocked();
                    BaseParticle[] arr = ring.rawElements();
                    int head = ring.rawHead();
                    int cap = arr.length;
                    int chunks = (count + 63) / 64;
                    if (chunks > 0) {
                        scheduler.executeRanges(chunks, 1, (lo, hi) -> {
                            for (int c = lo; c < hi; c++) {
                                int start = c * 64;
                                int end = Math.min(count, start + 64);
                                int len = end - start;
                                int physStart = (head + start) & (cap - 1);
                                int firstLen = Math.min(len, cap - physStart);
                                for (int i = physStart; i < physStart + firstLen; i++) {
                                    BaseParticle p = arr[i];
                                    if (p == null) {
                                        throw new NullPointerException("null slot at first segment idx=" + i);
                                    }
                                    p.getX();
                                }
                                int secondLen = len - firstLen;
                                for (int i = 0; i < secondLen; i++) {
                                    BaseParticle p = arr[i];
                                    if (p == null) {
                                        throw new NullPointerException("null slot at second segment idx=" + i);
                                    }
                                    p.getX();
                                }
                            }
                        });
                    }
                } catch (Throwable t) {
                    readerFailure.compareAndSet(null, t);
                } finally {
                    ring.endParallelRead();
                }
            }

            running.set(false);
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            writers.shutdownNow();
        }

        assertNull(writerFailure.get(), () -> "writer failed: " + writerFailure.get());
        assertNull(readerFailure.get(), () -> "reader failed: " + readerFailure.get());
        assertEquals(ring.size(), ring.nonNullSlotCount());
    }

    @Test
    void rejectsNullsInAddLoadFromAndExposedListAdvance() {
        ParticleRingBuffer ring = new ParticleRingBuffer(4);
        ring.add(null, 8);
        assertTrue(ring.isEmpty());
        assertTrue(ring.isAllKnownPureParticles());

        TestParticle p1 = new TestParticle(1, 1.0f, 0, 0, 0);
        TestParticle p2 = new TestParticle(2, 1.0f, 0, 0, 0);
        ring.add(p1, 4);
        ring.add(null, 4);
        ring.add(p2, 4);
        assertEquals(2, ring.size());
        assertEquals(2, ring.nonNullSlotCount());
        assertEquals(1, ((TestParticle) ring.get(0)).id);
        assertEquals(2, ((TestParticle) ring.get(1)).id);

        LinkedList<BaseParticle> dirty = new LinkedList<>();
        dirty.add(null);
        dirty.add(new TestParticle(10, 1.0f, 0, 0, 0));
        dirty.add(null);
        dirty.add(new TestParticle(20, 0.05f, 0, 0, 0));
        dirty.add(null);
        ring.loadFrom(dirty);
        assertTrue(dirty.isEmpty());
        assertEquals(2, ring.size());
        assertEquals(2, ring.nonNullSlotCount());
        assertEquals(10, ((TestParticle) ring.get(0)).id);
        assertEquals(20, ((TestParticle) ring.get(1)).id);

        LinkedList<BaseParticle> exposed = new LinkedList<>();
        exposed.add(null);
        exposed.add(new TestParticle(30, 0.1f, 0, 0, 0));
        exposed.add(null);
        exposed.add(new TestParticle(40, 1.0f, 0, 0, 0));
        DynamicParticleGroupRenderHelper.advanceListInPlace(exposed, 0.2f);
        assertEquals(1, exposed.size());
        assertEquals(40, ((TestParticle) exposed.getFirst()).id);
    }

    @Test
    void snapshotAndGrowAcrossWrapPreserveLogicalOrder() {
        ParticleRingBuffer ring = new ParticleRingBuffer(4);
        for (int i = 0; i < 6; i++) {
            ring.add(new TestParticle(i, 5.0f, 0, 0, 0), 4);
        }
        assertTrue(ring.headIndex() > 0);

        ring.beginParallelRead();
        try {
            BaseParticle[] snap = ring.snapshotUnlocked();
            assertEquals(4, snap.length);
            for (int i = 0; i < 4; i++) {
                assertEquals(2 + i, ((TestParticle) snap[i]).id);
            }
        } finally {
            ring.endParallelRead();
        }

        ring.add(new TestParticle(6, 5.0f, 0, 0, 0), 16);
        assertEquals(5, ring.size());
        assertEquals(5, ring.nonNullSlotCount());
        for (int i = 0; i < 5; i++) {
            assertEquals(2 + i, ((TestParticle) ring.get(i)).id);
        }
    }

    @Test
    void customParticleReentrantAddDuringAdvancePreservesOrderAndEviction() {
        ParticleRingBuffer ring = new ParticleRingBuffer(4);
        TestParticle spawned = new TestParticle(100, 1.0f, 0, 0, 0);
        ring.add(new ReentrantAddParticle(1, 0.5f, () -> ring.add(spawned, 16)), 16);
        ring.add(new TestParticle(2, 0.05f, 0, 0, 0), 16);
        ring.add(new TestParticle(3, 1.0f, 0, 0, 0), 16);

        ring.advance(0.1f);
        assertEquals(3, ring.size());
        assertEquals(3, ring.nonNullSlotCount());
        assertEquals(1, ((TestParticle) ring.get(0)).id);
        assertEquals(3, ((TestParticle) ring.get(1)).id);
        assertEquals(100, ((TestParticle) ring.get(2)).id);
        assertEquals(0.0f, spawned.getAge(), 1e-6f);
        assertFalse(ring.isAllKnownPureParticles());

        ParticleRingBuffer wrapped = new ParticleRingBuffer(4);
        wrapped.add(new TestParticle(10, 1.0f, 0, 0, 0), 3);
        wrapped.add(new TestParticle(11, 1.0f, 0, 0, 0), 3);
        wrapped.add(new ReentrantAddParticle(12, 0.5f, () -> wrapped.add(new TestParticle(200, 1.0f, 0, 0, 0), 3)), 3);
        wrapped.add(new TestParticle(13, 0.05f, 0, 0, 0), 3);
        assertTrue(wrapped.headIndex() > 0);

        wrapped.advance(0.1f);
        assertEquals(2, wrapped.size());
        assertEquals(2, wrapped.nonNullSlotCount());
        assertEquals(12, ((TestParticle) wrapped.get(0)).id);
        assertEquals(200, ((TestParticle) wrapped.get(1)).id);
    }

    @Test
    void customParticleRetiringRingDuringAdvanceReturnsTrueWithoutDoubleAdvance() {
        ParticleRingBuffer ring = new ParticleRingBuffer(4);
        LinkedList<BaseParticle> drained = new LinkedList<>();
        AtomicInteger advanceCalls = new AtomicInteger();
        TestParticle first = new ReentrantAddParticle(1, 1.0f, () -> {
            advanceCalls.incrementAndGet();
            ring.drainAndRetire(drained);
        });
        TestParticle second = new ReentrantAddParticle(2, 1.0f, advanceCalls::incrementAndGet);
        ring.add(first, 8);
        ring.add(second, 8);

        assertTrue(ring.tryAdvance(0.25f));
        assertEquals(2, advanceCalls.get());
        assertEquals(0.25f, first.getAge(), 1e-6f);
        assertEquals(0.25f, second.getAge(), 1e-6f);
        assertEquals(2, drained.size());
        assertFalse(ring.tryAdvance(0.25f));
    }

    @Test
    void drainAndRetireNeverLosesParticlesUnderConcurrentTryAdd() throws Exception {
        final int threads = 4;
        final int perThread = 1_500;
        final ParticleRingBuffer ring = new ParticleRingBuffer(8);
        final AtomicInteger rejectedCount = new AtomicInteger();
        final LinkedList<BaseParticle> drained = new LinkedList<>();

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch startGate = new CountDownLatch(1);
            CountDownLatch midGate = new CountDownLatch(threads);
            List<Future<?>> futures = new ArrayList<>(threads);
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                futures.add(pool.submit(() -> {
                    try {
                        startGate.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                    for (int i = 0; i < perThread; i++) {
                        if (i == perThread / 3) {
                            midGate.countDown();
                        }
                        if (!ring.tryAdd(new TestParticle(tid * perThread + i, 5.0f, 0, 0, 0), Integer.MAX_VALUE)) {
                            rejectedCount.incrementAndGet();
                        }
                    }
                }));
            }
            startGate.countDown();
            midGate.await();
            ring.drainAndRetire(drained);
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(0, ring.size());
        assertEquals(-1, ring.sizeIfActive());
        assertFalse(ring.tryAdd(new TestParticle(999_999, 1.0f, 0, 0, 0), Integer.MAX_VALUE));
        assertFalse(ring.tryAdvance(0.1f));
        assertEquals(threads * perThread, drained.size() + rejectedCount.get());
    }

    @Test
    void knownPureClassWhitelistIsExactAndRejectsSubclassesAndNull() {
        assertFalse(ParticleRingBuffer.isKnownPureClass(null));
        assertFalse(ParticleRingBuffer.isKnownPureParticle(null));

        assertTrue(ParticleRingBuffer.isKnownPureClass(GenericTextureParticle.class));
        assertTrue(ParticleRingBuffer.isKnownPureClass(SmoothParticle.class));
        assertTrue(ParticleRingBuffer.isKnownPureClass(SmokeParticle.class));
        assertTrue(ParticleRingBuffer.isKnownPureClass(ContrailParticle.class));
        assertTrue(ParticleRingBuffer.isKnownPureClass(DetailedSmokeParticle.class));
        assertTrue(ParticleRingBuffer.isKnownPureClass(NegativeParticle.class));
        assertTrue(ParticleRingBuffer.isKnownPureClass(NebulaParticle.class));

        // 精确类比较：任何子类（含继承自已织入纯粒子类的第三方子类）必须判为未知。
        assertFalse(ParticleRingBuffer.isKnownPureClass(TestParticle.class));
        assertFalse(ParticleRingBuffer.isKnownPureClass(SmoothParticleSubclass.class));
        assertFalse(ParticleRingBuffer.isKnownPureClass(SmokeParticleSubclass.class));
        assertFalse(ParticleRingBuffer.isKnownPureClass(NegativeParticleSubclass.class));

        // 多次调用走同一 ClassValue 缓存路径，结果保持稳定。
        assertTrue(ParticleRingBuffer.isKnownPureClass(GenericTextureParticle.class));
        assertFalse(ParticleRingBuffer.isKnownPureClass(SmoothParticleSubclass.class));
    }

    private static class SmoothParticleSubclass extends SmoothParticle {
        SmoothParticleSubclass() {
            super(new java.awt.Color(255, 255, 255, 255), 4.0f);
        }
    }

    private static class SmokeParticleSubclass extends SmokeParticle {
        SmokeParticleSubclass() {
            super(new java.awt.Color(255, 255, 255, 255), 4.0f);
        }
    }

    private static class NegativeParticleSubclass extends NegativeParticle {
        NegativeParticleSubclass() {
            super(new java.awt.Color(255, 255, 255, 255), 4.0f);
        }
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

    private static class TestParticle extends BaseParticle {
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

    private static final class ReentrantAddParticle extends TestParticle {
        private final Runnable onAdvance;

        ReentrantAddParticle(int id, float maxAge, Runnable onAdvance) {
            super(id, maxAge, 0, 0, 0);
            this.onAdvance = onAdvance;
        }

        @Override
        public void advance(float amount) {
            super.advance(amount);
            onAdvance.run();
        }
    }
}

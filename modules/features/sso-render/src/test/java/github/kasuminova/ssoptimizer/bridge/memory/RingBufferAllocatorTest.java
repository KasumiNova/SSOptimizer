package github.kasuminova.ssoptimizer.bridge.memory;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RingBufferAllocatorTest {

    @Test
    void allocatesMonotonicallyWithinSegmentWithoutRedundantFencesAndSealsOnSegmentAdvance() {
        RingBufferAllocator<Integer> ring = new RingBufferAllocator<>(192, 3, 48);
        AtomicInteger fenceSeq = new AtomicInteger(1);
        List<Integer> waited = new ArrayList<>();

        // 同段内多次连续分配不触发任何 fence
        assertEquals(0, ring.allocate(30, fenceSeq::getAndIncrement, waited::add));
        assertEquals(48, ring.allocate(48, fenceSeq::getAndIncrement, waited::add));
        assertEquals(96, ring.allocate(48, fenceSeq::getAndIncrement, waited::add));
        assertEquals(144, ring.allocate(48, fenceSeq::getAndIncrement, waited::add));
        assertEquals(0, ring.currentSegment());
        assertEquals(1, fenceSeq.get());
        assertNull(ring.segmentFence(0));
        assertTrue(waited.isEmpty());

        // 段 0 已满，切入段 1 时实时为段 0 插入 fence 1
        assertEquals(192, ring.allocate(144, fenceSeq::getAndIncrement, waited::add));
        assertEquals(1, ring.currentSegment());
        assertEquals(1, ring.segmentFence(0));
        assertNull(ring.segmentFence(1));
        assertTrue(waited.isEmpty());

        // 段 1 剩余 48 B，请求 96 B 切入段 2 时为段 1 插入 fence 2
        assertEquals(384, ring.allocate(96, fenceSeq::getAndIncrement, waited::add));
        assertEquals(2, ring.currentSegment());
        assertEquals(2, ring.segmentFence(1));
        assertTrue(waited.isEmpty());

        // 段 2 剩余 96 B，请求 144 B 回绕回段 0：为段 2 插入 fence 3 并等待消费段 0 的 fence 1
        assertEquals(0, ring.allocate(144, fenceSeq::getAndIncrement, waited::add));
        assertEquals(0, ring.currentSegment());
        assertEquals(3, ring.segmentFence(2));
        assertEquals(List.of(1), waited);
        assertNull(ring.segmentFence(0));
    }

    @Test
    void sealsOutgoingSegmentImmediatelyWhenWrappingAcrossAllSegments() {
        RingBufferAllocator<Integer> ring = new RingBufferAllocator<>(96, 3, 48);
        AtomicInteger fenceSeq = new AtomicInteger(10);
        List<Integer> waited = new ArrayList<>();

        assertEquals(0, ring.allocate(96, fenceSeq::getAndIncrement, waited::add));
        assertEquals(0, ring.currentSegment());
        assertNull(ring.segmentFence(0));

        assertEquals(96, ring.allocate(96, fenceSeq::getAndIncrement, waited::add));
        assertEquals(1, ring.currentSegment());
        assertEquals(10, ring.segmentFence(0));
        assertTrue(waited.isEmpty());

        assertEquals(192, ring.allocate(96, fenceSeq::getAndIncrement, waited::add));
        assertEquals(2, ring.currentSegment());
        assertEquals(11, ring.segmentFence(1));
        assertTrue(waited.isEmpty());

        // 回绕回段 0：切出段 2 时插 fence 12，进入段 0 时必须等待并消费 fence 10
        assertEquals(0, ring.allocate(48, fenceSeq::getAndIncrement, waited::add));
        assertEquals(0, ring.currentSegment());
        assertEquals(12, ring.segmentFence(2));
        assertEquals(List.of(10), waited);
        assertNull(ring.segmentFence(0));

        // 继续回绕进入段 1：切出段 0 时插 fence 13，进入段 1 时等待并消费 fence 11
        assertEquals(96, ring.allocate(96, fenceSeq::getAndIncrement, waited::add));
        assertEquals(1, ring.currentSegment());
        assertEquals(13, ring.segmentFence(0));
        assertEquals(List.of(10, 11), waited);
        assertNull(ring.segmentFence(1));
    }

    @Test
    void returnsOverflowForOversizedAllocationAndResetsCleanly() {
        RingBufferAllocator<Integer> ring = new RingBufferAllocator<>(96, 3, 48);
        List<Integer> waited = new ArrayList<>();

        assertEquals(RingBufferAllocator.OVERFLOW,
                ring.allocate(97, () -> 1, waited::add));
        assertEquals(0, ring.allocate(96, () -> 1, waited::add));
        assertEquals(96, ring.allocate(48, () -> 99, waited::add));
        assertEquals(99, ring.segmentFence(0));

        ring.reset();
        assertEquals(0, ring.currentSegment());
        assertEquals(0, ring.writeOffset());
        assertNull(ring.segmentFence(0));
    }
}

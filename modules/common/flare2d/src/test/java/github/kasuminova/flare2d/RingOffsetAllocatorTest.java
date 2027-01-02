package github.kasuminova.flare2d;

import github.kasuminova.flare2d.memory.RingOffsetAllocator;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RingOffsetAllocatorTest {

    @Test
    void alignedAllocationAcrossSegmentsInsertsAndConsumesFencesOnWrap() {
        final RingOffsetAllocator<Long> allocator = new RingOffsetAllocator<>(128, 3);
        final AtomicLong fenceSeq = new AtomicLong(1L);
        final List<Long> created = new ArrayList<>();
        final List<Long> waited = new ArrayList<>();

        // 段 0 内按非 2 次幂步长（36 字节）连续对齐分配。
        final int off0 = allocator.allocate(36, 36, () -> {
            final long id = fenceSeq.getAndIncrement();
            created.add(id);
            return id;
        }, waited::add);
        assertEquals(0, off0);
        assertEquals(0, allocator.currentSegment());

        final int off1 = allocator.allocate(72, 36, () -> {
            final long id = fenceSeq.getAndIncrement();
            created.add(id);
            return id;
        }, waited::add);
        assertEquals(36, off1);
        assertEquals(108, allocator.cursorInSegment());
        assertTrue(created.isEmpty());
        assertTrue(waited.isEmpty());

        // 段 0 仅余 20 字节，请求 36 字节应封存段 0（插入 fence 1）并切入段 1（128 向上对齐到 36 的倍数 = 144）。
        final int off2 = allocator.allocate(36, 36, () -> {
            final long id = fenceSeq.getAndIncrement();
            created.add(id);
            return id;
        }, waited::add);
        assertEquals(144, off2);
        assertEquals(1, allocator.currentSegment());
        assertTrue(allocator.hasFence(0));
        assertEquals(List.of(1L), created);
        assertTrue(waited.isEmpty());

        // 切入段 2（插入 fence 2）。
        final int off3 = allocator.allocate(128, 16, () -> {
            final long id = fenceSeq.getAndIncrement();
            created.add(id);
            return id;
        }, waited::add);
        assertEquals(256, off3);
        assertEquals(2, allocator.currentSegment());
        assertEquals(List.of(1L, 2L), created);
        assertTrue(waited.isEmpty());

        // 回绕回段 0：封存段 2（插入 fence 3），并先等待消费段 0 的 fence 1。
        final int off4 = allocator.allocate(64, 16, () -> {
            final long id = fenceSeq.getAndIncrement();
            created.add(id);
            return id;
        }, waited::add);
        assertEquals(0, off4);
        assertEquals(0, allocator.currentSegment());
        assertFalse(allocator.hasFence(0));
        assertTrue(allocator.hasFence(1));
        assertTrue(allocator.hasFence(2));
        assertEquals(List.of(1L, 2L, 3L), created);
        assertEquals(List.of(1L), waited);

        // 带 disposer 的 reset 应释放剩余 fence 2 与 fence 3 并归零状态。
        final List<Long> disposed = new ArrayList<>();
        allocator.reset(disposed::add);
        assertEquals(List.of(2L, 3L), disposed);
        assertEquals(0, allocator.currentSegment());
        assertEquals(0, allocator.cursorInSegment());
        assertFalse(allocator.hasFence(1));
        assertFalse(allocator.hasFence(2));
    }

    @Test
    void returnsOverflowWithoutMutatingStateWhenExceedingSegmentCapacity() {
        final RingOffsetAllocator<Long> allocator = new RingOffsetAllocator<>(64, 2);
        final List<Long> created = new ArrayList<>();
        final List<Long> waited = new ArrayList<>();

        assertEquals(0, allocator.allocate(32, 16, () -> 1L, waited::add));
        assertEquals(0, allocator.currentSegment());
        assertEquals(32, allocator.cursorInSegment());

        // 请求 65 字节超过单段容量 64，返回 OVERFLOW 且不推进段或插 fence。
        final int overflow = allocator.allocate(65, 16, () -> {
            created.add(99L);
            return 99L;
        }, waited::add);
        assertEquals(RingOffsetAllocator.OVERFLOW, overflow);
        assertEquals(0, allocator.currentSegment());
        assertEquals(32, allocator.cursorInSegment());
        assertTrue(created.isEmpty());
        assertTrue(waited.isEmpty());

        // 请求在段 1 对齐后越界（段 1 范围 [64, 128)，对齐 48 -> 96，96 + 48 = 144 > 128），应返回 OVERFLOW。
        final int alignOverflow = allocator.allocate(48, 48, () -> {
            created.add(100L);
            return 100L;
        }, waited::add);
        assertEquals(RingOffsetAllocator.OVERFLOW, alignOverflow);
        assertEquals(0, allocator.currentSegment());
        assertEquals(32, allocator.cursorInSegment());
        assertTrue(created.isEmpty());

        // reset() 静默清空游标与全部 fence。
        allocator.sealCurrentSegment(() -> 7L, waited::add);
        assertTrue(allocator.hasFence(0));
        allocator.reset();
        assertEquals(0, allocator.currentSegment());
        assertEquals(0, allocator.cursorInSegment());
        assertFalse(allocator.hasFence(0));
    }

    @Test
    void abortsWithoutAdvancingCursorWhenFenceWaitTimesOut() {
        final RingOffsetAllocator<Long> allocator = new RingOffsetAllocator<>(64, 2);
        final AtomicLong fenceSeq = new AtomicLong(1L);

        assertEquals(0, allocator.tryAllocate(64, 16, fenceSeq::getAndIncrement, _ -> true));
        assertEquals(64, allocator.tryAllocate(64, 16, fenceSeq::getAndIncrement, _ -> true));
        assertTrue(allocator.hasFence(0));

        // 回绕回段 0 时等待超时：返回 WAIT_TIMED_OUT，不推进段 0 游标。
        final int timedOut = allocator.tryAllocate(32, 16, fenceSeq::getAndIncrement, _ -> false);
        assertEquals(RingOffsetAllocator.WAIT_TIMED_OUT, timedOut);
        assertEquals(0, allocator.currentSegment());
        assertEquals(0, allocator.cursorInSegment());
    }

}

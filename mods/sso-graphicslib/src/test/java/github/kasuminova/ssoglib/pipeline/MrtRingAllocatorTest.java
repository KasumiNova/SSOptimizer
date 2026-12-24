package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MrtRingAllocatorTest {

    @Test
    void wrapsAcrossThreeSegmentsWithFenceLifecycleAndAlignment() {
        MrtRingAllocator<Integer> ring = new MrtRingAllocator<>(240, 3, 80);
        AtomicInteger nextFence = new AtomicInteger(1);
        List<Integer> waited = new ArrayList<>();

        assertEquals(0, ring.allocate(80, nextFence::getAndIncrement, waited::add));
        assertEquals(80, ring.allocate(100, nextFence::getAndIncrement, waited::add)); // 对齐到 160
        // 段 0 满，切段 1（fence 1 插入段 0）
        assertEquals(240, ring.allocate(160, nextFence::getAndIncrement, waited::add));
        // 段 1 剩余 80，再分配 160 切段 2（fence 2 插入段 1）
        assertEquals(480, ring.allocate(160, nextFence::getAndIncrement, waited::add));
        assertEquals(0, waited.size());

        // 段 2 剩余 80，再分配 160 回绕到段 0，应等待并消费 fence 1
        assertEquals(0, ring.allocate(160, nextFence::getAndIncrement, waited::add));
        assertEquals(List.of(1), waited);

        // 超出单段大小返回 OVERFLOW
        assertEquals(MrtRingAllocator.OVERFLOW, ring.allocate(320, nextFence::getAndIncrement, waited::add));

        // clearFences 应清理剩余活跃 fence（段 1 的 fence 2 与段 2 的 fence 3）
        List<Integer> cleared = new ArrayList<>();
        ring.clearFences(cleared::add);
        assertEquals(List.of(2, 3), cleared);
    }
}

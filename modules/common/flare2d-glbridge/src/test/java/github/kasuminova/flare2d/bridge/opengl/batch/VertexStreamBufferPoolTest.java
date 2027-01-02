package github.kasuminova.flare2d.bridge.opengl.batch;

import org.jctools.queues.SpscArrayQueue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VertexStreamBufferPoolTest {

    @Test
    void acquireCreatesWhenEmptyAndReleaseEnablesReuse() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        byte[] first = pool.acquire(VertexStreamBufferPool.MIN_CAPACITY);
        assertEquals(VertexStreamBufferPool.MIN_CAPACITY, first.length, "空池新建按档位容量分配");
        assertEquals(0, pool.pooledBufferCount());
        pool.release(first);
        assertEquals(1, pool.pooledBufferCount());
        assertSame(first, pool.acquire(VertexStreamBufferPool.MIN_CAPACITY), "归还后再次借出必须复用同一缓冲");
        assertEquals(0, pool.pooledBufferCount());
    }

    @Test
    void requestRoundsUpToNextPowerOfTwoBucket() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        byte[] small = pool.acquire(VertexStreamBufferPool.MIN_CAPACITY);
        byte[] large = pool.acquire(VertexStreamBufferPool.MIN_CAPACITY + 1);
        assertEquals(VertexStreamBufferPool.MIN_CAPACITY * 2, large.length, "超出当前档容量应向上取整");
        assertTrue(large.length >= VertexStreamBufferPool.MIN_CAPACITY + 1);

        pool.release(small);
        pool.release(large);
        assertSame(small, pool.acquire(1));
        assertSame(large, pool.acquire(VertexStreamBufferPool.MIN_CAPACITY + 1));
    }

    @Test
    void emptyPoolAllocatesCapacityMeetingRequest() {
        for (int requested : new int[] {1, 511, 512, 513, 4096, 4097, 65536, 1000000}) {
            VertexStreamBufferPool pool = new VertexStreamBufferPool();
            byte[] buffer = pool.acquire(requested);
            assertTrue(buffer.length >= requested, "空池新建缓冲容量必须满足请求 " + requested);
        }
    }

    @Test
    void acquireLargerBucketDoesNotDrainOrDropSmallerBuckets() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        final int smallBucket = VertexStreamBufferPool.bucketIndexForCapacity(VertexStreamBufferPool.MIN_CAPACITY);
        final List<byte[]> smalls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            smalls.add(pool.acquire(VertexStreamBufferPool.MIN_CAPACITY));
        }
        for (byte[] small : smalls) {
            pool.release(small);
        }
        assertEquals(40, pool.pooledBufferCountForBucket(smallBucket));

        byte[] large = pool.acquire(VertexStreamBufferPool.MIN_CAPACITY * 8);
        assertEquals(VertexStreamBufferPool.MIN_CAPACITY * 8, large.length,
                "目标大桶为空时必须按目标档新建容量");
        assertEquals(40, pool.pooledBufferCountForBucket(smallBucket),
                "请求大桶绝不得抽干更小桶的全局库存");
        assertEquals(0, pool.droppedBufferCount(), "请求大桶不得导致小桶缓冲被丢弃");

        final int allocsBefore = pool.totalAllocations();
        for (int i = 0; i < 40; i++) {
            byte[] reused = pool.acquire(VertexStreamBufferPool.MIN_CAPACITY);
            assertEquals(VertexStreamBufferPool.MIN_CAPACITY, reused.length);
        }
        assertEquals(allocsBefore, pool.totalAllocations(), "原有小桶库存应被后续小请求零新建复用");
    }

    @Test
    void localPrefetchServesConsecutiveAcquiresWithoutNewAllocation() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        int batch = 32;
        for (int i = 0; i < batch; i++) {
            pool.release(new byte[VertexStreamBufferPool.MIN_CAPACITY]);
        }
        assertEquals(batch, pool.pooledBufferCount());
        int before = pool.totalAllocations();

        for (int i = 0; i < batch; i++) {
            byte[] buffer = pool.acquire(VertexStreamBufferPool.MIN_CAPACITY);
            assertEquals(VertexStreamBufferPool.MIN_CAPACITY, buffer.length);
        }
        assertEquals(0, pool.pooledBufferCount(), "32 个借出应全部覆盖预借栈与全局库存");
        assertEquals(before, pool.totalAllocations(), "预借栈命中时借出不得新建缓冲");
    }

    @Test
    void oversizedBufferIsNotPooledButReleasesSafely() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        byte[] huge = pool.acquire(VertexStreamBufferPool.MAX_CAPACITY + 1);
        assertTrue(huge.length >= VertexStreamBufferPool.MAX_CAPACITY + 1);
        pool.release(huge);
        assertEquals(0, pool.pooledBufferCount(), "超过池化上限的缓冲不应入池");
    }

    @Test
    void smallOrNonPowerOfTwoBufferIsNotPooled() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        pool.release(new byte[16]);
        pool.release(new byte[VertexStreamBufferPool.MIN_CAPACITY + 17]);
        assertEquals(0, pool.pooledBufferCount(), "低于最小档或非 2 的幂容量缓冲不应入池");
    }

    @Test
    void retentionIsBoundedByPeakDemandAndDoesNotGrowAcrossRounds() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        final int size = VertexStreamBufferPool.MIN_CAPACITY;
        final List<byte[]> held = new ArrayList<>();

        for (int i = 0; i < 200; i++) {
            held.add(pool.acquire(size));
        }
        for (byte[] buffer : held) {
            pool.release(buffer);
        }
        final int afterPeak = pool.pooledBufferCount();
        assertTrue(afterPeak <= 200 + VertexStreamBufferPool.RETENTION_SLACK,
                "高峰借还后池保留量应不超过 peak+slack，实际 " + afterPeak);

        for (int round = 0; round < 5; round++) {
            held.clear();
            for (int i = 0; i < 200; i++) {
                held.add(pool.acquire(size));
            }
            for (byte[] buffer : held) {
                pool.release(buffer);
            }
            assertTrue(pool.pooledBufferCount() <= 200 + VertexStreamBufferPool.RETENTION_SLACK,
                    "反复借还后保留量不得增长，round=" + round + " 实际 " + pool.pooledBufferCount());
        }
    }

    @Test
    void peakDecayDrainsExcessToBucketMinRetentionAndDropsOverflow() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        final int size = VertexStreamBufferPool.MIN_CAPACITY;
        final int bucket = VertexStreamBufferPool.bucketIndexForCapacity(size);
        final int minRetention = VertexStreamBufferPool.minRetentionForBucket(bucket);
        final int peakDemand = minRetention + 120;

        final List<byte[]> held = new ArrayList<>(peakDemand);
        for (int i = 0; i < peakDemand; i++) {
            held.add(pool.acquire(size));
        }
        for (byte[] buffer : held) {
            pool.release(buffer);
        }
        assertEquals(peakDemand, pool.pooledBufferCountForBucket(bucket));

        for (int i = 0; i < 64; i++) {
            pool.decayPeaksForTest();
        }
        assertEquals(minRetention, pool.pooledBufferCountForBucket(bucket),
                "峰值衰减后应保留该桶稳态下限，避免削空常用工作集");

        final long droppedBefore = pool.droppedBufferCount();
        pool.release(new byte[size]);
        assertEquals(minRetention, pool.pooledBufferCountForBucket(bucket),
                "超出当前保留上限的归还必须被丢弃");
        assertEquals(droppedBefore + 1, pool.droppedBufferCount(), "超限丢弃必须准确计数");
    }

    @Test
    void hardRetentionCapStrictlyDropsExcessBuffers() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        final int size = 256 * 1024;
        final int bucket = VertexStreamBufferPool.bucketIndexForCapacity(size);
        final int maxRetention = VertexStreamBufferPool.maxRetentionForBucket(bucket);
        final int burst = maxRetention + 32;

        final List<byte[]> held = new ArrayList<>(burst);
        for (int i = 0; i < burst; i++) {
            held.add(pool.acquire(size));
        }
        for (byte[] buffer : held) {
            pool.release(buffer);
        }

        assertEquals(maxRetention, pool.pooledBufferCountForBucket(bucket),
                "单桶库存必须严格受限于硬上限");
        assertEquals(burst - maxRetention, pool.droppedBufferCount(),
                "超出硬上限的缓冲必须全部丢弃并计数");
    }

    @Test
    void steadyStateRetentionMatchesDemandWithoutDrops() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        final int size = VertexStreamBufferPool.MIN_CAPACITY;
        final int demand = 40;
        final List<byte[]> held = new ArrayList<>();
        for (int round = 0; round < 10; round++) {
            held.clear();
            for (int i = 0; i < demand; i++) {
                held.add(pool.acquire(size));
            }
            for (byte[] buffer : held) {
                pool.release(buffer);
            }
        }
        assertTrue(pool.pooledBufferCount() <= demand + VertexStreamBufferPool.RETENTION_SLACK,
                "稳态保留量应不超过需求加余量，实际 " + pool.pooledBufferCount());
        assertEquals(0, pool.droppedBufferCount(), "稳态需求下不得丢弃重建");
    }

    @Test
    void acquireDrainsReturnInboxBeforeGlobalPool() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        SpscArrayQueue<byte[]> inbox = new SpscArrayQueue<>(VertexStreamBufferPool.RETURN_INBOX_CAPACITY);
        byte[] returned = new byte[VertexStreamBufferPool.MIN_CAPACITY];
        inbox.offer(returned);

        byte[] acquired = pool.acquire(VertexStreamBufferPool.MIN_CAPACITY, inbox);

        assertSame(returned, acquired, "SPSC inbox 返还的缓冲必须优先被借出");
        assertTrue(inbox.isEmpty(), "命中后 inbox 应为空");
        assertEquals(0, pool.totalAllocations(), "inbox 命中不得新建缓冲");
    }

    @Test
    void inboxHeadFastPathReturnsSingleBufferLeavingRestForNextAcquire() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        SpscArrayQueue<byte[]> inbox = new SpscArrayQueue<>(VertexStreamBufferPool.RETURN_INBOX_CAPACITY);
        byte[] first = new byte[VertexStreamBufferPool.MIN_CAPACITY * 4];
        byte[] second = new byte[VertexStreamBufferPool.MIN_CAPACITY * 4];
        inbox.offer(first);
        inbox.offer(second);

        assertSame(first, pool.acquire(VertexStreamBufferPool.MIN_CAPACITY * 4, inbox),
                "快路径必须返回 inbox 首元素");
        assertEquals(1, inbox.size(), "首元素命中时单次 poll，余量留给下次借出");
        assertSame(second, pool.acquire(VertexStreamBufferPool.MIN_CAPACITY * 4, inbox),
                "下次借出继续命中直还缓冲");
        assertEquals(0, pool.totalAllocations(), "快路径全程不得新建缓冲");
        assertEquals(0, pool.pooledBufferCount(), "快路径不得触碰全局池");
    }

    @Test
    void undersizedInboxHeadRoutesToLocalBucketAndServesSmallerRequest() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        SpscArrayQueue<byte[]> inbox = new SpscArrayQueue<>(VertexStreamBufferPool.RETURN_INBOX_CAPACITY);
        byte[] small = new byte[VertexStreamBufferPool.MIN_CAPACITY];
        inbox.offer(small);

        byte[] large = pool.acquire(VertexStreamBufferPool.MIN_CAPACITY * 8, inbox);
        assertEquals(VertexStreamBufferPool.MIN_CAPACITY * 8, large.length,
                "快路径未命中时必须按目标档位分配");
        assertTrue(inbox.isEmpty(), "未命中的 inbox 元素必须被分流到本地对应桶");

        assertSame(small, pool.acquire(VertexStreamBufferPool.MIN_CAPACITY, inbox),
                "分流到本地对应桶的小缓冲必须供小请求命中");
        assertEquals(1, pool.totalAllocations(), "仅目标大桶新建一次，小缓冲复用不再新建");
    }

    @Test
    void inboxOverflowFallsBackToGlobalPoolWhenLocalBucketFull() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        final int min = VertexStreamBufferPool.MIN_CAPACITY;
        final int smallBucket = VertexStreamBufferPool.bucketIndexForCapacity(min);
        final int localCap = VertexStreamBufferPool.localCapacityForBucket(smallBucket);
        SpscArrayQueue<byte[]> inbox = new SpscArrayQueue<>(VertexStreamBufferPool.RETURN_INBOX_CAPACITY);

        for (int i = 0; i < localCap + 2; i++) {
            assertTrue(inbox.offer(new byte[min]));
        }

        // 请求另一档位触发 inbox 全量分流，超出小桶本地容量的 2 个缓冲应回落全局池。
        pool.acquire(min * 2, inbox);

        assertTrue(inbox.isEmpty(), "分流后 inbox 应为空");
        assertEquals(2, pool.pooledBufferCountForBucket(smallBucket),
                "本地桶满时溢出的缓冲必须精准落回全局对应桶");
        assertEquals(0, pool.droppedBufferCount(), "未超全局保留上限时不得丢弃");
    }

    @Test
    void mixedMultiBucketChurnWithInboxHasZeroAllocationsAndZeroDropsInSteadyState() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        SpscArrayQueue<byte[]> inbox = new SpscArrayQueue<>(VertexStreamBufferPool.RETURN_INBOX_CAPACITY);
        final int[] sizes = {512, 4 * 1024, 16 * 1024, 64 * 1024, 256 * 1024};
        final int perBucketPerFrame = 8;

        // 预热各档位工作集。
        final List<byte[]> warmup = new ArrayList<>(sizes.length * perBucketPerFrame);
        for (int size : sizes) {
            for (int i = 0; i < perBucketPerFrame; i++) {
                warmup.add(pool.acquire(size, inbox));
            }
        }
        for (byte[] buf : warmup) {
            if (!inbox.offer(buf)) {
                pool.release(buf);
            }
        }

        final int allocsAfterWarmup = pool.totalAllocations();
        final Random rng = new Random(2026121105L);
        final List<byte[]> inFrame = new ArrayList<>(sizes.length * perBucketPerFrame);

        for (int frame = 0; frame < 300; frame++) {
            inFrame.clear();
            for (int i = 0; i < perBucketPerFrame; i++) {
                for (int size : sizes) {
                    byte[] buf = pool.acquire(size, inbox);
                    assertEquals(size, buf.length);
                    inFrame.add(buf);
                }
            }
            // 打乱归还顺序模拟渲染线程混装回流。
            for (int i = inFrame.size() - 1; i > 0; i--) {
                int j = rng.nextInt(i + 1);
                byte[] tmp = inFrame.get(i);
                inFrame.set(i, inFrame.get(j));
                inFrame.set(j, tmp);
            }
            for (byte[] buf : inFrame) {
                if (!inbox.offer(buf)) {
                    pool.release(buf);
                }
            }
        }

        assertEquals(allocsAfterWarmup, pool.totalAllocations(),
                "多尺寸稳态交替借还与混装归还期间不得发生二次新建");
        assertEquals(0, pool.droppedBufferCount(),
                "多尺寸稳态工作集内不得因跨桶驱逐导致缓冲丢弃");
    }

    @Test
    void crossThreadProducerConsumerStressMaintainsPoolInvariants() throws Exception {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        SpscArrayQueue<byte[]> inbox = new SpscArrayQueue<>(VertexStreamBufferPool.RETURN_INBOX_CAPACITY);
        ArrayBlockingQueue<byte[]> renderQueue = new ArrayBlockingQueue<>(512);
        AtomicBoolean producing = new AtomicBoolean(true);
        AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();

        Thread consumer = new Thread(() -> {
            try {
                while (producing.get() || !renderQueue.isEmpty()) {
                    byte[] data = renderQueue.poll();
                    if (data == null) {
                        Thread.yield();
                        continue;
                    }
                    if (!inbox.offer(data)) {
                        pool.release(data);
                    }
                }
            } catch (Throwable ex) {
                failure.compareAndSet(null, ex);
            }
        }, "buffer-pool-test-consumer");
        consumer.start();

        final int[] sizes = {512, 2048, 8192, 32768, 131072, 262144};
        final Random rng = new Random(2026121106L);
        try {
            for (int i = 0; i < 20_000; i++) {
                int req = sizes[rng.nextInt(sizes.length)];
                byte[] buf = pool.acquire(req, inbox);
                assertEquals(req, buf.length);
                renderQueue.put(buf);
            }
        } finally {
            producing.set(false);
            consumer.join(10_000L);
        }

        assertNull(failure.get(), () -> "跨线程借还出现异常: " + failure.get());
        long expectedBytes = 0L;
        for (int b = 0; b < VertexStreamBufferPool.BUCKET_COUNT; b++) {
            int pooled = pool.pooledBufferCountForBucket(b);
            assertTrue(pooled >= 0 && pooled <= VertexStreamBufferPool.maxRetentionForBucket(b),
                    "桶 " + b + " 全局库存越界: " + pooled);
            expectedBytes += (long) pooled * (VertexStreamBufferPool.MIN_CAPACITY << b);
        }
        assertEquals(expectedBytes, pool.pooledBytes(), "静止态总池化字节数必须与各桶库存精确相等");
        assertTrue(pool.pooledBytes() <= VertexStreamBufferPool.MAX_TOTAL_POOLED_BYTES);
    }

    @Test
    void highInFlight4KbBurstZeroDropsAndZeroReallocationsFromSecondRound() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        final int size = 4096;
        final int burst = 4000;
        final List<byte[]> held = new ArrayList<>(burst);

        for (int i = 0; i < burst; i++) {
            held.add(pool.acquire(size));
        }
        for (byte[] buf : held) {
            pool.release(buf);
        }
        final int allocsAfterFirstRound = pool.totalAllocations();
        assertEquals(0, pool.droppedBufferCount(), "4000 个 4KB 高并发工作集首轮归还不得丢弃");

        for (int round = 1; round < 5; round++) {
            held.clear();
            for (int i = 0; i < burst; i++) {
                held.add(pool.acquire(size));
            }
            for (byte[] buf : held) {
                pool.release(buf);
            }
        }
        assertEquals(allocsAfterFirstRound, pool.totalAllocations(), "第 2 轮起不得再发生新建分配");
        assertEquals(0, pool.droppedBufferCount(), "连续 5 轮高并发 4KB 借还不得丢弃");
    }

    @Test
    void globalTotalPooledBytesCapEnforcedAcrossBuckets() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        // 填充中大桶（单桶上限合计 144 MiB > 128 MiB），验证全局总字节硬帽生效。
        final int[] sizes = {
                64 * 1024, 128 * 1024, 256 * 1024, 512 * 1024,
                1024 * 1024, 2 * 1024 * 1024, 4 * 1024 * 1024,
                32 * 1024, 16 * 1024, 8 * 1024, 4 * 1024
        };
        for (int size : sizes) {
            int bucket = VertexStreamBufferPool.bucketIndexForCapacity(size);
            int count = VertexStreamBufferPool.maxRetentionForBucket(bucket);
            List<byte[]> held = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                held.add(pool.acquire(size));
            }
            for (byte[] buf : held) {
                pool.release(buf);
            }
        }

        assertTrue(pool.pooledBytes() <= VertexStreamBufferPool.MAX_TOTAL_POOLED_BYTES,
                "全池总字节数必须严格不超过 MAX_TOTAL_POOLED_BYTES，实际 " + pool.pooledBytes());
        assertTrue(pool.droppedBufferCount() > 0, "超过全局总字节硬帽的归还必须触发丢弃计数");

        long exactSum = 0L;
        for (int b = 0; b < VertexStreamBufferPool.BUCKET_COUNT; b++) {
            exactSum += (long) pool.pooledBufferCountForBucket(b) * (VertexStreamBufferPool.MIN_CAPACITY << b);
        }
        assertEquals(exactSum, pool.pooledBytes(), "静止态总字节计数器必须与池内各桶字节之和精确一致");
    }

    @Test
    void largeBucketsCannotCrowdOutPrimary4KbWorkingSet() {
        VertexStreamBufferPool pool = new VertexStreamBufferPool();
        final int[] largeSizes = {
                64 * 1024, 128 * 1024, 256 * 1024, 512 * 1024,
                1024 * 1024, 2 * 1024 * 1024, 4 * 1024 * 1024
        };
        for (int size : largeSizes) {
            int bucket = VertexStreamBufferPool.bucketIndexForCapacity(size);
            int count = VertexStreamBufferPool.maxRetentionForBucket(bucket) + 4;
            List<byte[]> held = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                held.add(pool.acquire(size));
            }
            for (byte[] buf : held) {
                pool.release(buf);
            }
        }
        assertEquals(16L * 1024 * 1024, pool.pooledBytes(),
                "全部大桶打满后总占用必须严格封顶在 16 MiB");

        final long dropsBefore4Kb = pool.droppedBufferCount();
        final int burst = 4000;
        final List<byte[]> held = new ArrayList<>(burst);
        for (int i = 0; i < burst; i++) {
            held.add(pool.acquire(4096));
        }
        for (byte[] buf : held) {
            pool.release(buf);
        }
        final int allocsAfterWarmup = pool.totalAllocations();
        assertEquals(dropsBefore4Kb, pool.droppedBufferCount(), "大桶满载时 4KB 主力工作集归还不得丢弃");

        for (int round = 1; round < 5; round++) {
            held.clear();
            for (int i = 0; i < burst; i++) {
                held.add(pool.acquire(4096));
            }
            for (byte[] buf : held) {
                pool.release(buf);
            }
        }
        assertEquals(allocsAfterWarmup, pool.totalAllocations(), "4KB 工作集第 2 轮起不得发生新建分配");
        assertEquals(dropsBefore4Kb, pool.droppedBufferCount(), "连续 5 轮 4KB 工作集借还不得触发任何丢弃");
    }

}

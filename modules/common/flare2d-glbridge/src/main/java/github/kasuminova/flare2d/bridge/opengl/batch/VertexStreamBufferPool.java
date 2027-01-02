package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.ssoptimizer.util.math.MathBits;
import org.apache.log4j.Logger;
import org.jctools.queues.MpmcUnboundedXaddArrayQueue;
import org.jctools.queues.SpscArrayQueue;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 按 2 的幂分桶的跨线程顶点流缓冲池。
 * 线程本地缓存按桶独立分栈以消除跨尺寸互相驱逐，全局池由每桶保底/上限与全局总字节上限共同约束。
 */
public final class VertexStreamBufferPool {

    public static final int  MIN_CAPACITY           = 512;
    public static final int  MAX_CAPACITY           = 4 * 1024 * 1024;
    public static final int  RETURN_INBOX_CAPACITY  = 2048;
    public static final int  RETENTION_SLACK        = 256;
    public static final long MAX_TOTAL_POOLED_BYTES = 128L * 1024 * 1024;

    private static final int PER_BUCKET_INITIAL_CAPACITY = 256;

    private static final int MAX_REFILL_BATCH = 256;

    private static final long PEAK_DECAY_INTERVAL_NANOS = 10_000_000_000L;
    private static final int  PEAK_DECAY_FACTOR_NUM     = 7;
    private static final int  PEAK_DECAY_FACTOR_DEN     = 8;

    private static final long DROP_LOG_INTERVAL_NANOS = 60_000_000_000L;
    private static final int  MAINTENANCE_MASK        = 0x3F;

    private static final Logger LOGGER = Logger.getLogger(VertexStreamBufferPool.class);

    private static final int MIN_SHIFT    = Integer.numberOfTrailingZeros(MIN_CAPACITY);
    public static final int  BUCKET_COUNT = Integer.numberOfTrailingZeros(MAX_CAPACITY) - MIN_SHIFT + 1;

    // 桶索引 0..13 依次对应 512B, 1KB, 2KB, 4KB, 8KB, 16KB, 32KB, 64KB, 128KB, 256KB, 512KB, 1MB, 2MB, 4MB。
    // 大桶（>= 64KB，桶 7..13）总保留上限合计精确 16 MiB，避免挤占 512B..32KB 主力工作集；
    // 全池总占用严格受 MAX_TOTAL_POOLED_BYTES（128 MiB）上限约束。
    private static final int[] LOCAL_CAPACITIES = {
            512, 512, 512, 512,
            256, 256, 64,
            16, 8, 4,
            2, 2, 1, 1
    };
    private static final int[] MIN_RETENTIONS   = {
            256, 256, 256, 512,
            256, 128, 64,
            16, 8, 4,
            2, 1, 1, 1
    };
    private static final int[] MAX_RETENTIONS   = {
            8192, 8192, 8192, 8192,
            4096, 2048, 1024,
            32, 16, 8,
            4, 2, 1, 1
    };

    @SuppressWarnings("unchecked")
    private final MpmcUnboundedXaddArrayQueue<byte[]>[] buckets = new MpmcUnboundedXaddArrayQueue[BUCKET_COUNT];

    private final AtomicInteger[] pooledCounts    = new AtomicInteger[BUCKET_COUNT];
    private final AtomicInteger[] inFlight        = new AtomicInteger[BUCKET_COUNT];
    private final AtomicInteger[] peakInFlight    = new AtomicInteger[BUCKET_COUNT];
    private final AtomicLong[]    lastDecayNanos  = new AtomicLong[BUCKET_COUNT];
    private final AtomicLong[]    droppedByBucket = new AtomicLong[BUCKET_COUNT];

    private final ThreadLocal<LocalBucketCache> fallbackLocal = ThreadLocal.withInitial(LocalBucketCache::new);

    private volatile @Nullable PrimaryCache primaryCache;

    private final AtomicLong    totalPooledBytes = new AtomicLong();
    private final AtomicInteger allocations      = new AtomicInteger();
    private final AtomicLong    droppedBuffers   = new AtomicLong();
    private final AtomicLong    droppedAtLastLog = new AtomicLong();
    private volatile long       lastDropLogNanos;
    private final AtomicInteger releaseCounter   = new AtomicInteger();

    public VertexStreamBufferPool() {
        final long initNanos = System.nanoTime();
        for (int i = 0; i < BUCKET_COUNT; i++) {
            buckets[i] = new MpmcUnboundedXaddArrayQueue<>(PER_BUCKET_INITIAL_CAPACITY);
            pooledCounts[i] = new AtomicInteger();
            inFlight[i] = new AtomicInteger();
            peakInFlight[i] = new AtomicInteger();
            lastDecayNanos[i] = new AtomicLong(initNanos);
            droppedByBucket[i] = new AtomicLong();
        }
    }

    public byte[] acquire(final int minCapacity) {
        return acquire(minCapacity, null);
    }

    /**
     * 返回容量不小于 minCapacity 的独占缓冲，inbox 可为 null。
     */
    public byte[] acquire(final int minCapacity, final @Nullable SpscArrayQueue<byte[]> inbox) {
        if (minCapacity > MAX_CAPACITY) {
            allocations.incrementAndGet();
            return new byte[capacityFor(minCapacity)];
        }

        final int bucket = bucketIndexFor(minCapacity);
        final int targetCapacity = capacityForBucket(bucket);
        final LocalBucketCache localCache = currentLocalCache();

        // L1：直接从当前线程目标桶栈 O(1) 弹出，避开跨线程内存屏障。
        final byte[] localHit = localCache.pop(bucket);
        if (localHit != null) {
            return localHit;
        }

        // L2：目标桶本地为空时检查来源线程 SPSC 归还队列。
        if (inbox != null) {
            final byte[] head = inbox.poll();
            if (head != null) {
                if (head.length == targetCapacity) {
                    return head;
                }
                routeReturnedToLocalOrGlobal(localCache, head);
                byte[] matched = null;
                byte[] returned;
                while ((returned = inbox.poll()) != null) {
                    if (matched == null && returned.length == targetCapacity) {
                        matched = returned;
                    } else {
                        routeReturnedToLocalOrGlobal(localCache, returned);
                    }
                }
                if (matched != null) {
                    return matched;
                }
            }
        }

        // L3：仅从全局目标桶批量补货，整批合并扣减全局计数以减少跨核原子竞争。
        final byte[] globalHit = pollFromGlobalBucketBatch(bucket, targetCapacity, localCache);
        if (globalHit != null) {
            return globalHit;
        }

        // L4：新建目标档位缓冲。
        allocations.incrementAndGet();
        final byte[] created = new byte[targetCapacity];
        trackBorrow(bucket);
        return created;
    }

    /**
     * 只能归还借自本池的同一数组；优先放回当前线程 L1 桶栈避免原子竞争，满时归还全局池。
     */
    public void releaseLocal(final byte[] buffer) {
        final int capacity = buffer.length;
        if (!isPoolableCapacity(capacity)) {
            return;
        }
        final int bucket = exactBucketIndex(capacity);
        if (currentLocalCache().push(bucket, buffer)) {
            return;
        }
        release(buffer);
    }

    /**
     * 只能归还借自本池的同一数组；超出保留上限、总字节上限或非标准档位的缓冲被丢弃。
     */
    public void release(final byte[] buffer) {
        final int capacity = buffer.length;
        if (!isPoolableCapacity(capacity)) {
            return;
        }
        final int bucket = exactBucketIndex(capacity);
        decrementInFlight(bucket);
        if ((releaseCounter.incrementAndGet() & MAINTENANCE_MASK) == 0) {
            final long now = System.nanoTime();
            maintainBucket(bucket, now);
            maybeLogDrops(now);
        }
        final int limit = retentionLimit(bucket);
        if (!tryOfferToGlobalBucket(bucket, buffer, limit)) {
            recordDrop(bucket);
        }
    }

    public int totalAllocations() {
        return allocations.get();
    }

    public long droppedBufferCount() {
        return droppedBuffers.get();
    }

    public int pooledBufferCount() {
        int total = 0;
        for (int i = 0; i < BUCKET_COUNT; i++) {
            total += pooledCounts[i].get();
        }
        return total;
    }

    public int pooledBufferCountForBucket(final int bucket) {
        return pooledCounts[bucket].get();
    }

    public long pooledBytes() {
        return totalPooledBytes.get();
    }

    public void decayPeaksForTest() {
        final long now = System.nanoTime();
        for (int i = 0; i < BUCKET_COUNT; i++) {
            lastDecayNanos[i].set(now - PEAK_DECAY_INTERVAL_NANOS - 1L);
            maintainBucket(i, now);
        }
    }

    public static int localCapacityForBucket(final int bucket) {
        return LOCAL_CAPACITIES[bucket];
    }

    public static int minRetentionForBucket(final int bucket) {
        return MIN_RETENTIONS[bucket];
    }

    public static int maxRetentionForBucket(final int bucket) {
        return MAX_RETENTIONS[bucket];
    }

    public static int bucketIndexForCapacity(final int bytes) {
        return bucketIndexFor(bytes);
    }

    private void routeReturnedToLocalOrGlobal(final LocalBucketCache localCache, final byte[] returned) {
        final int len = returned.length;
        if (!isPoolableCapacity(len)) {
            return;
        }
        final int actualBucket = exactBucketIndex(len);
        if (!localCache.push(actualBucket, returned)) {
            release(returned);
        }
    }

    private LocalBucketCache currentLocalCache() {
        final Thread current = Thread.currentThread();
        final PrimaryCache primary = primaryCache;
        if (primary != null) {
            if (primary.thread == current) {
                return primary.cache;
            }
            return fallbackLocal.get();
        }
        return bindPrimaryOrFallback(current);
    }

    private LocalBucketCache bindPrimaryOrFallback(final Thread current) {
        synchronized (this) {
            PrimaryCache primary = primaryCache;
            if (primary == null) {
                primary = new PrimaryCache(current, new LocalBucketCache());
                primaryCache = primary;
                return primary.cache;
            }
            if (primary.thread == current) {
                return primary.cache;
            }
        }
        return fallbackLocal.get();
    }

    private void trackBorrow(final int bucket) {
        final int cur = inFlight[bucket].incrementAndGet();
        updatePeak(bucket, cur);
    }

    private void trackBorrowBatch(final int bucket, final int count) {
        final int cur = inFlight[bucket].addAndGet(count);
        updatePeak(bucket, cur);
    }

    private void updatePeak(final int bucket, final int currentInFlight) {
        final AtomicInteger peak = peakInFlight[bucket];
        int prev = peak.get();
        while (currentInFlight > prev && !peak.compareAndSet(prev, currentInFlight)) {
            prev = peak.get();
        }
    }

    private void decrementInFlight(final int bucket) {
        final AtomicInteger counter = inFlight[bucket];
        while (true) {
            final int cur = counter.get();
            if (cur <= 0) {
                return;
            }
            if (counter.compareAndSet(cur, cur - 1)) {
                return;
            }
        }
    }

    private int retentionLimit(final int bucket) {
        final int target = Math.max(MIN_RETENTIONS[bucket], peakInFlight[bucket].get() + RETENTION_SLACK);
        return Math.min(MAX_RETENTIONS[bucket], target);
    }

    private boolean tryOfferToGlobalBucket(final int bucket, final byte[] buffer, final int limit) {
        final AtomicInteger count = pooledCounts[bucket];
        while (true) {
            final int cur = count.get();
            if (cur >= limit) {
                return false;
            }
            if (count.compareAndSet(cur, cur + 1)) {
                break;
            }
        }
        final long bytes = buffer.length;
        while (true) {
            final long curBytes = totalPooledBytes.get();
            if (curBytes + bytes > MAX_TOTAL_POOLED_BYTES) {
                count.decrementAndGet();
                return false;
            }
            if (totalPooledBytes.compareAndSet(curBytes, curBytes + bytes)) {
                buckets[bucket].offer(buffer);
                return true;
            }
        }
    }

    private byte @Nullable [] pollFromGlobalBucketBatch(final int bucket, final int targetCapacity,
                                                        final LocalBucketCache localCache) {
        final AtomicInteger bucketCount = pooledCounts[bucket];
        if (bucketCount.get() == 0) {
            return null;
        }
        final MpmcUnboundedXaddArrayQueue<byte[]> queue = buckets[bucket];
        final byte[] first = queue.poll();
        if (first == null) {
            return null;
        }
        int polled = 1;
        int borrowed = 1;
        byte[] overflow = null;
        final int refillTarget = Math.max(1, Math.min(LOCAL_CAPACITIES[bucket] >>> 1, MAX_REFILL_BATCH));
        while (borrowed < refillTarget) {
            final byte[] extra = queue.poll();
            if (extra == null) {
                break;
            }
            polled++;
            if (localCache.push(bucket, extra)) {
                borrowed++;
            } else {
                overflow = extra;
                break;
            }
        }
        bucketCount.addAndGet(-polled);
        totalPooledBytes.addAndGet(-(long) polled * targetCapacity);
        trackBorrowBatch(bucket, borrowed);
        if (overflow != null) {
            inFlight[bucket].incrementAndGet();
            release(overflow);
        }
        return first;
    }

    private byte @Nullable [] pollFromGlobalBucket(final int bucket) {
        if (pooledCounts[bucket].get() == 0) {
            return null;
        }
        final byte[] buffer = buckets[bucket].poll();
        if (buffer != null) {
            pooledCounts[bucket].decrementAndGet();
            totalPooledBytes.addAndGet(-buffer.length);
        }
        return buffer;
    }

    private void recordDrop(final int bucket) {
        droppedBuffers.incrementAndGet();
        droppedByBucket[bucket].incrementAndGet();
    }

    /**
     * 按时间温和衰减峰值并排空超出保留上限的库存。
     */
    private void maintainBucket(final int bucket, final long now) {
        final long prevDecay = lastDecayNanos[bucket].get();
        if (now - prevDecay >= PEAK_DECAY_INTERVAL_NANOS
                && lastDecayNanos[bucket].compareAndSet(prevDecay, now)) {
            final int cur = inFlight[bucket].get();
            final int peak = peakInFlight[bucket].get();
            final int decayed = Math.max(cur, peak * PEAK_DECAY_FACTOR_NUM / PEAK_DECAY_FACTOR_DEN);
            peakInFlight[bucket].set(decayed);
        }
        final int limit = retentionLimit(bucket);
        while (pooledCounts[bucket].get() > limit) {
            if (pollFromGlobalBucket(bucket) == null) {
                break;
            }
            recordDrop(bucket);
        }
    }

    private void maybeLogDrops(final long now) {
        if (now - lastDropLogNanos < DROP_LOG_INTERVAL_NANOS) {
            return;
        }
        lastDropLogNanos = now;
        final long total = droppedBuffers.get();
        final long sinceLast = total - droppedAtLastLog.getAndSet(total);
        if (sinceLast > 0) {
            int topBucket = 0;
            long topDrops = 0L;
            for (int i = 0; i < BUCKET_COUNT; i++) {
                final long bucketDrops = droppedByBucket[i].getAndSet(0L);
                if (bucketDrops > topDrops) {
                    topDrops = bucketDrops;
                    topBucket = i;
                }
            }
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug(String.format(
                        "[SSOptimizer] VertexStreamBufferPool 丢弃 %d 个缓冲（累计 %d，累计新建 %d，pooledMiB=%.1f，"
                                + "主要丢弃桶=%dB 丢弃=%d peak=%d pooled=%d）",
                        sinceLast, total, allocations.get(),
                        totalPooledBytes.get() / (1024.0 * 1024.0),
                        capacityForBucket(topBucket), topDrops,
                        peakInFlight[topBucket].get(), pooledCounts[topBucket].get()));
            }
        }
    }

    private static boolean isPoolableCapacity(final int capacity) {
        return capacity >= MIN_CAPACITY
                && capacity <= MAX_CAPACITY
                && (capacity & (capacity - 1)) == 0;
    }

    private static int capacityFor(final int bytes) {
        return MathBits.nextPowerOfTwo(Math.max(MIN_CAPACITY, bytes));
    }

    private static int capacityForBucket(final int bucket) {
        return MIN_CAPACITY << bucket;
    }

    private static int bucketIndexFor(final int bytes) {
        return Integer.numberOfTrailingZeros(capacityFor(bytes)) - MIN_SHIFT;
    }

    private static int exactBucketIndex(final int exactPowerOfTwoCapacity) {
        return Integer.numberOfTrailingZeros(exactPowerOfTwoCapacity) - MIN_SHIFT;
    }

    private record PrimaryCache(Thread thread, LocalBucketCache cache) {
    }

    private static final class LocalBucketCache {

        private final byte[] @Nullable [] @Nullable [] stacks = new byte[BUCKET_COUNT][][];

        private final int[] sizes = new int[BUCKET_COUNT];

        public byte @Nullable [] pop(final int bucket) {
            final int size = sizes[bucket];
            if (size == 0) {
                return null;
            }
            final byte[] @Nullable [] stack = Objects.requireNonNull(stacks[bucket]);
            final int next = size - 1;
            final byte[] buffer = stack[next];
            stack[next] = null;
            sizes[bucket] = next;
            return buffer;
        }

        public boolean push(final int bucket, final byte[] buffer) {
            byte[] @Nullable [] stack = stacks[bucket];
            if (stack == null) {
                stack = new byte[LOCAL_CAPACITIES[bucket]][];
                stacks[bucket] = stack;
            }
            final int size = sizes[bucket];
            if (size == stack.length) {
                return false;
            }
            stack[size] = buffer;
            sizes[bucket] = size + 1;
            return true;
        }

    }

}

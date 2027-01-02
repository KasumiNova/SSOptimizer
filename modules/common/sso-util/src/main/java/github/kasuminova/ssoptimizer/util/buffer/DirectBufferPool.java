package github.kasuminova.ssoptimizer.util.buffer;

import github.kasuminova.ssoptimizer.util.math.MathBits;
import org.jspecify.annotations.Nullable;

import java.lang.foreign.Arena;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 全仓统一的确定性堆外直接内存池，按 2 的幂分桶并以 LIFO 栈复用原生内存块。
 *
 * <p>游戏运行期通过 {@link #installNativeAllocator(NativeBufferAllocator)} 接入基于 LWJGL {@code MemoryUtil} 的
 * 无会话原生分配器（避免 {@code Arena} 与无会话直接缓冲区混用引起 {@code MemorySession} 多态检查）；
 * 未安装自定义分配器时（如纯单元测试环境）使用 JDK 25 {@link Arena#ofShared()}。
 *
 * <p>热路径借还优先从桶栈顶复用已有原生内存块，无节点分配且无系统调用；
 * 当归还块超出单桶上限、超出全局缓存上限或大于 {@link #MAX_POOLED_CAPACITY} 时，
 * 立即通过对应分配器的 {@code free()} 或 {@link Arena#close()} 将原生内存同步归还操作系统，避免废弃直接缓冲区堆积等待 GC Cleaner。
 */
public final class DirectBufferPool {

    public static final int MIN_CAPACITY        = 256;
    public static final int MAX_POOLED_CAPACITY = 16 * 1024 * 1024;

    public static final long DEFAULT_MAX_POOLED_BYTES = 64L * 1024L * 1024L;

    private static final long NATIVE_ALIGNMENT = 64L;
    private static final int  MIN_SHIFT        = Integer.numberOfTrailingZeros(MIN_CAPACITY);
    private static final int  BUCKET_COUNT     = Integer.numberOfTrailingZeros(MAX_POOLED_CAPACITY) - MIN_SHIFT + 1;
    static final int[]        BUCKET_LIMITS    = {
            2048, 1024, 512, 256, 128,
            64, 64, 64,
            32, 32, 32,
            16, 16,
            8, 4, 2, 1
    };

    static {
        if (BUCKET_LIMITS.length != BUCKET_COUNT) {
            throw new AssertionError("BUCKET_LIMITS 长度必须等于 BUCKET_COUNT: "
                    + BUCKET_LIMITS.length + " != " + BUCKET_COUNT);
        }
    }

    private static final DirectBufferPool GLOBAL = new DirectBufferPool(DEFAULT_MAX_POOLED_BYTES);

    private static volatile @Nullable NativeBufferAllocator installedAllocator;

    private static final AtomicLong PERMANENT_BYTES        = new AtomicLong();
    private static final AtomicLong PERMANENT_BLOCKS       = new AtomicLong();
    private static final AtomicLong GC_MANAGED_BYTES       = new AtomicLong();
    private static final AtomicLong GC_MANAGED_ALLOCATIONS = new AtomicLong();

    private final long          maxPooledBytes;
    private final BucketStack[] buckets;
    private final AtomicLong    pooledBytes      = new AtomicLong();
    private final AtomicInteger pooledBlocks     = new AtomicInteger();
    private final AtomicLong    liveNativeBytes  = new AtomicLong();
    private final AtomicLong    liveBlocks       = new AtomicLong();
    private final AtomicLong    borrowedBytes    = new AtomicLong();
    private final AtomicLong    borrowedBlocks   = new AtomicLong();
    private final AtomicLong    totalAllocations = new AtomicLong();
    private final AtomicLong    totalFrees       = new AtomicLong();
    private final AtomicLong    overflowFrees    = new AtomicLong();

    public DirectBufferPool() {
        this(DEFAULT_MAX_POOLED_BYTES);
    }

    public DirectBufferPool(final long maxPooledBytes) {
        if (maxPooledBytes < 0L) {
            throw new IllegalArgumentException("maxPooledBytes 不能为负数: " + maxPooledBytes);
        }
        this.maxPooledBytes = maxPooledBytes;
        this.buckets = new BucketStack[BUCKET_COUNT];
        for (int i = 0; i < BUCKET_COUNT; i++) {
            this.buckets[i] = new BucketStack(BUCKET_LIMITS[i]);
        }
    }

    /**
     * 返回全局共享的确定性直接内存池实例。
     */
    public static DirectBufferPool global() {
        return GLOBAL;
    }

    /**
     * 安装全局底层原生分配器（例如运行期的 LWJGL {@code MemoryUtil} 实现）。
     * 已通过旧分配策略借出或池化的块会继续按原策略释放，不会混用释放路径。
     */
    public static void installNativeAllocator(final NativeBufferAllocator allocator) {
        installedAllocator = Objects.requireNonNull(allocator, "allocator");
    }

    /**
     * 仅供测试清理或替换自定义底层原生分配器；传 {@code null} 恢复默认 {@code Arena} 实现。
     */
    static void resetNativeAllocatorForTest(final @Nullable NativeBufferAllocator allocator) {
        installedAllocator = allocator;
    }

    /**
     * 分配一块进程级常驻的直接缓冲区（整个进程生命周期内不释放）。
     * 仅限静态单例极小缓冲（如线程私有单元素查询缓冲或固定矩阵上传缓冲），禁止在帧循环或短生命周期对象中调用。
     */
    public static ByteBuffer allocatePermanent(final int bytes) {
        if (bytes <= 0) {
            throw new IllegalArgumentException("bytes 必须为正整数: " + bytes);
        }
        final NativeBufferAllocator allocator = installedAllocator;
        final ByteBuffer buf = allocator != null
                ? Objects.requireNonNull(allocator.allocate(bytes, NATIVE_ALIGNMENT), "allocator.allocate")
                        .order(ByteOrder.nativeOrder())
                : Arena.global().allocate(bytes, NATIVE_ALIGNMENT).asByteBuffer().order(ByteOrder.nativeOrder());
        PERMANENT_BYTES.addAndGet(bytes);
        PERMANENT_BLOCKS.incrementAndGet();
        return buf;
    }

    public static long permanentBytes() {
        return PERMANENT_BYTES.get();
    }

    public static long permanentBlockCount() {
        return PERMANENT_BLOCKS.get();
    }

    /**
     * 分配一块由 GC 自动回收的直接缓冲区。
     * 仅限必须把裸 {@link ByteBuffer} 交出给无法执行 {@code close()} 的原版游戏 API 或跨模块只读回调的冷路径边界使用，
     * 严禁在每帧渲染热路径调用。
     *
     * <p>已安装无会话原生分配器时使用标准 {@link ByteBuffer#allocateDirect(int)}，
     * 避免在进程内引入 {@code Arena.ofAuto()} 的 {@code ImplicitSession} 污染 {@code DirectByteBuffer} 类型剖面。
     */
    public static ByteBuffer allocateGcManaged(final int bytes) {
        if (bytes <= 0) {
            throw new IllegalArgumentException("bytes 必须为正整数: " + bytes);
        }
        final ByteBuffer buf = installedAllocator != null
                ? ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
                : Arena.ofAuto().allocate(bytes, NATIVE_ALIGNMENT).asByteBuffer().order(ByteOrder.nativeOrder());
        GC_MANAGED_BYTES.addAndGet(bytes);
        GC_MANAGED_ALLOCATIONS.incrementAndGet();
        return buf;
    }

    public static long gcManagedBytes() {
        return GC_MANAGED_BYTES.get();
    }

    public static long gcManagedAllocationCount() {
        return GC_MANAGED_ALLOCATIONS.get();
    }

    /**
     * 借出一份容量不小于 {@code bytes} 的直接缓冲区租约，返回前缓冲区已重置为 {@code position=0, limit=capacity} 且为本机字节序。
     */
    public DirectBufferLease borrow(final int bytes) {
        if (bytes < 0) {
            throw new IllegalArgumentException("bytes 不能为负数: " + bytes);
        }
        final int requested = Math.max(bytes, 1);
        final NativeBlock block;
        if (requested > MAX_POOLED_CAPACITY) {
            block = allocateBlock(requested, -1);
        } else {
            final int bucketIndex = bucketIndexFor(requested);
            final NativeBlock reused = buckets[bucketIndex].pop();
            if (reused != null) {
                pooledBlocks.decrementAndGet();
                pooledBytes.addAndGet(-reused.capacity);
                block = reused;
            } else {
                block = allocateBlock(MIN_CAPACITY << bucketIndex, bucketIndex);
            }
        }
        block.buffer.clear().order(ByteOrder.nativeOrder());
        borrowedBlocks.incrementAndGet();
        borrowedBytes.addAndGet(block.capacity);
        return new LeaseImpl(this, block);
    }

    /**
     * 释放当前池中全部空闲缓存块，立即将原生内存归还操作系统。
     */
    public void drainIdle() {
        for (final BucketStack stack : buckets) {
            NativeBlock block;
            while ((block = stack.pop()) != null) {
                pooledBlocks.decrementAndGet();
                pooledBytes.addAndGet(-block.capacity);
                freeBlock(block, false);
            }
        }
    }

    public long liveNativeBytes() {
        return liveNativeBytes.get();
    }

    public long liveBlockCount() {
        return liveBlocks.get();
    }

    public long borrowedBytes() {
        return borrowedBytes.get();
    }

    public long borrowedBlockCount() {
        return borrowedBlocks.get();
    }

    public long pooledBytes() {
        return pooledBytes.get();
    }

    public int pooledBlockCount() {
        return pooledBlocks.get();
    }

    public long totalAllocations() {
        return totalAllocations.get();
    }

    public long totalFrees() {
        return totalFrees.get();
    }

    public long overflowFrees() {
        return overflowFrees.get();
    }

    @SuppressWarnings("MustBeClosedChecker")
    private NativeBlock allocateBlock(final int capacity, final int bucketIndex) {
        final NativeBufferAllocator allocator = installedAllocator;
        if (allocator != null) {
            final ByteBuffer buffer = Objects.requireNonNull(
                    allocator.allocate(capacity, NATIVE_ALIGNMENT), "allocator.allocate").order(ByteOrder.nativeOrder());
            totalAllocations.incrementAndGet();
            liveBlocks.incrementAndGet();
            liveNativeBytes.addAndGet(capacity);
            return new NativeBlock(null, allocator, buffer, capacity, bucketIndex);
        }
        final Arena arena = Arena.ofShared();
        try {
            final ByteBuffer buffer = arena.allocate(capacity, NATIVE_ALIGNMENT)
                    .asByteBuffer()
                    .order(ByteOrder.nativeOrder());
            totalAllocations.incrementAndGet();
            liveBlocks.incrementAndGet();
            liveNativeBytes.addAndGet(capacity);
            return new NativeBlock(arena, null, buffer, capacity, bucketIndex);
        } catch (RuntimeException | Error e) {
            arena.close();
            throw e;
        }
    }

    private void releaseBlock(final NativeBlock block) {
        borrowedBlocks.decrementAndGet();
        borrowedBytes.addAndGet(-block.capacity);

        if (block.bucketIndex >= 0 && tryReservePooledBytes(block.capacity)) {
            block.buffer.clear().order(ByteOrder.nativeOrder());
            pooledBlocks.incrementAndGet();
            if (buckets[block.bucketIndex].push(block)) {
                return;
            }
            pooledBlocks.decrementAndGet();
            pooledBytes.addAndGet(-block.capacity);
        }
        freeBlock(block, true);
    }

    private void freeBlock(final NativeBlock block, final boolean overflow) {
        if (block.allocator != null) {
            block.allocator.free(block.buffer);
        } else if (block.arena != null) {
            block.arena.close();
        }
        liveBlocks.decrementAndGet();
        liveNativeBytes.addAndGet(-block.capacity);
        totalFrees.incrementAndGet();
        if (overflow) {
            overflowFrees.incrementAndGet();
        }
    }

    private boolean tryReservePooledBytes(final int capacity) {
        if (maxPooledBytes <= 0L) {
            return false;
        }
        while (true) {
            final long current = pooledBytes.get();
            final long next = current + capacity;
            if (next > maxPooledBytes) {
                return false;
            }
            if (pooledBytes.compareAndSet(current, next)) {
                return true;
            }
        }
    }

    static int bucketIndexFor(final int bytes) {
        return Math.max(MathBits.ceilLog2(bytes) - MIN_SHIFT, 0);
    }

    private static final class NativeBlock {

        final @Nullable Arena arena;

        final @Nullable NativeBufferAllocator allocator;

        final ByteBuffer buffer;
        final int        capacity;
        final int        bucketIndex;

        NativeBlock(final @Nullable Arena arena,
                    final @Nullable NativeBufferAllocator allocator,
                    final ByteBuffer buffer,
                    final int capacity,
                    final int bucketIndex) {
            this.arena = arena;
            this.allocator = allocator;
            this.buffer = buffer;
            this.capacity = capacity;
            this.bucketIndex = bucketIndex;
        }

    }

    private static final class BucketStack {

        private final @Nullable NativeBlock[] slots;

        private int top;

        BucketStack(final int capacity) {
            this.slots = new @Nullable NativeBlock[capacity];
        }

        synchronized @Nullable NativeBlock pop() {
            if (top == 0) {
                return null;
            }
            final int idx = --top;
            final NativeBlock block = slots[idx];
            slots[idx] = null;
            return block;
        }

        synchronized boolean push(final NativeBlock block) {
            if (top >= slots.length) {
                return false;
            }
            slots[top++] = block;
            return true;
        }

    }

    private static final class LeaseImpl implements DirectBufferLease {

        private static final VarHandle CLOSED_HANDLE;

        static {
            try {
                CLOSED_HANDLE = MethodHandles.lookup().findVarHandle(LeaseImpl.class, "closed", int.class);
            } catch (final ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private final DirectBufferPool pool;
        private final NativeBlock      block;
        private volatile int           closed;

        LeaseImpl(final DirectBufferPool pool, final NativeBlock block) {
            this.pool = Objects.requireNonNull(pool, "pool");
            this.block = Objects.requireNonNull(block, "block");
        }

        @Override
        public ByteBuffer buffer() {
            if (closed != 0) {
                throw new IllegalStateException("DirectBufferLease 已关闭，禁止继续访问底层直接缓冲区");
            }
            return block.buffer;
        }

        @Override
        public int capacity() {
            return block.capacity;
        }

        @Override
        public boolean isClosed() {
            return closed != 0;
        }

        @Override
        public void close() {
            if (CLOSED_HANDLE.compareAndSet(this, 0, 1)) {
                pool.releaseBlock(block);
            }
        }

    }

}

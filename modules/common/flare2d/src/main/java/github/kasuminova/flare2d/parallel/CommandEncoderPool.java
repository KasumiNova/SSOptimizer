package github.kasuminova.flare2d.parallel;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.command.PoolOwnedEncoder;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 线程安全的有界 {@link CommandEncoder} 复用池，面向多线程并行命令编码。
 *
 * <p>空闲编码器保存在固定容量的 LIFO 数组栈中，优先复用刚归还的热编码器以保持 CPU 缓存局部性，
 * 同时避免链表节点分配。{@link CommandEncoder#reset()} 与新建编码器均在锁外执行，
 * 锁内仅包含常数时间的数组读写。
 */
@ExperimentalFlareApi
public final class CommandEncoderPool {

    public static final int DEFAULT_MAX_POOLED = 64;

    private static final int DEFAULT_INITIAL_ENTRY_CAPACITY  = 64;
    private static final int DEFAULT_INITIAL_DATA_CAPACITY   = 4096;
    private static final int DEFAULT_MAX_RETAINED_DATA_BYTES = 256 * 1024;

    private final int    maxPooled;
    private final int    initialEntryCapacity;
    private final int    initialDataCapacity;
    private final int    maxRetainedDataBytes;
    private final long   maxTotalRetainedDataBytes;
    private final Object stackLock = new Object();

    // 双层 LIFO 空闲栈：warmStack 优先复用已带数据页的热编码器，shellStack 仅在热栈为空时复用无页编码器壳，
    // 避免超预算裁页后的空壳压在热栈顶引发反复新建 ByteBuffer 颠簸。
    private final @Nullable CommandEncoder[] warmStack;
    private final @Nullable CommandEncoder[] shellStack;

    private int  warmTop;
    private int  shellTop;
    private long pooledDataBytes;
    private int  trimmedOnReturnCount;

    private final AtomicInteger borrowedCount = new AtomicInteger();

    private final Consumer<CommandEncoder> returnAction = this::returnToPool;

    public CommandEncoderPool() {
        this(DEFAULT_MAX_POOLED);
    }

    public CommandEncoderPool(final int maxPooled) {
        this(maxPooled, DEFAULT_INITIAL_ENTRY_CAPACITY, DEFAULT_INITIAL_DATA_CAPACITY, DEFAULT_MAX_RETAINED_DATA_BYTES);
    }

    /**
     * @param maxPooled            池中最多缓存的空闲编码器数量
     * @param initialEntryCapacity 新建编码器的初始命令条目数组容量
     * @param initialDataCapacity  新建编码器首次写入数据时的初始堆内数据页大小（0 表示按默认或无需数据页）
     * @param maxRetainedDataBytes 归还时允许留在池中的单个编码器最大数据页字节数，0 表示不限制
     */
    public CommandEncoderPool(final int maxPooled,
                              final int initialEntryCapacity,
                              final int initialDataCapacity,
                              final int maxRetainedDataBytes) {
        this(maxPooled, initialEntryCapacity, initialDataCapacity, maxRetainedDataBytes, 0L);
    }

    /**
     * @param maxPooled                 池中最多缓存的空闲编码器数量
     * @param initialEntryCapacity      新建编码器的初始命令条目数组容量
     * @param initialDataCapacity       新建编码器首次写入数据时的初始堆内数据页大小（0 表示按默认或无需数据页）
     * @param maxRetainedDataBytes      归还时允许留在池中的单个编码器最大数据页字节数，0 表示不限制
     * @param maxTotalRetainedDataBytes 池中所有空闲编码器合计允许保留的数据页总字节上限，0 表示不限制
     */
    public CommandEncoderPool(final int maxPooled,
                              final int initialEntryCapacity,
                              final int initialDataCapacity,
                              final int maxRetainedDataBytes,
                              final long maxTotalRetainedDataBytes) {
        if (maxPooled < 1) {
            throw new IllegalArgumentException("maxPooled 必须为正整数: " + maxPooled);
        }
        if (initialEntryCapacity < 1) {
            throw new IllegalArgumentException("initialEntryCapacity 必须为正整数: " + initialEntryCapacity);
        }
        if (initialDataCapacity < 0) {
            throw new IllegalArgumentException("initialDataCapacity 不能为负数: " + initialDataCapacity);
        }
        if (maxRetainedDataBytes < 0) {
            throw new IllegalArgumentException("maxRetainedDataBytes 不能为负数: " + maxRetainedDataBytes);
        }
        if (maxTotalRetainedDataBytes < 0L) {
            throw new IllegalArgumentException("maxTotalRetainedDataBytes 不能为负数: " + maxTotalRetainedDataBytes);
        }
        this.maxPooled = maxPooled;
        this.initialEntryCapacity = initialEntryCapacity;
        this.initialDataCapacity = initialDataCapacity;
        this.maxRetainedDataBytes = maxRetainedDataBytes;
        this.maxTotalRetainedDataBytes = maxTotalRetainedDataBytes;
        this.warmStack = new @Nullable CommandEncoder[maxPooled];
        this.shellStack = new @Nullable CommandEncoder[maxPooled];
    }

    /**
     * 获取一个处于未封口、可写状态的独占 {@link CommandEncoder}。
     */
    public CommandEncoder acquire() {
        CommandEncoder encoder;
        synchronized (stackLock) {
            if (warmTop > 0) {
                final int idx = --warmTop;
                encoder = warmStack[idx];
                warmStack[idx] = null;
                if (encoder != null) {
                    pooledDataBytes -= encoder.dataPageCapacity();
                }
            } else if (shellTop > 0) {
                final int idx = --shellTop;
                encoder = shellStack[idx];
                shellStack[idx] = null;
            } else {
                encoder = null;
            }
        }
        if (encoder != null) {
            if (encoder.isSealed() || !encoder.isEmpty()) {
                encoder.reset();
            }
        } else {
            encoder = CommandEncoder.create(initialEntryCapacity, initialDataCapacity);
        }
        if (!(encoder instanceof PoolOwnedEncoder owned) || !owned.tryClaimPoolOwner(this)) {
            throw new IllegalStateException("CommandEncoder 所有权状态异常，无法完成借出登记");
        }
        borrowedCount.incrementAndGet();
        return encoder;
    }

    /**
     * 封口编码器并产出绑定回池回调的只读 {@link CommandSegment}。
     * 一旦调用方或队列触发 {@link CommandSegment#release()}，编码器将自动重置并归还池中（至多触发一次）。
     */
    public CommandSegment sealToPool(final CommandEncoder encoder) {
        Objects.requireNonNull(encoder, "encoder");
        if (!(encoder instanceof PoolOwnedEncoder owned) || !owned.isOwnedByPool(this)) {
            throw new IllegalStateException("CommandEncoder 不属于当前池的借出实例，禁止封口回池");
        }
        final Runnable onRelease = owned.getOrCreateReleaseCallback(this, returnAction);
        return encoder.seal(onRelease);
    }

    /**
     * 在编码失败、任务取消或产生空段且不对外发布 {@link CommandSegment} 时，直接重置并归还编码器。
     * 若编码器已调用 {@link #sealToPool(CommandEncoder)} 处于封口态，或已被归还，直接抛出 {@link IllegalStateException}。
     */
    public void releaseUnused(final CommandEncoder encoder) {
        Objects.requireNonNull(encoder, "encoder");
        if (encoder.isSealed()) {
            throw new IllegalStateException("CommandEncoder 已封口，请通过 CommandSegment.release() 归还");
        }
        returnToPool(encoder);
    }

    public int idleCount() {
        synchronized (stackLock) {
            return warmTop + shellTop;
        }
    }

    public long pooledDataBytes() {
        synchronized (stackLock) {
            return pooledDataBytes;
        }
    }

    int trimmedOnReturnCount() {
        synchronized (stackLock) {
            return trimmedOnReturnCount;
        }
    }

    public int borrowedCount() {
        return borrowedCount.get();
    }

    private void returnToPool(final CommandEncoder encoder) {
        if (!(encoder instanceof PoolOwnedEncoder owned) || !owned.releasePoolOwner(this)) {
            throw new IllegalStateException("CommandEncoder 不处于当前借出状态或已重复归还");
        }
        borrowedCount.decrementAndGet();
        encoder.reset();
        int dataCap = encoder.dataPageCapacity();
        boolean trimmed = false;
        if (maxRetainedDataBytes > 0 && dataCap > maxRetainedDataBytes) {
            owned.trimDataPage();
            dataCap = 0;
            trimmed = true;
        }
        synchronized (stackLock) {
            if (maxTotalRetainedDataBytes > 0L && pooledDataBytes + dataCap > maxTotalRetainedDataBytes) {
                owned.trimDataPage();
                dataCap = 0;
                trimmed = true;
            }
            final boolean hasWarmPage = dataCap > 0;
            if (warmTop + shellTop >= maxPooled) {
                if (hasWarmPage && shellTop > 0) {
                    // 空闲总槽位满时，用热页编码器替换一个空壳，保持热工作集优先驻留。
                    shellStack[--shellTop] = null;
                } else {
                    return;
                }
            }
            if (trimmed) {
                trimmedOnReturnCount++;
            }
            if (hasWarmPage) {
                warmStack[warmTop++] = encoder;
                pooledDataBytes += dataCap;
            } else {
                shellStack[shellTop++] = encoder;
            }
        }
    }

}

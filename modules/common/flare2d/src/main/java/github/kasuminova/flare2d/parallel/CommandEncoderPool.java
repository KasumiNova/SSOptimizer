package github.kasuminova.flare2d.parallel;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.command.PoolOwnedEncoder;

import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 线程安全的有界 {@link CommandEncoder} 复用池，面向多线程并行命令编码。
 *
 * <p>工作线程通过 {@link #acquire()} 获取独占编码器写入私有 CPU 数据页，
 * 完成后调用 {@link #sealToPool(CommandEncoder)} 生成绑定自动回收回调的只读 {@link CommandSegment}；
 * 当渲染线程消费完毕、跨段冲刷完毕或异常丢弃并触发 {@link CommandSegment#release()} 时，
 * 编码器自动 {@link CommandEncoder#reset()} 并归还池中供后续帧复用。
 */
@ExperimentalFlareApi
public final class CommandEncoderPool {
    public static final int DEFAULT_MAX_POOLED = 64;
    private static final int DEFAULT_INITIAL_ENTRY_CAPACITY = 64;
    private static final int DEFAULT_INITIAL_DATA_CAPACITY = 4096;
    private static final int DEFAULT_MAX_RETAINED_DATA_BYTES = 256 * 1024;

    private final int maxPooled;
    private final int initialEntryCapacity;
    private final int initialDataCapacity;
    private final int maxRetainedDataBytes;
    private final ConcurrentLinkedQueue<CommandEncoder> idle = new ConcurrentLinkedQueue<>();
    private final AtomicInteger idleCount = new AtomicInteger();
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
     * @param initialDataCapacity  新建编码器首次写入数据时的初始直接内存页大小（0 表示按默认或无需数据页）
     * @param maxRetainedDataBytes 归还时允许留在池中的最大数据页字节数，0 表示不限制
     */
    public CommandEncoderPool(final int maxPooled,
                              final int initialEntryCapacity,
                              final int initialDataCapacity,
                              final int maxRetainedDataBytes) {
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
        this.maxPooled = maxPooled;
        this.initialEntryCapacity = initialEntryCapacity;
        this.initialDataCapacity = initialDataCapacity;
        this.maxRetainedDataBytes = maxRetainedDataBytes;
    }

    /** 获取一个处于未封口、可写状态的独占 {@link CommandEncoder}。 */
    public CommandEncoder acquire() {
        CommandEncoder encoder = idle.poll();
        if (encoder != null) {
            idleCount.decrementAndGet();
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
        return idleCount.get();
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
        if (maxRetainedDataBytes > 0 && encoder.dataPageCapacity() > maxRetainedDataBytes) {
            return;
        }
        if (idleCount.incrementAndGet() <= maxPooled) {
            idle.offer(encoder);
        } else {
            idleCount.decrementAndGet();
        }
    }
}

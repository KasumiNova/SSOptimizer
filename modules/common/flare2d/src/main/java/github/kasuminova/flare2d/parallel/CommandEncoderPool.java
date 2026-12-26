package github.kasuminova.flare2d.parallel;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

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

    private final int maxPooled;
    private final ConcurrentLinkedQueue<CommandEncoder> idle = new ConcurrentLinkedQueue<>();
    private final Set<CommandEncoder> borrowed = ConcurrentHashMap.newKeySet();
    private final AtomicInteger idleCount = new AtomicInteger();

    public CommandEncoderPool() {
        this(DEFAULT_MAX_POOLED);
    }

    public CommandEncoderPool(final int maxPooled) {
        if (maxPooled < 1) {
            throw new IllegalArgumentException("maxPooled 必须为正整数: " + maxPooled);
        }
        this.maxPooled = maxPooled;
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
            encoder = CommandEncoder.create();
        }
        borrowed.add(encoder);
        return encoder;
    }

    /**
     * 封口编码器并产出绑定回池回调的只读 {@link CommandSegment}。
     * 一旦调用方或队列触发 {@link CommandSegment#release()}，编码器将自动重置并归还池中（至多触发一次）。
     */
    public CommandSegment sealToPool(final CommandEncoder encoder) {
        Objects.requireNonNull(encoder, "encoder");
        if (!borrowed.contains(encoder)) {
            throw new IllegalStateException("CommandEncoder 不属于当前池的借出实例，禁止封口回池");
        }
        return encoder.seal(() -> returnToPool(encoder));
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
        return borrowed.size();
    }

    private void returnToPool(final CommandEncoder encoder) {
        if (!borrowed.remove(encoder)) {
            throw new IllegalStateException("CommandEncoder 不处于当前借出状态或已重复归还");
        }
        encoder.reset();
        if (idleCount.incrementAndGet() <= maxPooled) {
            idle.offer(encoder);
        } else {
            idleCount.decrementAndGet();
        }
    }
}

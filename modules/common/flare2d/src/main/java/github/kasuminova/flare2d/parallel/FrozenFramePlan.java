package github.kasuminova.flare2d.parallel;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.stride.JobScheduler;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 按场景顺序协调主线程冻结提取、未知回调屏障与 Stride 并行纯编码的帧级编排器。
 *
 * <p>主线程先提取冻结快照并预留逻辑槽位，遇到未知第三方回调时先派发并按序发布前序冻结槽位，
 * 再在主线程原位置执行一次回调，随后继续提取后续快照并最终按槽位顺序发布尾部编码产物。
 *
 * <p>核心语义保证：
 * <ol>
 * <li>主线程将只读冻结快照通过 {@link #enqueueFrozen(Object)} 放入待编码区间并预留逻辑槽位；</li>
 * <li>遇到未知第三方 Java 回调时调用 {@link #executeMainBarrier(Runnable)}：
 * 编排器先派发并按序发布之前全部已冻结前缀槽位，再在主线程原位置精确执行一次回调；
 * 回调内部若触发同步查询仅依赖已发布前缀，绝不等待未来槽位，且回调对后续对象的修改会被随后提取的快照观测到；</li>
 * <li>Stride 工作线程仅执行纯函数 {@code encoder}，绝不触碰活游戏对象、渲染队列或同步查询；</li>
 * <li>任意阶段抛异常或调用 {@link #close()} 时，未完成槽位转为 {@link SlotState#CANCELLED}，
 * 所有已就绪但未发布的产物经 {@code releaser} 精确释放一次，绝不泄漏或双重释放。</li>
 * </ol>
 */
@ExperimentalFlareApi
public final class FrozenFramePlan<S, T> implements AutoCloseable {

    private static final System.Logger LOGGER = System.getLogger(FrozenFramePlan.class.getName());

    private static final String DEFAULT_BATCH_TAG = "flare2d.frozen_plan";

    private final @Nullable JobScheduler scheduler;

    private final String batchTag;
    private final int    minParallelTasks;

    private final Function<? super S, ? extends @Nullable T> encoder;

    private final Consumer<? super T> publisher;
    private final Consumer<? super T> releaser;

    private final @Nullable BiConsumer<? super S, ? super Throwable> slotFallback;

    private final List<S> pendingSnapshots = new ArrayList<>(32);

    private final OrderedSlotBatch<T> slotBatch = new OrderedSlotBatch<>(32);

    private boolean finished;

    public FrozenFramePlan(final @Nullable JobScheduler scheduler,
                           final int minParallelTasks,
                           final Function<? super S, ? extends @Nullable T> encoder,
                           final Consumer<? super T> publisher,
                           final Consumer<? super T> releaser) {
        this(scheduler, DEFAULT_BATCH_TAG, minParallelTasks, encoder, publisher, releaser, null);
    }

    public FrozenFramePlan(final @Nullable JobScheduler scheduler,
                           final @Nullable String batchTag,
                           final int minParallelTasks,
                           final Function<? super S, ? extends @Nullable T> encoder,
                           final Consumer<? super T> publisher,
                           final Consumer<? super T> releaser) {
        this(scheduler, batchTag, minParallelTasks, encoder, publisher, releaser, null);
    }

    public FrozenFramePlan(final @Nullable JobScheduler scheduler,
                           final int minParallelTasks,
                           final Function<? super S, ? extends @Nullable T> encoder,
                           final Consumer<? super T> publisher,
                           final Consumer<? super T> releaser,
                           final @Nullable BiConsumer<? super S, ? super Throwable> slotFallback) {
        this(scheduler, DEFAULT_BATCH_TAG, minParallelTasks, encoder, publisher, releaser, slotFallback);
    }

    public FrozenFramePlan(final @Nullable JobScheduler scheduler,
                           final @Nullable String batchTag,
                           final int minParallelTasks,
                           final Function<? super S, ? extends @Nullable T> encoder,
                           final Consumer<? super T> publisher,
                           final Consumer<? super T> releaser,
                           final @Nullable BiConsumer<? super S, ? super Throwable> slotFallback) {
        this.scheduler = scheduler;
        this.batchTag = (batchTag == null || batchTag.isEmpty()) ? DEFAULT_BATCH_TAG : batchTag;
        this.minParallelTasks = Math.max(2, minParallelTasks);
        this.encoder = Objects.requireNonNull(encoder, "encoder");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.releaser = Objects.requireNonNull(releaser, "releaser");
        this.slotFallback = slotFallback;
    }

    /**
     * 预留逻辑槽位并存入主线程提取完成的不可变/只读冻结快照。
     */
    public int enqueueFrozen(final S snapshot) {
        if (finished) {
            throw new IllegalStateException("FrozenFramePlan 已结束，禁止继续追加冻结快照");
        }
        Objects.requireNonNull(snapshot, "snapshot");
        final int idx = pendingSnapshots.size();
        pendingSnapshots.add(snapshot);
        return idx;
    }

    /**
     * 在当前逻辑位置执行一次未知主线程回调。
     * 执行前会先完成并按序发布所有前序已冻结快照，确保回调可见状态顺序一致且同步查询绝不死锁。
     */
    public void executeMainBarrier(final Runnable callback) {
        if (finished) {
            throw new IllegalStateException("FrozenFramePlan 已结束，禁止执行主线程回调");
        }
        Objects.requireNonNull(callback, "callback");
        flushFrozenPrefix();
        callback.run();
    }

    /**
     * 刷出并按序发布当前所有已预留的冻结快照。
     */
    public void flushFrozenPrefix() {
        final int count = pendingSnapshots.size();
        if (count == 0) {
            return;
        }
        slotBatch.reset(releaser);
        slotBatch.reserve(count);
        try {
            if (scheduler != null && scheduler.parallelism() > 1 && count >= minParallelTasks) {
                scheduler.executeRanges(batchTag, count, 1, (lo, hi) -> {
                    for (int i = lo; i < hi; i++) {
                        encodeSlot(i);
                    }
                });
            } else {
                for (int i = 0; i < count; i++) {
                    encodeSlot(i);
                }
            }

            slotBatch.cancelPending();
            if (slotFallback == null) {
                final int failedIdx = slotBatch.firstFailedSlot();
                if (failedIdx >= 0) {
                    final Throwable root = Objects.requireNonNull(slotBatch.failure(failedIdx));
                    for (int i = failedIdx + 1; i < count; i++) {
                        if (slotBatch.state(i) == SlotState.FAILED) {
                            final Throwable extra = slotBatch.failure(i);
                            if (extra != null && extra != root) {
                                root.addSuppressed(extra);
                            }
                        }
                    }
                    throw wrapOrRethrow(root);
                }
                for (int i = 0; i < count; i++) {
                    if (slotBatch.state(i) == SlotState.CANCELLED) {
                        throw new IllegalStateException("[Flare2D] 逻辑槽位 #" + i + " 未执行而被取消");
                    }
                }
            }

            for (int i = 0; i < count; i++) {
                final SlotState state = slotBatch.state(i);
                if (state == SlotState.READY) {
                    final T payload = slotBatch.takePayload(i);
                    if (payload != null) {
                        try {
                            publisher.accept(payload);
                        } catch (Throwable publishFailure) {
                            try {
                                releaser.accept(payload);
                            } catch (Throwable releaseFailure) {
                                if (releaseFailure != publishFailure) {
                                    publishFailure.addSuppressed(releaseFailure);
                                }
                                LOGGER.log(System.Logger.Level.ERROR,
                                        "[Flare2D] 发布逻辑槽位产物失败后释放产物出错: slot=" + i, releaseFailure);
                            }
                            throw publishFailure;
                        }
                    }
                } else if (state == SlotState.FAILED) {
                    Objects.requireNonNull(slotFallback).accept(
                            pendingSnapshots.get(i),
                            Objects.requireNonNull(slotBatch.failure(i)));
                } else if (state == SlotState.CANCELLED) {
                    Objects.requireNonNull(slotFallback).accept(
                            pendingSnapshots.get(i),
                            new IllegalStateException("[Flare2D] 逻辑槽位 #" + i + " 未执行而被取消"));
                }
            }
        } catch (Throwable failure) {
            slotBatch.cancelPending();
            slotBatch.releaseRemaining(releaser, failure);
            throw failure;
        } finally {
            slotBatch.reset(releaser);
            pendingSnapshots.clear();
        }
    }

    /**
     * 完成尾部冻结槽位的并行编码与发布，结束本帧编排。
     */
    public void finish() {
        if (finished) {
            return;
        }
        try {
            flushFrozenPrefix();
        } finally {
            finished = true;
        }
    }

    @Override
    public void close() {
        slotBatch.cancelPending();
        slotBatch.reset(releaser);
        pendingSnapshots.clear();
        finished = true;
    }

    private void encodeSlot(final int index) {
        try {
            final T result = encoder.apply(pendingSnapshots.get(index));
            if (result == null) {
                slotBatch.completeEmpty(index);
            } else {
                slotBatch.completeReady(index, result);
            }
        } catch (Throwable failure) {
            slotBatch.fail(index, failure);
        }
    }

    private static RuntimeException wrapOrRethrow(final Throwable failure) {
        if (failure instanceof RuntimeException runtime) {
            return runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        return new IllegalStateException("[Flare2D] 并行冻结槽位编码失败", failure);
    }

}

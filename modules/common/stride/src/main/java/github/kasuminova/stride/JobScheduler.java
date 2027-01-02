package github.kasuminova.stride;

import org.jspecify.annotations.Nullable;

import java.util.function.IntConsumer;

/**
 * 面向同步屏障与帧内并行计算的高性能调度器。
 *
 * <p>线程模型约束：同一实例不支持多个外部线程并发发起批次（并发调用会抛出 {@link IllegalStateException}）；
 * 工作线程内部重入调用自动退化为当前线程原地串行执行。所有批次方法在 {@code count <= 0} 时为空操作。
 */
public interface JobScheduler extends AutoCloseable {

    /**
     * 未显式标注调用点时的默认标签。
     */
    String UNTAGGED = "untagged";

    /**
     * 按单个下标动态并发执行区间 {@code [0, count)}。
     * 适合按预计耗时降序（LPT）排列的异构任务。
     *
     * @throws NullPointerException  {@code count > 0} 且 {@code task == null}
     * @throws IllegalStateException 调度器已关闭、存在并发外部派发或等待期间线程被中断
     */
    void executeIndexed(int count, IntConsumer task);

    /**
     * 带静态调用点标签的 {@link #executeIndexed(int, IntConsumer)} 重载。
     */
    default void executeIndexed(final @Nullable String tag, final int count, final IntConsumer task) {
        executeIndexed(count, task);
    }

    /**
     * 按动态引导块大小并发切分并执行区间 {@code [0, count)}。
     * 当 {@code count <= minGrain} 或在工作线程内重入时，直接在当前线程执行整个区间。
     *
     * @throws IllegalArgumentException {@code count > 0} 且 {@code minGrain < 1}
     * @throws NullPointerException     {@code count > 0} 且 {@code task == null}
     * @throws IllegalStateException    调度器已关闭、存在并发外部派发或等待期间线程被中断
     */
    void executeRanges(int count, int minGrain, RangeConsumer task);

    /**
     * 带静态调用点标签的 {@link #executeRanges(int, int, RangeConsumer)} 重载。
     */
    default void executeRanges(final @Nullable String tag, final int count, final int minGrain, final RangeConsumer task) {
        executeRanges(count, minGrain, task);
    }

    /**
     * 动态并发执行 {@code tasks[0..count-1]}。
     * 实现 {@link Recyclable} 的任务仅在执行成功后自动回收。
     *
     * @throws IllegalArgumentException {@code count > tasks.length}
     * @throws NullPointerException     {@code count > 0} 且 {@code tasks == null}
     * @throws IllegalStateException    调度器已关闭、存在并发外部派发或等待期间线程被中断
     */
    void executeBatch(Runnable[] tasks, int count);

    /**
     * 带静态调用点标签的 {@link #executeBatch(Runnable[], int)} 重载。
     */
    default void executeBatch(final @Nullable String tag, final Runnable[] tasks, final int count) {
        executeBatch(tasks, count);
    }

    /**
     * 唤醒工作线程并发执行区间 {@code [0, count)}，同时在当前调用线程原地执行 {@code callerWork}；
     * {@code callerWork} 结束后，若并行任务仍有剩余，调用线程继续协助排空直至全部完成。
     *
     * <p>当 {@code callerWork} 内部在同一调用线程重入调用本调度器时，内层批次自动退化为当前线程顺序执行；
     * 其他外部线程并发调用仍会抛出 {@link IllegalStateException}。
     * 若 {@code callerWork} 抛出异常，方法仍会等待已派发的并行任务全部结束后再抛出该异常，
     * 并将并行任务异常挂接为 suppressed。
     *
     * @throws NullPointerException  {@code count > 0} 且 {@code parallelTask == null}
     * @throws IllegalStateException 调度器已关闭、存在其他外部线程并发派发或等待期间线程被中断
     */
    default void executeWithCallerWork(final int count,
                                       final IntConsumer parallelTask,
                                       final @Nullable Runnable callerWork) {
        if (count > 0) {
            executeIndexed(count, parallelTask);
        }
        if (callerWork != null) {
            callerWork.run();
        }
    }

    /**
     * 带静态调用点标签的 {@link #executeWithCallerWork(int, IntConsumer, Runnable)} 重载。
     */
    default void executeWithCallerWork(final @Nullable String tag,
                                       final int count,
                                       final IntConsumer parallelTask,
                                       final @Nullable Runnable callerWork) {
        executeWithCallerWork(count, parallelTask, callerWork);
    }

    /**
     * 刷出当前累计的按标签批次汇总遥测事件；未开启汇总观测时为空操作。
     *
     * @param frameId 所属逻辑帧 ID；非帧上下文可传入 {@link StrideTelemetryContext#MISSING_ID}
     */
    default void flushTelemetrySummary(final long frameId) {
    }

    /**
     * 清空尚未刷出的按标签批次累计计数，用于新录制会话开始前隔离历史残留。
     */
    default void clearTelemetrySummary() {
    }

    /**
     * 提示当前帧或当前突发计算阶段已结束，让空闲工作线程跳过短自旋并立即休眠。
     */
    void quiesce();

    boolean isWorkerThread();

    boolean isBatchActive();

    int parallelism();

    /**
     * 非阻塞关闭调度器并唤醒全部工作线程使其退出，不等待工作线程终止。
     * 重复调用为幂等空操作；关闭后再次发起批次会抛出 {@link IllegalStateException}。
     */
    @Override
    void close();

    static JobSchedulerBuilder builder() {
        return new JobSchedulerBuilder();
    }

}

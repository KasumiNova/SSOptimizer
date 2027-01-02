package github.kasuminova.ssoptimizer.api.concurrent;

/**
 * 提供给 SSOMod 的帧内并行范围调度接口。
 *
 * <p>调用方仅应提交无阻塞的短时 CPU 计算任务，当前调用线程会在全部子区间执行完毕后同步返回。
 * 线程模型要求：不允许多个外部线程并发调用同一实例；若在工作线程内重入调用，或工作线程数不大于 1，
 * 或 {@code count <= minGrain}，都会直接在当前调用线程按完整区间串行执行。
 * 回调内部只能读取共享只读数据或写入各自独立的分段缓冲，禁止修改共享可变容器或直接调用 OpenGL。
 */
public interface FrameRangeScheduler {

    /**
     * 返回底层工作线程数量。
     *
     * <p>未注册并行调度器或单线程退化实现时返回 {@code 1}。
     *
     * @return 大于等于 1 的工作线程数量
     */
    int workerCount();

    /**
     * 将区间 {@code [0, count)} 按不小于 {@code minGrain} 的粒度切分并执行，直到全部子区间完成后返回。
     *
     * <p>当 {@code count <= 0} 时为空操作。
     *
     * @param  count                    元素总数
     * @param  minGrain                 单个子区间的最小元素数量，{@code count > 0} 时必须大于等于 1
     * @param  consumer                 处理每个子区间的回调，{@code count > 0} 时不能为空
     * @throws IllegalArgumentException {@code count > 0} 且 {@code minGrain < 1}
     * @throws NullPointerException     {@code count > 0} 且 {@code consumer == null}
     * @throws IllegalStateException    调度器已关闭、存在并发外部调用或等待期间线程被中断
     */
    void executeRanges(int count, int minGrain, IntRangeConsumer consumer);

}

package github.kasuminova.stride;

/**
 * 工作线程空闲等待策略。
 */
public enum IdlePolicy {
    /**
     * 自适应极短自旋：仅在刚处理过真实任务、未收到休眠提示且上次未自旋超时时短自旋，其余情况立即休眠。
     */
    ADAPTIVE,
    /**
     * 零自旋，空闲后经双重检查立即进入 {@code LockSupport.park}，优先压低空闲 CPU 与功耗。
     */
    PARKING,
    /**
     * 先极短自旋再短暂让出时间片后休眠，适合连续高频突发屏障场景。
     */
    SPIN_YIELD
}

package github.kasuminova.stride;

/**
 * 并行批次任务抛出异常时的处理策略。
 */
public enum FailurePolicy {
    /**
     * 屏障结束后直接聚合抛出全部异常，不执行串行重跑。
     */
    FAIL_FAST,
    /**
     * 屏障结束后在调用线程上按顺序将失败项串行重跑一次，仅重跑仍失败时抛出异常。
     */
    RERUN_ON_CALLER_ONCE
}

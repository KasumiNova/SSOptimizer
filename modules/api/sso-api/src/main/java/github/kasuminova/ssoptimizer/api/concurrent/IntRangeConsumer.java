package github.kasuminova.ssoptimizer.api.concurrent;

/**
 * 接收左闭右开整数区间 {@code [startInclusive, endExclusive)} 的范围消费回调。
 */
@FunctionalInterface
public interface IntRangeConsumer {

    /**
     * 处理区间 {@code [startInclusive, endExclusive)} 内的元素。
     *
     * @param startInclusive 起始下标（含）
     * @param endExclusive   结束下标（不含）
     */
    void accept(int startInclusive, int endExclusive);

}

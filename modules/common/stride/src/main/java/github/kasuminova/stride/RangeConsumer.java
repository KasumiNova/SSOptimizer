package github.kasuminova.stride;

/**
 * 接收左闭右开连续下标区间 {@code [startInclusive, endExclusive)} 的范围任务回调。
 */
@FunctionalInterface
public interface RangeConsumer {
    void accept(int startInclusive, int endExclusive);
}

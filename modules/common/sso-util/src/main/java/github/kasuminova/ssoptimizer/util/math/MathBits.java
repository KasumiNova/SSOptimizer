package github.kasuminova.ssoptimizer.util.math;

/**
 * 2 的幂与位运算辅助方法，无状态且线程安全。
 */
public final class MathBits {

    public static final int MAX_POWER_OF_TWO = 1 << 30;

    private MathBits() {
    }

    /**
     * 返回不小于 {@code value} 的最小 2 的正整数次幂；当 {@code value <= 1} 时返回 {@code 1}。
     *
     * @throws IllegalArgumentException 当 {@code value > MAX_POWER_OF_TWO} 时抛出
     */
    public static int nextPowerOfTwo(final int value) {
        if (value <= 1) {
            return 1;
        }
        if (value > MAX_POWER_OF_TWO) {
            throw new IllegalArgumentException("超出 int 可表达的最大 2 的幂: " + value);
        }
        return 1 << (Integer.SIZE - Integer.numberOfLeadingZeros(value - 1));
    }

    /**
     * 返回满足 {@code 2^k >= value} 的最小非负整数 {@code k}。
     *
     * @throws IllegalArgumentException 当 {@code value <= 0} 时抛出
     */
    public static int ceilLog2(final int value) {
        if (value <= 0) {
            throw new IllegalArgumentException("value 必须为正整数: " + value);
        }
        if (value == 1) {
            return 0;
        }
        return Integer.SIZE - Integer.numberOfLeadingZeros(value - 1);
    }

    /**
     * 在当前容量 {@code current} 不足以满足 {@code required} 时，计算不小于 {@code required} 的扩容后容量。
     * 若 {@code current >= required} 直接返回 {@code current}；在 {@code MAX_POWER_OF_TWO} 以内返回 2 的幂，
     * 超过该上限时直接返回 {@code required} 避免整数溢出。
     *
     * @throws IllegalArgumentException 当 {@code current < 0} 或 {@code required < 0} 时抛出
     */
    public static int growPowerOfTwo(final int current, final int required) {
        if (current < 0) {
            throw new IllegalArgumentException("current 不能为负数: " + current);
        }
        if (required < 0) {
            throw new IllegalArgumentException("required 不能为负数: " + required);
        }
        if (current >= required) {
            return current;
        }
        if (required > MAX_POWER_OF_TWO) {
            return required;
        }
        return nextPowerOfTwo(required);
    }

}

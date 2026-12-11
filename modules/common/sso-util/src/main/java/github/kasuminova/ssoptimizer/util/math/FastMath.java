package github.kasuminova.ssoptimizer.util.math;

/**
 * 面向常规量级浮点运算的快速数学方法集合，极端量级退回标准库以保证无上溢与下溢。
 */
public final class FastMath {
    private static final double MIN_FAST_SUM = 1.0e-150;
    private static final double MAX_FAST_SUM = 1.0e150;

    private FastMath() {
    }

    /**
     * 计算 {@code sqrt(x^2 + y^2)}；当 {@code |x| + |y|} 处于安全区间时走快速路径，其余边界委托 {@link Math#hypot}。
     */
    public static double hypot(final double x, final double y) {
        final double sum = Math.abs(x) + Math.abs(y);
        if (sum > MIN_FAST_SUM && sum < MAX_FAST_SUM) {
            return Math.sqrt(x * x + y * y);
        }
        if (sum == 0.0) {
            return 0.0;
        }
        return Math.hypot(x, y);
    }
}

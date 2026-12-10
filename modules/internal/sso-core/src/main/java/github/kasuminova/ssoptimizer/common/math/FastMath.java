package github.kasuminova.ssoptimizer.common.math;

public final class FastMath {
    private static final double MIN_FAST_SUM = 1.0e-150;
    private static final double MAX_FAST_SUM = 1.0e150;

    private FastMath() {
    }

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

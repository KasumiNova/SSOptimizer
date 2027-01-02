package github.kasuminova.ssoptimizer.util.math;

/**
 * 面向常规量级浮点运算的快速数学方法集合，极端量级退回标准库以保证无上溢与下溢。
 */
public final class FastMath {

    private static final double MIN_FAST_SUM = 1.0e-150;
    private static final double MAX_FAST_SUM = 1.0e150;

    private static final double INV_360 = 1.0 / 360.0;

    private static final float EXACT_INT_FLOAT_THRESHOLD = 16_777_216.0f;

    // 2^(k + 3) mod 360 对 k >= 0 呈周期 12 循环（2^12 ≡ 1 mod 45）。
    private static final int[] POW2_MOD_360 = {
            8, 16, 32, 64, 128, 256, 152, 304, 248, 136, 272, 184
    };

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

    /**
     * 将任意角度规范化到 {@code [0.0f, 360.0f)}，语义与 {@code ((angle % 360.0f) + 360.0f) % 360.0f} 一致，
     * 全路径避免 {@code frem}/{@code drem} 字节码（Windows C2 下会退化为 UCRT {@code fmod} 叶调用）。
     * 非有限输入（{@code NaN}、{@code ±Infinity}）返回 {@code Float.NaN}，{@code -0.0f} 归一化为 {@code +0.0f}。
     */
    public static float normalizeAngle(final float angle) {
        if (angle >= 0.0f && angle < 360.0f) {
            return angle + 0.0f;
        }
        if (angle >= -360.0f && angle < 0.0f) {
            final float r = angle + 360.0f;
            return r >= 360.0f ? 0.0f : r;
        }
        if (angle >= 360.0f && angle < 720.0f) {
            return angle - 360.0f;
        }
        if (angle > -EXACT_INT_FLOAT_THRESHOLD && angle < EXACT_INT_FLOAT_THRESHOLD) {
            final double d = angle;
            final float r = (float) (d - Math.floor(d * INV_360) * 360.0);
            if (r >= 360.0f) {
                return 0.0f;
            }
            return r < 0.0f ? r + 360.0f : r + 0.0f;
        }
        if (!Float.isFinite(angle)) {
            return Float.NaN;
        }
        return normalizeLargeFiniteAngle(angle);
    }

    private static float normalizeLargeFiniteAngle(final float angle) {
        final int bits = Float.floatToRawIntBits(angle);
        final int exp = ((bits >>> 23) & 0xFF) - 127;
        final int mantissa = (bits & 0x7FFFFF) | 0x800000;
        final int shift = exp - 23;
        final int pow2Mod = shift < 3 ? (1 << shift) : POW2_MOD_360[(shift - 3) % 12];
        final int rem = ((mantissa % 360) * pow2Mod) % 360;
        if (bits < 0 && rem != 0) {
            return (float) (360 - rem);
        }
        return (float) rem;
    }

}

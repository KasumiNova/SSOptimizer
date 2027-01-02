package github.kasuminova.ssoptimizer.util.math;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FastMathTest {

    @Test
    void specialIeee754ValuesMatchJdkHypot() {
        assertEquals(Double.doubleToRawLongBits(0.0), Double.doubleToRawLongBits(FastMath.hypot(0.0, 0.0)));
        assertEquals(Double.doubleToRawLongBits(0.0), Double.doubleToRawLongBits(FastMath.hypot(-0.0, 0.0)));
        assertEquals(Double.doubleToRawLongBits(0.0), Double.doubleToRawLongBits(FastMath.hypot(-0.0, -0.0)));

        assertEquals(Double.POSITIVE_INFINITY, FastMath.hypot(Double.POSITIVE_INFINITY, Double.NaN));
        assertEquals(Double.POSITIVE_INFINITY, FastMath.hypot(Double.NEGATIVE_INFINITY, Double.NaN));
        assertEquals(Double.POSITIVE_INFINITY, FastMath.hypot(Double.NaN, Double.POSITIVE_INFINITY));
        assertEquals(Double.POSITIVE_INFINITY, FastMath.hypot(Double.NaN, Double.NEGATIVE_INFINITY));
        assertEquals(Double.POSITIVE_INFINITY, FastMath.hypot(Double.POSITIVE_INFINITY, 1.0));
        assertEquals(Double.POSITIVE_INFINITY, FastMath.hypot(1.0, Double.NEGATIVE_INFINITY));

        assertTrue(Double.isNaN(FastMath.hypot(Double.NaN, 1.0)));
        assertTrue(Double.isNaN(FastMath.hypot(1.0, Double.NaN)));
        assertTrue(Double.isNaN(FastMath.hypot(Double.NaN, Double.NaN)));
    }

    @Test
    void extremeSubnormalAndLargeValuesAvoidUnderflowAndOverflow() {
        final double tiny = 1.0e-300;
        assertEquals(Math.hypot(tiny, tiny), FastMath.hypot(tiny, tiny), 0.0);

        final double subnormal = Double.MIN_VALUE * 4.0;
        assertEquals(Math.hypot(subnormal, subnormal * 3.0), FastMath.hypot(subnormal, subnormal * 3.0), 0.0);

        final double huge = 1.0e300;
        assertEquals(Math.hypot(huge, huge), FastMath.hypot(huge, huge), 0.0);

        final double boundaryLow = 1.0e-150;
        assertEquals(Math.hypot(boundaryLow, 0.0), FastMath.hypot(boundaryLow, 0.0), 0.0);

        final double boundaryHigh = 1.0e150;
        assertEquals(Math.hypot(boundaryHigh, boundaryHigh), FastMath.hypot(boundaryHigh, boundaryHigh), 0.0);
    }

    @Test
    void normalRangeAccuracyWithinOneUlp() {
        final Random random = new Random(0xFA57_4A74L);
        for (int i = 0; i < 20_000; i++) {
            final double scale = Math.pow(10.0, random.nextDouble() * 200.0 - 100.0);
            final double x = (random.nextDouble() * 2.0 - 1.0) * scale;
            final double y = (random.nextDouble() * 2.0 - 1.0) * scale;
            final double expected = Math.hypot(x, y);
            final double actual = FastMath.hypot(x, y);
            final double ulp = Math.ulp(expected);
            assertTrue(Math.abs(actual - expected) <= ulp,
                    "i=" + i + " expected=" + expected + " actual=" + actual + " ulp=" + ulp);
        }
    }

    private static float vanillaNormalizeAngle(final float angle) {
        return ((angle % 360.0f) + 360.0f) % 360.0f;
    }

    private static float exactNormalizeAngle(final float angle) {
        final double d = angle;
        double rem = d % 360.0;
        if (rem < 0.0) {
            rem += 360.0;
        }
        final float r = (float) rem;
        return r >= 360.0f ? 0.0f : r + 0.0f;
    }

    private static void assertNormalizeAngleMatchesReference(final float angle) {
        final float vanilla = vanillaNormalizeAngle(angle);
        final float exact = exactNormalizeAngle(angle);
        final float actual = FastMath.normalizeAngle(angle);
        if (Float.isNaN(vanilla)) {
            assertTrue(Float.isNaN(actual), "angle=" + angle + " expected NaN but got " + actual);
            return;
        }
        assertTrue(actual >= 0.0f && actual < 360.0f,
                "angle=" + angle + " out of [0, 360): " + actual);
        assertTrue(Float.floatToRawIntBits(actual) != Float.floatToRawIntBits(-0.0f),
                "angle=" + angle + " produced -0.0f");
        assertEquals(Float.floatToRawIntBits(exact), Float.floatToRawIntBits(actual),
                "angle=" + angle + " exact=" + exact + " actual=" + actual);

        // 原版无条件 + 360.0f 会把正角度量化到 [360, 720) 的 float 步长（最大半 ULP = 2^-15 = Math.ulp(360.0f)）。
        final float diff = Math.abs(actual - vanilla);
        final float circularDiff = Math.min(diff, 360.0f - diff);
        assertTrue(circularDiff <= Math.ulp(360.0f),
                "angle=" + angle + " vanilla=" + vanilla + " actual=" + actual + " circularDiff=" + circularDiff);

        // [-360, 0) 与 |angle| >= 2^24（精确整数大数）与原版按位完全一致。
        if ((angle >= -360.0f && angle < 0.0f) || Math.abs(angle) >= 16_777_216.0f) {
            assertEquals(Float.floatToRawIntBits(vanilla), Float.floatToRawIntBits(actual),
                    "angle=" + angle + " vanilla=" + vanilla + " actual=" + actual);
        }
    }

    @Test
    void normalizeAngleSpecialAndBoundaryValuesMatchReference() {
        final float[] boundaries = {
                0.0f,
                -0.0f,
                Float.MIN_VALUE,
                -Float.MIN_VALUE,
                Float.MIN_NORMAL,
                -Float.MIN_NORMAL,
                1e-7f,
                -1e-7f,
                1e-6f,
                -1e-6f,
                -1.5258789e-5f,
                Math.nextUp(-1.5258789e-5f),
                Math.nextDown(-1.5258789e-5f),
                -3.0517578e-5f,
                Math.nextDown(360.0f),
                360.0f,
                Math.nextUp(360.0f),
                Math.nextDown(-360.0f),
                -360.0f,
                Math.nextUp(-360.0f),
                Math.nextDown(720.0f),
                720.0f,
                Math.nextUp(720.0f),
                Math.nextDown(-720.0f),
                -720.0f,
                Math.nextUp(-720.0f),
                Math.nextDown(1080.0f),
                1080.0f,
                Math.nextUp(1080.0f),
                Math.nextDown(-1080.0f),
                -1080.0f,
                Math.nextUp(-1080.0f),
                1e5f,
                -1e5f,
                1e7f,
                -1e7f,
                Math.nextDown(16_777_216.0f),
                16_777_216.0f,
                Math.nextUp(16_777_216.0f),
                Math.nextDown(-16_777_216.0f),
                -16_777_216.0f,
                Math.nextUp(-16_777_216.0f),
                1e20f,
                -1e20f,
                Float.MAX_VALUE,
                -Float.MAX_VALUE,
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY
        };
        for (final float value : boundaries) {
            assertNormalizeAngleMatchesReference(value);
        }
        assertEquals(Float.floatToRawIntBits(0.0f), Float.floatToRawIntBits(FastMath.normalizeAngle(-0.0f)));
    }

    @Test
    void normalizeAngleMultiplesOf360AndNeighborsMatchReference() {
        for (int k = -5000; k <= 5000; k++) {
            final float base = k * 360.0f;
            assertNormalizeAngleMatchesReference(Math.nextDown(base));
            assertNormalizeAngleMatchesReference(base);
            assertNormalizeAngleMatchesReference(Math.nextUp(base));
        }
    }

    @Test
    void normalizeAngleAllExponentsAndRandomSamplesMatchReference() {
        final Random random = new Random(0xA461_E360L);
        for (int exp = -126; exp <= 127; exp++) {
            final float base = Math.scalb(1.0f, exp);
            assertNormalizeAngleMatchesReference(base);
            assertNormalizeAngleMatchesReference(-base);
            for (int i = 0; i < 64; i++) {
                final int mantissa = random.nextInt(1 << 23);
                final float pos = Float.intBitsToFloat(((exp + 127) << 23) | mantissa);
                assertNormalizeAngleMatchesReference(pos);
                assertNormalizeAngleMatchesReference(-pos);
            }
        }
    }

}

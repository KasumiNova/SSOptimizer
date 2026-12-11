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
}

package github.kasuminova.ssoptimizer.util.math;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class MathBitsTest {

    @Test
    void nextPowerOfTwoHandlesSmallExactAndBoundaryValues() {
        assertEquals(1, MathBits.nextPowerOfTwo(-10));
        assertEquals(1, MathBits.nextPowerOfTwo(0));
        assertEquals(1, MathBits.nextPowerOfTwo(1));
        assertEquals(2, MathBits.nextPowerOfTwo(2));
        assertEquals(4, MathBits.nextPowerOfTwo(3));
        assertEquals(4, MathBits.nextPowerOfTwo(4));
        assertEquals(8, MathBits.nextPowerOfTwo(5));
        assertEquals(256, MathBits.nextPowerOfTwo(255));
        assertEquals(256, MathBits.nextPowerOfTwo(256));
        assertEquals(512, MathBits.nextPowerOfTwo(257));
        assertEquals(MathBits.MAX_POWER_OF_TWO, MathBits.nextPowerOfTwo(MathBits.MAX_POWER_OF_TWO));
        assertThrows(IllegalArgumentException.class, () -> MathBits.nextPowerOfTwo(MathBits.MAX_POWER_OF_TWO + 1));
    }

    @Test
    void ceilLog2ComputesExactCeilingExponent() {
        assertEquals(0, MathBits.ceilLog2(1));
        assertEquals(1, MathBits.ceilLog2(2));
        assertEquals(2, MathBits.ceilLog2(3));
        assertEquals(2, MathBits.ceilLog2(4));
        assertEquals(3, MathBits.ceilLog2(5));
        assertEquals(30, MathBits.ceilLog2(MathBits.MAX_POWER_OF_TWO));
        assertEquals(31, MathBits.ceilLog2(MathBits.MAX_POWER_OF_TWO + 1));
        assertEquals(31, MathBits.ceilLog2(Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> MathBits.ceilLog2(0));
        assertThrows(IllegalArgumentException.class, () -> MathBits.ceilLog2(-1));
    }

    @Test
    void growPowerOfTwoGrowsWithoutOverflow() {
        assertEquals(0, MathBits.growPowerOfTwo(0, 0));
        assertEquals(16, MathBits.growPowerOfTwo(16, 10));
        assertEquals(16, MathBits.growPowerOfTwo(16, 16));
        assertEquals(32, MathBits.growPowerOfTwo(16, 17));
        assertEquals(8, MathBits.growPowerOfTwo(0, 5));
        assertEquals(8192, MathBits.growPowerOfTwo(1024, 5000));
        assertEquals(MathBits.MAX_POWER_OF_TWO + 123,
                MathBits.growPowerOfTwo(1 << 29, MathBits.MAX_POWER_OF_TWO + 123));
        assertThrows(IllegalArgumentException.class, () -> MathBits.growPowerOfTwo(-1, 4));
        assertThrows(IllegalArgumentException.class, () -> MathBits.growPowerOfTwo(4, -1));
    }

}

package github.kasuminova.ssoptimizer.common.campaign;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TacticalRangeCullTest {

    @Test
    void cullsByManhattanAndSquaredDistanceWithoutSqrt() {
        // maxRange = 1000 + 200 + 50 + 50 = 1300
        assertFalse(TacticalRangeCull.isOutOfMaxSensorRange(
                0.0F, 0.0F, 50.0F, 1300.0F, 0.0F, 50.0F, 1000.0F, 200.0F));
        assertTrue(TacticalRangeCull.isOutOfMaxSensorRange(
                0.0F, 0.0F, 50.0F, 1300.1F, 0.0F, 50.0F, 1000.0F, 200.0F));
        assertTrue(TacticalRangeCull.isOutOfMaxSensorRange(
                0.0F, 0.0F, 50.0F, 0.0F, -1300.1F, 50.0F, 1000.0F, 200.0F));

        // 曼哈顿在界内（dx=1000<=1300, dy=1000<=1300），但欧氏距离 sqrt(2)*1000 ≈ 1414.2 > 1300。
        assertTrue(TacticalRangeCull.isOutOfMaxSensorRange(
                0.0F, 0.0F, 50.0F, 1000.0F, 1000.0F, 50.0F, 1000.0F, 200.0F));
        // 3-4-5 勾股：dx=780, dy=1040 -> dist=1300 恰好在界内。
        assertFalse(TacticalRangeCull.isOutOfMaxSensorRange(
                0.0F, 0.0F, 50.0F, 780.0F, 1040.0F, 50.0F, 1000.0F, 200.0F));
    }

    @Test
    void handlesLargeHyperspaceCoordinatesWithoutPrecisionOverflow() {
        assertFalse(TacticalRangeCull.isOutOfMaxSensorRange(
                -60000.0F, 45000.0F, 40.0F, -58500.0F, 45000.0F, 60.0F, 1400.0F, 0.0F));
        assertTrue(TacticalRangeCull.isOutOfMaxSensorRange(
                -60000.0F, 45000.0F, 40.0F, 60000.0F, -45000.0F, 60.0F, 3000.0F, 500.0F));
    }

    @Test
    void handlesNegativeEffectiveRangeLimit() {
        assertTrue(TacticalRangeCull.isOutOfMaxSensorRange(
                100.0F, 100.0F, 50.0F, 100.0F, 100.0F, 50.0F, 100.0F, -150.0F));
        assertFalse(TacticalRangeCull.isOutOfMaxSensorRange(
                100.0F, 100.0F, 50.0F, 120.0F, 100.0F, 50.0F, 100.0F, -100.0F));
    }

}

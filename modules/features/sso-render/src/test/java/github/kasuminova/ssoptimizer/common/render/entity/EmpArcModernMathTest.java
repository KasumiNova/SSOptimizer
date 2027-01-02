package github.kasuminova.ssoptimizer.common.render.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmpArcModernMathTest {

    @Test
    void brightSpotMultHandlesCoreFadeFloorAndZeroFade() {
        assertEquals(1.0f, EmpArcModernEncoder.computeBrightSpotMult(10.0f, 20.0f, 40.0f, 0.2f), 1e-6f);
        assertEquals(0.5f, EmpArcModernEncoder.computeBrightSpotMult(40.0f, 20.0f, 40.0f, 0.2f), 1e-6f);
        assertEquals(0.2f, EmpArcModernEncoder.computeBrightSpotMult(100.0f, 20.0f, 40.0f, 0.2f), 1e-6f);
        assertEquals(0.15f, EmpArcModernEncoder.computeBrightSpotMult(25.0f, 20.0f, 0.0f, 0.15f), 1e-6f);
    }

    @Test
    void visiblePointRangeClipsOnlyWhenBrightSpotAndZeroFloor() {
        final long fullNoSpot = EmpArcModernEncoder.computeVisiblePointRange(100, 500.0f, -1.0f, 50.0f, 50.0f, 0.0f);
        assertEquals(0, (int) (fullNoSpot >>> 32));
        assertEquals(100, (int) fullNoSpot);

        final long fullPositiveFloor = EmpArcModernEncoder.computeVisiblePointRange(100, 500.0f, 250.0f, 50.0f, 50.0f, 0.1f);
        assertEquals(0, (int) (fullPositiveFloor >>> 32));
        assertEquals(100, (int) fullPositiveFloor);

        // center=250, halfFull=50, halfFade=50 => [150, 350] / 500 = [0.3, 0.7] => [30-4, 70+4] = [26, 74]
        final long clipped = EmpArcModernEncoder.computeVisiblePointRange(100, 500.0f, 250.0f, 50.0f, 50.0f, 0.0f);
        assertEquals(26, (int) (clipped >>> 32));
        assertEquals(74, (int) clipped);

        // 边界夹紧到 [0, pointCount]
        final long clamped = EmpArcModernEncoder.computeVisiblePointRange(20, 100.0f, 0.0f, 10.0f, 10.0f, 0.0f);
        assertEquals(0, (int) (clamped >>> 32));
        assertTrue((int) clamped <= 20 && (int) clamped >= 4);
    }

    @Test
    void pointAlphaMatchesVanillaConstantFadeAndTailTaperRules() {
        // 恒定 alpha：中间点保持 previousAlpha，大于 10 点时最后一点归零
        assertEquals(180, EmpArcModernEncoder.computePointAlpha(
                5, 20, 50.0f, 200, 0.9f, false, 1.0f, -1.0f, 0.0f, 0.0f, 0.0f, 180));
        assertEquals(0, EmpArcModernEncoder.computePointAlpha(
                20, 20, 200.0f, 200, 0.9f, false, 1.0f, -1.0f, 0.0f, 0.0f, 0.0f, 180));
        // 点数 <= 10 时最后一点不强制归零
        assertEquals(180, EmpArcModernEncoder.computePointAlpha(
                10, 10, 100.0f, 200, 0.9f, false, 1.0f, -1.0f, 0.0f, 0.0f, 0.0f, 180));

        // fadedOutAtStart 起点为 0，末端 4 点按 192/128/64/0 衰减
        assertEquals(0, EmpArcModernEncoder.computePointAlpha(
                1, 20, 0.0f, 255, 1.0f, true, 1.0f, -1.0f, 0.0f, 0.0f, 0.0f, 255));
        assertEquals(192, EmpArcModernEncoder.computePointAlpha(
                17, 20, 160.0f, 255, 1.0f, true, 1.0f, -1.0f, 0.0f, 0.0f, 0.0f, 255));
        assertEquals(128, EmpArcModernEncoder.computePointAlpha(
                18, 20, 170.0f, 255, 1.0f, true, 1.0f, -1.0f, 0.0f, 0.0f, 0.0f, 255));
        assertEquals(64, EmpArcModernEncoder.computePointAlpha(
                19, 20, 180.0f, 255, 1.0f, true, 1.0f, -1.0f, 0.0f, 0.0f, 0.0f, 255));
        assertEquals(0, EmpArcModernEncoder.computePointAlpha(
                20, 20, 190.0f, 255, 1.0f, true, 1.0f, -1.0f, 0.0f, 0.0f, 0.0f, 255));

        // 亮斑衰减叠加在 alphaMult 与亮度系数上
        assertEquals(102, EmpArcModernEncoder.computePointAlpha(
                5, 20, 80.0f, 255, 0.8f, false, 1.0f, 50.0f, 10.0f, 40.0f, 0.0f, 204));
    }

}

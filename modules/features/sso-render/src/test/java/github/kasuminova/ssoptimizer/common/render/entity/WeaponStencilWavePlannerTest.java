package github.kasuminova.ssoptimizer.common.render.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

final class WeaponStencilWavePlannerTest {

    @Test
    void mergesDisjointNormalAndDamagedWeaponsIntoSingleWave() {
        final int[] bounds = WeaponStencilWavePlanner.planWaves(
                4,
                new float[] {0f, 100f, 200f, 300f},
                new float[] {0f, 0f, 0f, 0f},
                new float[] {10f, 12f, 10f, 12f},
                new float[] {10f, 25f, 10f, 25f},
                new boolean[] {false, true, false, true}
        );
        assertArrayEquals(new int[] {0, 4}, bounds);
    }

    @Test
    void splitsOverlappingDamagedWeaponsByEffectRadiusBoundary() {
        // 武器 0 (body=10, effect=30) 与武器 1 (body=10, effect=20)，最小安全间距 max(10+20, 30+10) = 40。
        final int[] touching = WeaponStencilWavePlanner.planWaves(
                2,
                new float[] {0f, 40f},
                new float[] {0f, 0f},
                new float[] {10f, 10f},
                new float[] {30f, 20f},
                new boolean[] {true, true}
        );
        assertArrayEquals(new int[] {0, 1, 2}, touching);

        final int[] separated = WeaponStencilWavePlanner.planWaves(
                2,
                new float[] {0f, 40.5f},
                new float[] {0f, 0f},
                new float[] {10f, 10f},
                new float[] {30f, 20f},
                new boolean[] {true, true}
        );
        assertArrayEquals(new int[] {0, 2}, separated);
    }

    @Test
    void preservesDrawOrderWhenNormalWeaponFollowsOverlappingDamagedWeapon() {
        // 受损武器 0 在前，完好武器 1 在后且与 0 主体相交 -> 禁止反转顺序，必须拆为两波。
        final int[] reversedOverlap = WeaponStencilWavePlanner.planWaves(
                2,
                new float[] {0f, 15f},
                new float[] {0f, 0f},
                new float[] {10f, 10f},
                new float[] {30f, 10f},
                new boolean[] {true, false}
        );
        assertArrayEquals(new int[] {0, 1, 2}, reversedOverlap);

        // 完好武器 0 在前，受损武器 1 在后，即使主体相交也不会发生顺序反转 -> 保留为单波。
        final int[] naturalOrderOverlap = WeaponStencilWavePlanner.planWaves(
                2,
                new float[] {0f, 15f},
                new float[] {0f, 0f},
                new float[] {10f, 10f},
                new float[] {10f, 30f},
                new boolean[] {false, true}
        );
        assertArrayEquals(new int[] {0, 2}, naturalOrderOverlap);
    }

    @Test
    void splitsChainedOverlapsDeterministically() {
        // 0 与 1 重叠，1 与 2 重叠，0 与 2 不重叠 -> [0], [1], [2]。
        final int[] bounds = WeaponStencilWavePlanner.planWaves(
                3,
                new float[] {0f, 20f, 40f},
                new float[] {0f, 0f, 0f},
                new float[] {10f, 10f, 10f},
                new float[] {15f, 15f, 15f},
                new boolean[] {true, true, true}
        );
        assertArrayEquals(new int[] {0, 1, 2, 3}, bounds);
    }

}

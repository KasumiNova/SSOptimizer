package github.kasuminova.ssoptimizer.common.render.entity;

/**
 * 将单艘舰船的可见武器主体按无遮挡反转、无模板串扰约束划分为尽量少的波次（Wave）。
 *
 * <p>每个波次按「全部完好武器主体 -> 共享单次动态模板参考值写入全部受损武器主体 -> 全部受损暗化 -> 全部受损贴花」
 * 的顺序编码。算法保证波次内任意两把受损武器的影响区域互斥，且位于受损武器之后的完好武器不与前面的受损武器主体相交。
 */
final class WeaponStencilWavePlanner {

    private WeaponStencilWavePlanner() {
    }

    /**
     * 将 {@code [0, count)} 区间内的武器划分为连续非空波次，返回波次边界数组（长度 {@code waveCount + 1}，
     * 满足 {@code bounds[0] == 0} 且 {@code bounds[waveCount] == count}，第 {@code w} 个波次覆盖
     * {@code [bounds[w], bounds[w + 1])}）。
     */
    static int[] planWaves(final int count,
                           final float[] centerX,
                           final float[] centerY,
                           final float[] bodyRadius,
                           final float[] effectRadius,
                           final boolean[] damaged) {
        if (count <= 0) {
            return new int[] {0};
        }
        final int[] rawBounds = new int[count + 1];
        int waveCount = 0;
        int waveStart = 0;
        rawBounds[0] = 0;

        for (int i = 0; i < count; i++) {
            if (i > waveStart && conflictsWithWave(i, waveStart, centerX, centerY, bodyRadius, effectRadius, damaged)) {
                rawBounds[++waveCount] = i;
                waveStart = i;
            }
        }
        rawBounds[++waveCount] = count;
        if (waveCount + 1 == rawBounds.length) {
            return rawBounds;
        }
        final int[] result = new int[waveCount + 1];
        System.arraycopy(rawBounds, 0, result, 0, waveCount + 1);
        return result;
    }

    private static boolean conflictsWithWave(final int candidate,
                                             final int waveStart,
                                             final float[] centerX,
                                             final float[] centerY,
                                             final float[] bodyRadius,
                                             final float[] effectRadius,
                                             final boolean[] damaged) {
        final float cx = centerX[candidate];
        final float cy = centerY[candidate];
        final float candBody = bodyRadius[candidate];
        final float candEffect = effectRadius[candidate];
        final boolean candDamaged = damaged[candidate];

        for (int j = waveStart; j < candidate; j++) {
            if (!damaged[j]) {
                // 波次内完好武器始终在受损武器之前按原序绘制，已有完好武器与后续元素不会发生顺序反转或模板串扰。
                continue;
            }
            final float minSep = candDamaged
                    ? Math.max(candBody + effectRadius[j], candEffect + bodyRadius[j])
                    : (candBody + bodyRadius[j]);
            final float dx = cx - centerX[j];
            final float dy = cy - centerY[j];
            if (dx * dx + dy * dy <= minSep * minSep) {
                return true;
            }
        }
        return false;
    }

}

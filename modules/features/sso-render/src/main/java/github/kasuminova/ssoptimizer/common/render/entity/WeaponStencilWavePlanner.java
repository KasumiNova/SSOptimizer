package github.kasuminova.ssoptimizer.common.render.entity;

import org.jspecify.annotations.Nullable;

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
    private static final int MAX_RETAINED_SCRATCH_CHARS = 1024;

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private static final class Scratch {

        boolean          inUse;
        int @Nullable [] rawBounds;

        int[] rawBounds(final int required) {
            if (rawBounds == null || rawBounds.length < required) {
                // 超出 MAX_RETAINED_SCRATCH_CHARS 的调用仍按需扩容以防止越界，但 finally 会立即丢弃不再驻留。
                rawBounds = new int[Math.max(required, 8)];
            }
            return rawBounds;
        }

    }

    static int[] planWaves(final int count,
                           final float[] centerX,
                           final float[] centerY,
                           final float[] bodyRadius,
                           final float[] effectRadius,
                           final boolean[] damaged) {
        if (count <= 0) {
            return new int[] {0};
        }
        final Scratch pooled = SCRATCH.get();
        final Scratch scratch;
        final boolean pooledUsed;
        if (pooled.inUse) {
            // 同线程重入：退化为独立局部暂存，绝不与在途调用互相踩脏。
            scratch = new Scratch();
            pooledUsed = false;
        } else {
            pooled.inUse = true;
            pooledUsed = true;
            scratch = pooled;
        }
        try {
            final int[] rawBounds = scratch.rawBounds(count + 1);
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
            final int[] result = new int[waveCount + 1];
            System.arraycopy(rawBounds, 0, result, 0, waveCount + 1);
            return result;
        } finally {
            if (pooledUsed) {
                pooled.inUse = false;
                if (pooled.rawBounds != null && pooled.rawBounds.length > MAX_RETAINED_SCRATCH_CHARS) {
                    pooled.rawBounds = null;
                }
            }
        }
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

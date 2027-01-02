package github.kasuminova.sectorbench.metrics;

import org.jspecify.annotations.Nullable;

public final class HullQuotaPlanner {

    public enum HullBucket {

        CAPITAL(0),
        CRUISER(1),
        DESTROYER(2),
        FRIGATE(3);

        private final int index;

        HullBucket(int index) {
            this.index = index;
        }

        public int index() {
            return index;
        }

    }

    public static final int           BUCKET_COUNT   = 4;
    private static final HullBucket[] GAP_FILL_ORDER = {
            HullBucket.FRIGATE,
            HullBucket.DESTROYER,
            HullBucket.CRUISER,
            HullBucket.CAPITAL
    };

    private HullQuotaPlanner() {
    }

    public static int[] computeQuotas(int sideTargetDp, int[] weights, boolean[] available) {
        int[] quotas = new int[BUCKET_COUNT];
        if (sideTargetDp <= 0) {
            return quotas;
        }

        int activeWeightSum = 0;
        int availableCount = 0;
        for (int i = 0; i < BUCKET_COUNT; i++) {
            if (available[i]) {
                availableCount++;
                activeWeightSum += Math.max(0, weights[i]);
            }
        }
        if (availableCount == 0) {
            return quotas;
        }

        int assigned = 0;
        int lastAvailable = -1;
        for (int i = 0; i < BUCKET_COUNT; i++) {
            if (!available[i]) {
                continue;
            }
            lastAvailable = i;
            double ratio = activeWeightSum > 0
                    ? Math.max(0, weights[i]) / (double) activeWeightSum
                    : 1.0 / availableCount;
            int quota = (int) Math.floor(sideTargetDp * ratio);
            quotas[i] = quota;
            assigned += quota;
        }

        int remainder = sideTargetDp - assigned;
        if (remainder > 0 && lastAvailable >= 0) {
            // 余数优先补给最小可用舰级（通常是护卫舰），便于精准填满 DP 尾差。
            quotas[lastAvailable] += remainder;
        }
        return quotas;
    }

    public static @Nullable HullBucket pickNextBucket(
                                                      int sideTargetDp,
                                                      int[] currentDpByBucket,
                                                      int[] weights,
                                                      boolean[] available) {
        int totalCurrentDp = 0;
        for (int i = 0; i < BUCKET_COUNT; i++) {
            totalCurrentDp += Math.max(0, currentDpByBucket[i]);
        }
        if (totalCurrentDp >= sideTargetDp) {
            return null;
        }

        int[] quotas = computeQuotas(sideTargetDp, weights, available);
        HullBucket best = null;
        double bestDeficitRatio = -1.0;

        for (HullBucket bucket : HullBucket.values()) {
            int idx = bucket.index();
            if (!available[idx] || quotas[idx] <= 0) {
                continue;
            }
            int deficit = quotas[idx] - currentDpByBucket[idx];
            if (deficit <= 0) {
                continue;
            }
            double ratio = deficit / (double) quotas[idx];
            // 相同欠缺比例时优先中小船，避免开局前几艘全由主力舰占满。
            if (ratio > bestDeficitRatio + 1e-9
                    || (Math.abs(ratio - bestDeficitRatio) <= 1e-9 && best != null && idx > best.index())) {
                bestDeficitRatio = ratio;
                best = bucket;
            }
        }

        if (best != null) {
            return best;
        }

        // 所有非空舰级已达各自配额但总量仍有尾差时，用最小可用舰级精准补满，绝不额外超刷主力舰。
        for (HullBucket bucket : GAP_FILL_ORDER) {
            if (available[bucket.index()]) {
                return bucket;
            }
        }
        return null;
    }

}

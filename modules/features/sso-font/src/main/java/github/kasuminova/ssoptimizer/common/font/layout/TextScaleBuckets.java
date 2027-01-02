package github.kasuminova.ssoptimizer.common.font.layout;

import java.util.Locale;

public final class TextScaleBuckets {

    private static final int DEFAULT_SCALE_MILLIS = 1000;

    private static final float MIN_SCALE = 0.5f;
    private static final float MAX_SCALE = 4.0f;

    private static final int[] ANIMATION_BUCKETS_MILLIS = {
            500, 750, 1000, 1250, 1500, 1750, 2000, 2500, 3000, 4000
    };

    private static final int[] FLOATING_BUCKETS_MILLIS = {
            1000, 1500, 2000
    };

    private TextScaleBuckets() {
    }

    public static float bucketScale(final float scale) {
        return bucketScaleMillis(scale) / 1000.0f;
    }

    /**
     * 静态文本按 1‰ 精度匹配目标像素倍率，避免 18/21 等固定缩放被压到低分辨率桶后再拉伸发虚。
     */
    public static int bucketScaleMillis(final float scale) {
        if (!Float.isFinite(scale)) {
            return DEFAULT_SCALE_MILLIS;
        }
        final float clamped = Math.max(MIN_SCALE, Math.min(MAX_SCALE, scale));
        return Math.round(clamped * 1000.0f);
    }

    public static int animationBucketScaleMillis(final float scale) {
        if (!Float.isFinite(scale)) {
            return DEFAULT_SCALE_MILLIS;
        }
        return nearestBucket(scale, ANIMATION_BUCKETS_MILLIS);
    }

    public static int floatingBucketScaleMillis(final float scale) {
        if (!Float.isFinite(scale)) {
            return DEFAULT_SCALE_MILLIS;
        }
        return nearestBucket(scale, FLOATING_BUCKETS_MILLIS);
    }

    public static String bucketLabel(final int scaleMillis) {
        return String.format(Locale.ROOT, "%.3f", scaleMillis / 1000.0f);
    }

    public static boolean isIdentityScale(final float scale) {
        return bucketScaleMillis(scale) == DEFAULT_SCALE_MILLIS;
    }

    /**
     * 缓存键、栅格化参数和画布外扩必须使用同一量化值，避免描边几何错位。
     */
    public static float quantizeStrokeDevicePx(final float strokeWidthLogicalPx, final float bucketScale) {
        return Math.round(strokeWidthLogicalPx * bucketScale * 2f) * 0.5f;
    }

    private static int nearestBucket(final float scale, final int[] buckets) {
        final float clamped = Math.max(MIN_SCALE, Math.min(MAX_SCALE, scale)) * 1000.0f;
        int best = buckets[0];
        float bestDistance = Math.abs(clamped - best);
        for (int i = 1; i < buckets.length; i++) {
            final int candidate = buckets[i];
            final float distance = Math.abs(clamped - candidate);
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best;
    }

}

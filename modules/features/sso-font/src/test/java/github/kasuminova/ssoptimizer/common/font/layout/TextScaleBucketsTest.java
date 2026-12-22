package github.kasuminova.ssoptimizer.common.font.layout;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TextScaleBucketsTest {

    @Test
    void nonFiniteScalesFallBackToIdentityAndExtremesClampToRange() {
        assertEquals(1000, TextScaleBuckets.bucketScaleMillis(Float.NaN));
        assertEquals(1000, TextScaleBuckets.bucketScaleMillis(Float.POSITIVE_INFINITY));
        assertEquals(1000, TextScaleBuckets.bucketScaleMillis(Float.NEGATIVE_INFINITY));
        assertEquals(1000, TextScaleBuckets.floatingBucketScaleMillis(Float.NaN));

        final int minBucket = TextScaleBuckets.bucketScaleMillis(0.01f);
        final int maxBucket = TextScaleBuckets.bucketScaleMillis(100.0f);
        assertEquals(minBucket, TextScaleBuckets.bucketScaleMillis(0.5f));
        assertEquals(maxBucket, TextScaleBuckets.bucketScaleMillis(4.0f));
        assertTrue(maxBucket > minBucket);
    }

    @Test
    void equidistantMidpointSelectsHigherBucketAndMappingIsMonotonic() {
        int prev = TextScaleBuckets.bucketScaleMillis(0.25f);
        final Set<Integer> distinct = new HashSet<>();
        for (int i = 25; i <= 450; i++) {
            final int current = TextScaleBuckets.bucketScaleMillis(i / 100.0f);
            assertTrue(current >= prev, "分桶在 scale=" + (i / 100.0f) + " 出现回退");
            distinct.add(current);
            prev = current;
        }
        // 验证任意两个相邻桶的精确中点都向较高档位取整，防止字形降采样发糊。
        final int[] ordered = distinct.stream().mapToInt(Integer::intValue).sorted().toArray();
        assertTrue(ordered.length >= 2);
        for (int i = 0; i + 1 < ordered.length; i++) {
            final float midpoint = (ordered[i] + ordered[i + 1]) / 2000.0f;
            assertEquals(ordered[i + 1], TextScaleBuckets.bucketScaleMillis(midpoint),
                    "等距中点 " + midpoint + " 应向较高档位取整");
        }
    }

    @Test
    void floatingBucketsAreMonotonicSubsetOfRegularBuckets() {
        int prev = TextScaleBuckets.floatingBucketScaleMillis(0.25f);
        final Set<Integer> floatingDistinct = new HashSet<>();
        for (int i = 25; i <= 450; i++) {
            final float scale = i / 100.0f;
            final int current = TextScaleBuckets.floatingBucketScaleMillis(scale);
            assertTrue(current >= prev, "飘字分桶在 scale=" + scale + " 出现回退");
            floatingDistinct.add(current);
            prev = current;
        }
        for (final int bucket : floatingDistinct) {
            assertEquals(bucket, TextScaleBuckets.bucketScaleMillis(bucket / 1000.0f),
                    "飘字粗桶应与常规分桶档位对齐以便复用共享图集");
        }
        assertTrue(TextScaleBuckets.isIdentityScale(1.0f));
        assertFalse(TextScaleBuckets.isIdentityScale(1.5f));
    }
}

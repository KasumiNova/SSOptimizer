package github.kasuminova.sectorbench.metrics;

import github.kasuminova.sectorbench.metrics.HullQuotaPlanner.HullBucket;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class HullQuotaPlannerTest {

    @Test
    void distributesQuotasProportionallyAndReallocatesEmptyBuckets() {
        int[] weights = {20, 30, 25, 25};
        boolean[] allAvailable = {true, true, true, true};
        assertArrayEquals(new int[] {100, 150, 125, 125},
                HullQuotaPlanner.computeQuotas(500, weights, allAvailable));

        boolean[] noCapitals = {false, true, true, true};
        int[] quotas = HullQuotaPlanner.computeQuotas(400, weights, noCapitals);
        assertEquals(0, quotas[HullBucket.CAPITAL.index()]);
        assertEquals(400, quotas[0] + quotas[1] + quotas[2] + quotas[3]);
        assertEquals(150, quotas[HullBucket.CRUISER.index()]);
        assertEquals(125, quotas[HullBucket.DESTROYER.index()]);
        assertEquals(125, quotas[HullBucket.FRIGATE.index()]);
    }

    @Test
    void capsCapitalShareAndFillsRemainingDeficitWithSmallerHulls() {
        int[] weights = {20, 30, 25, 25};
        boolean[] available = {true, true, true, true};

        assertEquals(HullBucket.FRIGATE,
                HullQuotaPlanner.pickNextBucket(500, new int[] {0, 0, 0, 0}, weights, available));

        assertEquals(HullBucket.DESTROYER,
                HullQuotaPlanner.pickNextBucket(500, new int[] {100, 150, 40, 125}, weights, available));

        assertEquals(HullBucket.FRIGATE,
                HullQuotaPlanner.pickNextBucket(500, new int[] {120, 150, 125, 100}, weights, available));

        assertEquals(HullBucket.FRIGATE,
                HullQuotaPlanner.pickNextBucket(500, new int[] {100, 150, 125, 120}, weights, available));

        assertNull(HullQuotaPlanner.pickNextBucket(500, new int[] {100, 150, 125, 125}, weights, available));
    }

}

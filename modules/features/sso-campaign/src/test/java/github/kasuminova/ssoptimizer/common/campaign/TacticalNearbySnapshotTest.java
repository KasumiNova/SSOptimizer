package github.kasuminova.ssoptimizer.common.campaign;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TacticalNearbySnapshotTest {

    @Test
    void managesLazyPopulationReentrancyFrameInvalidationAndCleanup() {
        final TacticalNearbySnapshot<String> snapshot = new TacticalNearbySnapshot<>();
        final Object outerOwner = new Object();
        final Object innerOwner = new Object();
        final Object locA = new Object();
        final Object locB = new Object();

        assertFalse(snapshot.isActiveFor(outerOwner, 1L));
        assertFalse(snapshot.isActiveFor(null, 1L));

        snapshot.beginAdvance(outerOwner, 1L);
        assertTrue(snapshot.isActiveFor(outerOwner, 1L));
        assertFalse(snapshot.isActiveFor(outerOwner, 2L));
        assertFalse(snapshot.isPopulatedFor(locA));

        snapshot.beginPopulate(locA);
        snapshot.add("fleet_1", 10.0F, 20.0F, 15.0F, 50, false);
        assertTrue(snapshot.isPopulatedFor(locA));
        assertFalse(snapshot.isPopulatedFor(locB));
        assertEquals(1, snapshot.size());

        // 重入内层 beginAdvance 会接管快照并在结束时清空，外层随后自动退回非活跃状态。
        snapshot.beginAdvance(innerOwner, 1L);
        assertFalse(snapshot.isActiveFor(outerOwner, 1L));
        assertTrue(snapshot.isActiveFor(innerOwner, 1L));
        assertEquals(0, snapshot.size());
        assertNull(snapshot.fleetAt(0));

        snapshot.beginPopulate(locB);
        snapshot.add("fleet_inner", 0.0F, 0.0F, 5.0F, 30, true);
        snapshot.endAdvance(outerOwner);
        assertTrue(snapshot.isActiveFor(innerOwner, 1L));
        assertEquals(1, snapshot.size());

        snapshot.endAdvance(innerOwner);
        assertFalse(snapshot.isActiveFor(innerOwner, 1L));
        assertFalse(snapshot.isActiveFor(outerOwner, 1L));
        assertEquals(0, snapshot.size());
        assertNull(snapshot.fleetAt(0));
    }

    @Test
    void growsBeyondInitialCapacityAndPreservesParallelArrays() {
        final TacticalNearbySnapshot<String> snapshot = new TacticalNearbySnapshot<>();
        final Object owner = new Object();
        final Object loc = new Object();

        snapshot.beginAdvance(owner, 7L);
        snapshot.beginPopulate(loc);
        for (int i = 0; i < 100; i++) {
            snapshot.add("fleet_" + i, i * 10.0F, -i * 5.0F, 12.0F, i + 1, (i & 1) == 0);
        }

        assertEquals(100, snapshot.size());
        for (int i = 0; i < 100; i++) {
            assertEquals("fleet_" + i, snapshot.fleetAt(i));
            assertEquals(i + 1, snapshot.fleetPointsAt(i));
            assertEquals((i & 1) == 0, snapshot.isPlayerFactionAt(i));
            assertEquals(TacticalNearbySnapshot.RELATION_UNRESOLVED, snapshot.relationAt(i));
        }

        snapshot.endAdvance(owner);
        assertEquals(0, snapshot.size());
        assertNull(snapshot.fleetAt(0));
        assertNull(snapshot.fleetAt(99));
    }

    @Test
    void matchesVanillaRangeCheckAcrossNegativeNearFarHugeAndBoundaryBand() {
        assertFalse(TacticalNearbySnapshot.isWithinRange(0.0F, 0.0F, 10.0F, 0.0F, 0.0F, 10.0F, -25.0F));
        assertFalse(TacticalNearbySnapshot.isWithinRange(0.0F, 0.0F, 5.0F, 1.0F, 1.0F, 5.0F, -10.001F));

        assertFalse(TacticalNearbySnapshot.isWithinRange(0.0F, 0.0F, 20.0F, 5000.0F, 0.0F, 30.0F, 800.0F));
        assertTrue(TacticalNearbySnapshot.isWithinRange(0.0F, 0.0F, 20.0F, 100.0F, 0.0F, 30.0F, 800.0F));

        assertFalse(TacticalNearbySnapshot.isWithinRange(0.0F, 0.0F, 0.0F, 3.0e20F, 0.0F, 0.0F, 2.0e19F));
        assertTrue(TacticalNearbySnapshot.isWithinRange(0.0F, 0.0F, 0.0F, 1.0e19F, 0.0F, 0.0F, 2.0e19F));

        final float[] scales = {0.0F, 100.0F, 1500.0F, 50000.0F};
        for (final float base : scales) {
            final float targetRadius = 35.0F;
            final float otherRadius = 45.0F;
            final float maxRange = 600.0F + base * 0.25F;
            final float centerBoundary = maxRange + targetRadius + otherRadius;

            final float[] offsets = {
                    -5.0F, -0.01F, -5e-4F, -Math.ulp(centerBoundary),
                    0.0F,
                    Math.ulp(centerBoundary), 5e-4F, 0.01F, 5.0F
            };
            for (final float offset : offsets) {
                final float otherX = base + centerBoundary + offset;
                final float dx = base - otherX;
                final float vanillaDist = (float) Math.sqrt(dx * dx) - targetRadius - otherRadius;
                final boolean expected = !(vanillaDist > maxRange);
                final boolean actual = TacticalNearbySnapshot.isWithinRange(
                        base, 123.0F, targetRadius,
                        otherX, 123.0F, otherRadius,
                        maxRange);
                assertEquals(expected, actual, "Mismatch at base=" + base + ", offset=" + offset);
            }
        }
    }

}

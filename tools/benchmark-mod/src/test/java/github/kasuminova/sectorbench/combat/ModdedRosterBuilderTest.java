package github.kasuminova.sectorbench.combat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModdedRosterBuilderTest {

    @Test
    void enforcesPositiveUpperBoundAndRejectsNonPositiveFleetPoints() {
        assertFalse(ModdedRosterBuilder.isFleetPointsWithinLimit(0, 100));
        assertFalse(ModdedRosterBuilder.isFleetPointsWithinLimit(-10, 100));
        assertTrue(ModdedRosterBuilder.isFleetPointsWithinLimit(1, 100));
        assertTrue(ModdedRosterBuilder.isFleetPointsWithinLimit(99, 100));
        assertTrue(ModdedRosterBuilder.isFleetPointsWithinLimit(100, 100));
        assertFalse(ModdedRosterBuilder.isFleetPointsWithinLimit(101, 100));
        assertFalse(ModdedRosterBuilder.isFleetPointsWithinLimit(250, 100));
    }

    @Test
    void treatsNonPositiveLimitAsUnlimitedWhileStillRejectingNonPositiveFleetPoints() {
        assertFalse(ModdedRosterBuilder.isFleetPointsWithinLimit(0, 0));
        assertFalse(ModdedRosterBuilder.isFleetPointsWithinLimit(-1, -50));
        assertTrue(ModdedRosterBuilder.isFleetPointsWithinLimit(1, 0));
        assertTrue(ModdedRosterBuilder.isFleetPointsWithinLimit(101, 0));
        assertTrue(ModdedRosterBuilder.isFleetPointsWithinLimit(1000, -1));
    }

}

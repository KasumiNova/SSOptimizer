package ssoptimizer.standalone.host;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StandaloneStageTest {

    @Test
    void parsePositiveDimensionAcceptsTrimmedPositiveIntegersAndRejectsInvalidInputs() {
        assertEquals(1920, StandaloneStage.parsePositiveDimension("width", "1920"));
        assertEquals(1080, StandaloneStage.parsePositiveDimension("height", " 1080 "));

        assertThrows(IllegalArgumentException.class, () -> StandaloneStage.parsePositiveDimension("width", null));
        assertThrows(IllegalArgumentException.class, () -> StandaloneStage.parsePositiveDimension("width", ""));
        assertThrows(IllegalArgumentException.class, () -> StandaloneStage.parsePositiveDimension("width", "   "));
        assertThrows(IllegalArgumentException.class, () -> StandaloneStage.parsePositiveDimension("width", "0"));
        assertThrows(IllegalArgumentException.class, () -> StandaloneStage.parsePositiveDimension("height", "-720"));
        assertThrows(IllegalArgumentException.class, () -> StandaloneStage.parsePositiveDimension("width", "1920px"));
    }

    @Test
    void detectsEnabledModSetChangesIgnoringOrderDuplicatesAndBlanks() {
        assertFalse(StandaloneStage.hasEnabledModsChanged(Set.of("mod_a", "mod_b"), List.of("mod_b", " mod_a ", "mod_a", "")));
        assertFalse(StandaloneStage.hasEnabledModsChanged(Set.of(), List.of("   ")));
        assertTrue(StandaloneStage.hasEnabledModsChanged(Set.of("mod_a"), List.of("mod_a", "mod_b")));
        assertTrue(StandaloneStage.hasEnabledModsChanged(Set.of("mod_a", "mod_b"), List.of("mod_a")));
        assertTrue(StandaloneStage.hasEnabledModsChanged(Set.of("mod_a"), List.of("mod_c")));
    }

}

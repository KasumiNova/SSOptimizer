package github.kasuminova.ssoptimizer.util.mod;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModVersionTest {

    @Test
    void parsesAndComparesNumericAndSuffixedVersions() {
        ModVersion v110 = ModVersion.parseOrNull("1.10.1");
        ModVersion v112 = ModVersion.parseOrNull("v1.12.2");
        ModVersion v1120 = ModVersion.parseOrNull("1.12.2.0");
        assertNotNull(v110);
        assertNotNull(v112);
        assertNotNull(v1120);
        assertTrue(v110.compareTo(v112) < 0);
        assertEquals(0, v112.compareTo(v1120));
        assertEquals(v112, v1120);
        assertEquals(v112.hashCode(), v1120.hashCode());

        ModVersion rc7 = ModVersion.parseOrNull("0.98a-RC7");
        ModVersion rc8 = ModVersion.parseOrNull("0.98a-RC8");
        ModVersion release = ModVersion.parseOrNull("0.98.1");
        assertNotNull(rc7);
        assertNotNull(rc8);
        assertNotNull(release);
        assertTrue(rc7.compareTo(rc8) < 0);
        assertTrue(rc8.compareTo(release) < 0);
    }

    @Test
    void rejectsBlankAndMalformedVersions() {
        assertNull(ModVersion.parseOrNull(null));
        assertNull(ModVersion.parseOrNull("   "));
        assertNull(ModVersion.parseOrNull("1.2/3"));
        assertNull(ModVersion.parseOrNull("1.2.3!"));
    }

    @Test
    void evaluatesRangeConstraintsAndWildcards() {
        assertTrue(ModVersion.matchesRange("1.12.2", ">=1.10.0 <2.0.0"));
        assertTrue(ModVersion.matchesRange("1.10.0", ">=1.10.0, <2.0.0"));
        assertFalse(ModVersion.matchesRange("1.9.9", ">=1.10.0 <2.0.0"));
        assertFalse(ModVersion.matchesRange("2.0.0", ">=1.10.0 <2.0.0"));

        assertTrue(ModVersion.matchesRange("1.12.2", "1.12.x"));
        assertTrue(ModVersion.matchesRange("1.12.0", "1.12.*"));
        assertFalse(ModVersion.matchesRange("1.13.0", "1.12.x"));

        assertTrue(ModVersion.matchesRange("anything", "*"));
        assertTrue(ModVersion.matchesRange("anything", ""));
        assertFalse(ModVersion.matchesRange("", ">=1.0.0"));

        assertTrue(ModVersion.isValidRange(">=0.3.6 <1.0.0"));
        assertTrue(ModVersion.isValidRange("1.12.x"));
        assertTrue(ModVersion.isValidRange("=1.12.x"));
        assertFalse(ModVersion.isValidRange(">="));
        assertFalse(ModVersion.isValidRange(">=1.12.x"));
        assertFalse(ModVersion.isValidRange("<1.12.*"));
        assertFalse(ModVersion.isValidRange(",,,"));
        assertFalse(ModVersion.matchesRange("1.12.0", ">=1.12.x"));
        assertFalse(ModVersion.matchesRange("1.0.0", ",,,"));
        assertFalse(ModVersion.isValidRange(">=1.0/bad"));
    }

}

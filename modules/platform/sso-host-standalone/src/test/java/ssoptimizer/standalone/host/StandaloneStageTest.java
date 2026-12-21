package ssoptimizer.standalone.host;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StandaloneStageTest {
    @TempDir
    Path tempDir;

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
    void writeHandoffFileAtomicallyWritesAndReplacesUtf8PropertiesWithoutLeftoverTempFiles() throws IOException {
        Path handoff = tempDir.resolve("nested/launch-handoff.properties");
        Properties first = StandaloneStage.buildLaunchProperties(2560, 1440, true, false, 4, 1.25f);
        StandaloneStage.writeHandoffFile(handoff, first);

        Properties loadedFirst = loadProperties(handoff);
        assertEquals("launch", loadedFirst.getProperty("action"));
        assertEquals("2560", loadedFirst.getProperty("width"));
        assertEquals("1440", loadedFirst.getProperty("height"));
        assertEquals("true", loadedFirst.getProperty("fullscreen"));
        assertEquals("false", loadedFirst.getProperty("sound"));
        assertEquals("4", loadedFirst.getProperty("aaSamples"));
        assertEquals("1.25", loadedFirst.getProperty("screenScale"));

        Properties second = StandaloneStage.buildActionProperties("restart");
        StandaloneStage.writeHandoffFile(handoff, second);

        Properties loadedSecond = loadProperties(handoff);
        assertEquals("restart", loadedSecond.getProperty("action"));
        assertEquals(1, loadedSecond.size());

        try (var entries = Files.list(handoff.getParent())) {
            var files = entries.toList();
            assertEquals(1, files.size());
            assertEquals(handoff.getFileName(), files.getFirst().getFileName());
        }
    }

    @Test
    void detectsEnabledModSetChangesIgnoringOrderDuplicatesAndBlanks() {
        assertFalse(StandaloneStage.hasEnabledModsChanged(Set.of("mod_a", "mod_b"), List.of("mod_b", " mod_a ", "mod_a", "")));
        assertFalse(StandaloneStage.hasEnabledModsChanged(Set.of(), List.of("   ")));
        assertTrue(StandaloneStage.hasEnabledModsChanged(Set.of("mod_a"), List.of("mod_a", "mod_b")));
        assertTrue(StandaloneStage.hasEnabledModsChanged(Set.of("mod_a", "mod_b"), List.of("mod_a")));
        assertTrue(StandaloneStage.hasEnabledModsChanged(Set.of("mod_a"), List.of("mod_c")));
    }

    private static Properties loadProperties(Path file) throws IOException {
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        return props;
    }
}

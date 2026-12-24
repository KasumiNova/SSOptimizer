package github.kasuminova.ssoptimizer.util.io;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ResourcePathsTest {

    @Test
    void normalizesSeparatorsLeadingPrefixesAndDuplicateSlashes() {
        assertEquals("", ResourcePaths.normalize(null));
        assertEquals("", ResourcePaths.normalize(""));
        assertEquals("", ResourcePaths.normalize("/"));
        assertEquals("", ResourcePaths.normalize("///././"));
        assertEquals("graphics/ships/onslaught.png", ResourcePaths.normalize("graphics/ships/onslaught.png"));
        assertEquals("graphics/ships/onslaught.png", ResourcePaths.normalize("\\graphics\\\\ships//onslaught.png"));
        assertEquals("graphics/ships/onslaught.png", ResourcePaths.normalize("././graphics//ships\\onslaught.png"));
        assertEquals("data/config/settings.json", ResourcePaths.normalize("/./data///config/settings.json"));
        assertEquals("../parent/file.txt", ResourcePaths.normalize("./../parent//file.txt"));
    }
}

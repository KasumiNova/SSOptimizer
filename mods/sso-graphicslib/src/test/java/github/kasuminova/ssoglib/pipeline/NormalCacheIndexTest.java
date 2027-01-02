package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NormalCacheIndexTest {

    @Test
    void saveAndReloadRoundTripAndFingerprintCheck(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("normal-cache-index.tsv");
        NormalCacheIndex index = new NormalCacheIndex();
        NormalCacheIndex.Entry entry = new NormalCacheIndex.Entry(
                "cache/ship_a___SHIP_normal.png",
                "/mods/sample/graphics/ships/a.png",
                4096L,
                1700000000000L,
                128,
                256
        );
        index.put(entry);
        assertTrue(index.isDirty());
        index.save(file);
        assertFalse(index.isDirty());

        NormalCacheIndex reloaded = NormalCacheIndex.load(file);
        assertEquals(1, reloaded.size());
        NormalCacheIndex.Entry loaded = reloaded.get("cache/ship_a___SHIP_normal.png");
        assertNotNull(loaded);
        assertTrue(loaded.matchesSource("/mods/sample/graphics/ships/a.png", 4096L, 1700000000000L));
        assertFalse(loaded.matchesSource("/mods/sample/graphics/ships/a.png", 4097L, 1700000000000L));
        assertFalse(loaded.matchesSource("/mods/sample/graphics/ships/a.png", 4096L, 1700000000001L));
        assertFalse(loaded.matchesSource("/mods/other/graphics/ships/a.png", 4096L, 1700000000000L));
    }

    @Test
    void ignoresWrongHeaderAndMalformedRows(@TempDir Path tempDir) throws Exception {
        Path badHeader = tempDir.resolve("bad-header.tsv");
        Files.writeString(badHeader, "# wrong-version\ncache/a.png\t/src/a.png\t10\t20\t32\t32\n", StandardCharsets.UTF_8);
        assertEquals(0, NormalCacheIndex.load(badHeader).size());

        Path mixed = tempDir.resolve("mixed.tsv");
        Files.writeString(mixed,
                "# sso-graphicslib-normal-index v1\n"
                        + "bad_row_without_tabs\n"
                        + "cache/zero.png\t/src/z.png\t10\t20\t0\t32\n"
                        + "cache/ok.png\t/src/ok.png\t123\t456\t64\t32\n",
                StandardCharsets.UTF_8);
        NormalCacheIndex loaded = NormalCacheIndex.load(mixed);
        assertEquals(1, loaded.size());
        assertNull(loaded.get("cache/zero.png"));
        assertNotNull(loaded.get("cache/ok.png"));
    }

}

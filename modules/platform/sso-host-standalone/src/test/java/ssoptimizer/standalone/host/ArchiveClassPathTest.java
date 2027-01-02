package ssoptimizer.standalone.host;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArchiveClassPathTest {

    @Test
    void decodeResourcePathReturnsSameInstanceWithoutPercent() {
        String raw = "com/fs/starfarer/combat/CombatMain.class";
        assertSame(raw, ArchiveClassPath.decodeResourcePath(raw));
    }

    @Test
    void decodeResourcePathDecodesAsciiAndMultiByteUtf8PercentSequences() {
        assertEquals("mods/My Mod/data/中文 贴图.png",
                ArchiveClassPath.decodeResourcePath("mods/My%20Mod/data/%E4%B8%AD%E6%96%87%20%E8%B4%B4%E5%9B%BE.png"));
        assertEquals("a%b/c%2/d%ZZ/e%",
                ArchiveClassPath.decodeResourcePath("a%b/c%2/d%ZZ/e%"));
    }

    @Test
    void addEntryTopSegmentsIndexesStandardAndMultiReleaseRoots() {
        Set<String> segments = new HashSet<>();
        ArchiveClassPath.addEntryTopSegments(segments, "com/example/Foo.class");
        ArchiveClassPath.addEntryTopSegments(segments, "root_file.properties");
        ArchiveClassPath.addEntryTopSegments(segments, "META-INF/versions/17/org/example/Bar.class");
        ArchiveClassPath.addEntryTopSegments(segments, "META-INF/MANIFEST.MF");

        assertTrue(segments.contains("com"));
        assertTrue(segments.contains("root_file.properties"));
        assertTrue(segments.contains("META-INF"));
        assertTrue(segments.contains("org"));
        assertNull(ArchiveClassPath.topSegment("/leading/slash"));
        assertEquals("data", ArchiveClassPath.topSegment("data/hulls/ship.ship"));
    }

}

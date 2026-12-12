package github.kasuminova.ssoptimizer.common.font;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

final class FontPackCacheTest {
    @TempDir
    Path tempDir;

    @Test
    void fileFingerprintDependsOnlyOnContentAcrossMtimeAndDirectoryChanges() throws IOException {
        final Path firstDir = Files.createDirectories(tempDir.resolve("install-a/fonts"));
        final Path secondDir = Files.createDirectories(tempDir.resolve("install-b/fonts"));
        final Path fontA = firstDir.resolve("MiSans-Regular.ttf");
        final Path fontB = secondDir.resolve("MiSans-Regular.ttf");

        final byte[] content = "dummy-ttf-content-v1".getBytes(StandardCharsets.UTF_8);
        Files.write(fontA, content);
        Files.write(fontB, content);
        Files.setLastModifiedTime(fontA, FileTime.fromMillis(1_700_000_000_000L));
        Files.setLastModifiedTime(fontB, FileTime.fromMillis(1_800_000_000_000L));

        final String fpA = FontPackCache.fileFingerprint(fontA);
        final String fpB = FontPackCache.fileFingerprint(fontB);
        assertEquals(fpA, fpB);

        Files.setLastModifiedTime(fontA, FileTime.fromMillis(1_900_000_000_000L));
        assertEquals(fpA, FontPackCache.fileFingerprint(fontA));

        Files.write(fontA, "dummy-ttf-content-v2".getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(fontA, FileTime.fromMillis(1_950_000_000_000L));
        assertNotEquals(fpA, FontPackCache.fileFingerprint(fontA));

        assertEquals("missing", FontPackCache.fileFingerprint(null));
        assertEquals("missing", FontPackCache.fileFingerprint(firstDir.resolve("absent.ttf")));
    }
}

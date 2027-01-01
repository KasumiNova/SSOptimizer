package github.kasuminova.ssoptimizer.util.io;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class AtomicFileWriterTest {
    @TempDir
    Path tempDir;

    @Test
    void writesAndReplacesTargetWithoutLeavingTempFiles() throws Exception {
        final Path target = tempDir.resolve("nested/cache.bin");
        AtomicFileWriter.write(target, "first", false);
        assertEquals("first", Files.readString(target, StandardCharsets.UTF_8));

        AtomicFileWriter.write(target, "second", false);
        assertEquals("second", Files.readString(target, StandardCharsets.UTF_8));

        try (var stream = Files.list(target.getParent())) {
            assertEquals(List.of(target), stream.toList());
        }
    }

    @Test
    void cleansUpTempFileAndPreservesTargetWhenWriterFails() throws Exception {
        final Path target = tempDir.resolve("existing.txt");
        AtomicFileWriter.write(target, "stable", false);

        assertThrows(IOException.class, () -> AtomicFileWriter.write(target, tmp -> {
            Files.writeString(tmp, "partial", StandardCharsets.UTF_8);
            throw new IOException("boom");
        }));

        assertEquals("stable", Files.readString(target, StandardCharsets.UTF_8));
        try (var stream = Files.list(tempDir)) {
            assertEquals(List.of(target), stream.toList());
        }
    }
}

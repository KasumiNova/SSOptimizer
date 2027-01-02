package ssoptimizer.standalone.launch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class GameProcessLogTest {

    @Test
    void formatsReadableTimestampAndCollisionSequence() {
        final Instant ts = Instant.parse("2027-01-01T10:05:55Z");
        assertEquals("launcher-2027-01-01_18-05-55.log",
                GameProcessLog.formatLogFileName("launcher", ts, ZoneOffset.ofHours(8), 1));
        assertEquals("launcher-2027-01-01_18-05-55-2.log",
                GameProcessLog.formatLogFileName("launcher", ts, ZoneOffset.ofHours(8), 2));
        assertEquals("launcher-diagnostic-2027-01-01_10-05-55-3.log",
                GameProcessLog.formatLogFileName("launcher-diagnostic", ts, ZoneOffset.UTC, 3));
    }

    @Test
    void incrementsSequenceAtomicallyOnSameSecondCollision(@TempDir final Path tempDir) throws IOException {
        final Instant ts = Instant.parse("2027-01-01T10:05:55Z");
        final GameProcessLog.CreatedLog first = GameProcessLog.createUniqueLog(tempDir, "launcher", ts, ZoneOffset.UTC);
        final GameProcessLog.CreatedLog second = GameProcessLog.createUniqueLog(tempDir, "launcher", ts, ZoneOffset.UTC);
        try (var out1 = first.output(); var out2 = second.output()) {
            assertEquals("launcher-2027-01-01_10-05-55.log", first.path().getFileName().toString());
            assertEquals("launcher-2027-01-01_10-05-55-2.log", second.path().getFileName().toString());
            assertNotEquals(first.path(), second.path());
            assertTrue(Files.isRegularFile(first.path()));
            assertTrue(Files.isRegularFile(second.path()));
        }
    }

}

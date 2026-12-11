package github.kasuminova.ssoptimizer.common.font.layout;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TextLayoutDiagnosticsTest {
    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        SsoConfig.resetForTests();
        TextLayoutDiagnostics.resetForTests();
    }

    @Test
    void disabledDiagnosticsDoNotCollectV2Stats() {
        TextLayoutDiagnostics.recordV2Render(3, 42, 15.0f);

        assertEquals("", TextLayoutDiagnostics.snapshotSummary());
    }

    @Test
    void enabledDiagnosticsAggregateV2RenderStats() throws Exception {
        final Path configFile = tempDir.resolve("verbose.json");
        Files.writeString(configFile, """
                {
                  "schemaVersion": 1,
                  "values": {
                    "log.verbose": true
                  }
                }
                """, StandardCharsets.UTF_8);
        SsoConfig.reloadFrom(configFile);

        TextLayoutDiagnostics.recordV2Render(3, 42, 15.0f);
        TextLayoutDiagnostics.recordV2Render(1, 10, 15.0f);

        final String summary = TextLayoutDiagnostics.snapshotSummary();
        assertTrue(summary.contains("v2RenderCalls=2"));
        assertTrue(summary.contains("v2Passes=4"));
        assertTrue(summary.contains("v2Quads=52"));
        assertTrue(summary.contains("requestedFontSizes=15.000x2"));
    }
}

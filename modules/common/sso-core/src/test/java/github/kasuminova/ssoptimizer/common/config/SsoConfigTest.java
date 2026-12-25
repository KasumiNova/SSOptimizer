package github.kasuminova.ssoptimizer.common.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SsoConfigTest {

    @Test
    void parseJsonFillsMissingFieldsAndIgnoresUnknownKeys() {
        final String json = """
                {
                  "schemaVersion": 3,
                  "values": {
                    "render.shieldOpt": false,
                    "combat.autofireMode": "VANILLA",
                    "runtime.workerThreads": 6,
                    "loading.texCompressThreads": 8,
                    "font.cjkFont": "fonts:MiSans-Regular.ttf#0",
                    "unknown.legacyKey": true
                  }
                }
                """;
        final SsoConfigData data = SsoConfig.parseJson(json, "test-partial");

        assertFalse(data.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertEquals("vanilla", data.getString(SsoConfigSchema.COMBAT_AUTOFIRE_MODE));
        assertEquals(6, data.getInt(SsoConfigSchema.RUNTIME_WORKER_THREADS));
        assertEquals(8, data.getInt(SsoConfigSchema.LOADING_TEX_COMPRESS_THREADS));
        assertEquals("fonts:MiSans-Regular.ttf#0", data.getString(SsoConfigSchema.FONT_CJK_FONT));
        assertEquals(SsoConfigSchema.RENDER_THREAD_SEPARATION.defaultValue(),
                data.getBoolean(SsoConfigSchema.RENDER_THREAD_SEPARATION));
        assertEquals(SsoConfigSchema.LOADING_SPEC_PREFETCH_MB.defaultValue(),
                data.getInt(SsoConfigSchema.LOADING_SPEC_PREFETCH_MB));
    }

    @Test
    void parseJsonFallsBackInvalidValuesIndividuallyAndHandlesCorruptJson() {
        final String invalidFieldsJson = """
                {
                  "schemaVersion": 3,
                  "values": {
                    "render.shieldOpt": "not-a-bool",
                    "combat.autofireMode": "unsupported",
                    "runtime.workerThreads": 999,
                    "loading.texCompressThreads": 999,
                    "loading.specPrefetchMb": 12.5,
                    "save.progressFps": 60
                  }
                }
                """;
        final SsoConfigData partial = SsoConfig.parseJson(invalidFieldsJson, "test-invalid-fields");

        assertTrue(partial.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertEquals("all", partial.getString(SsoConfigSchema.COMBAT_AUTOFIRE_MODE));
        assertEquals(0, partial.getInt(SsoConfigSchema.RUNTIME_WORKER_THREADS));
        assertEquals(0, partial.getInt(SsoConfigSchema.LOADING_TEX_COMPRESS_THREADS));
        assertEquals(512, partial.getInt(SsoConfigSchema.LOADING_SPEC_PREFETCH_MB));
        assertEquals(60, partial.getInt(SsoConfigSchema.SAVE_PROGRESS_FPS));

        final SsoConfigData corrupt = SsoConfig.parseJson("{broken json", "test-corrupt");
        assertEquals(SsoConfigData.defaults(), corrupt);

        final SsoConfigData empty = SsoConfig.parseJson("   ", "test-empty");
        assertEquals(SsoConfigData.defaults(), empty);
    }

    @Test
    void migratesLegacyV2FontDefaultsWhilePreservingUserCustomValues() {
        final String legacyDefaultJson = """
                {
                  "schemaVersion": 2,
                  "values": {
                    "font.sizeScale": 95,
                    "font.cjkSizeScale": 95,
                    "font.smallSizeScale": 100,
                    "font.verticalOffset": 2
                  }
                }
                """;
        final SsoConfigData migrated = SsoConfig.parseJson(legacyDefaultJson, "test-v2-defaults");
        assertEquals(100, migrated.getInt(SsoConfigSchema.FONT_SIZE_SCALE));
        assertEquals(95, migrated.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(100, migrated.getInt(SsoConfigSchema.FONT_SMALL_SIZE_SCALE));
        assertEquals(3, migrated.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));

        final String legacyCustomJson = """
                {
                  "schemaVersion": 2,
                  "values": {
                    "font.sizeScale": 85,
                    "font.verticalOffset": -4
                  }
                }
                """;
        final SsoConfigData preserved = SsoConfig.parseJson(legacyCustomJson, "test-v2-custom");
        assertEquals(85, preserved.getInt(SsoConfigSchema.FONT_SIZE_SCALE));
        assertEquals(-4, preserved.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));

        final String v3ExplicitJson = """
                {
                  "schemaVersion": 3,
                  "values": {
                    "font.sizeScale": 95,
                    "font.verticalOffset": 2
                  }
                }
                """;
        final SsoConfigData v3Kept = SsoConfig.parseJson(v3ExplicitJson, "test-v3-explicit");
        assertEquals(95, v3Kept.getInt(SsoConfigSchema.FONT_SIZE_SCALE));
        assertEquals(2, v3Kept.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));
    }

    @Test
    void reloadFromPersistsMigratedSchemaVersionToDisk(@TempDir final Path tempDir) throws Exception {
        final Path configFile = tempDir.resolve("ssoptimizer.json");
        Files.writeString(configFile, """
                {
                  "schemaVersion": 2,
                  "values": {
                    "font.sizeScale": 95,
                    "font.verticalOffset": 2
                  }
                }
                """, StandardCharsets.UTF_8);

        try {
            SsoConfig.reloadFrom(configFile);
            assertEquals(100, SsoConfig.getInt(SsoConfigSchema.FONT_SIZE_SCALE));
            assertEquals(3, SsoConfig.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));

            final String rewritten = Files.readString(configFile, StandardCharsets.UTF_8);
            assertTrue(rewritten.contains("\"schemaVersion\": 3"));
            assertTrue(rewritten.contains("\"font.sizeScale\": 100"));
            assertTrue(rewritten.contains("\"font.verticalOffset\": 3"));
        } finally {
            SsoConfig.resetForTests();
        }
    }
}

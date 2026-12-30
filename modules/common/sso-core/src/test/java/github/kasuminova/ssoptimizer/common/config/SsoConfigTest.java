package github.kasuminova.ssoptimizer.common.config;

import org.junit.jupiter.api.Test;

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
        assertEquals(SsoConfigSchema.RENDER_WEAPON_ATLAS.defaultValue(),
                data.getBoolean(SsoConfigSchema.RENDER_WEAPON_ATLAS));
        assertEquals(SsoConfigSchema.RENDER_FORCE_MODERN_ON_INTEL.defaultValue(),
                data.getBoolean(SsoConfigSchema.RENDER_FORCE_MODERN_ON_INTEL));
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
    void migratesLegacyFontDefaultsWhilePreservingUserCustomValues() {
        final String legacyV2DefaultJson = """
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
        final SsoConfigData migratedV2 = SsoConfig.parseJson(legacyV2DefaultJson, "test-v2-defaults");
        assertEquals(95, migratedV2.getInt(SsoConfigSchema.FONT_LARGE_SIZE_SCALE));
        assertEquals(100, migratedV2.getInt(SsoConfigSchema.FONT_BODY_SIZE_SCALE));
        assertEquals(100, migratedV2.getInt(SsoConfigSchema.FONT_COMPACT_SIZE_SCALE));
        assertEquals(95, migratedV2.getInt(SsoConfigSchema.FONT_SMALL_SIZE_SCALE));
        assertEquals(100, migratedV2.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(-3, migratedV2.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));

        final String legacyV3DefaultJson = """
                {
                  "schemaVersion": 3,
                  "values": {
                    "font.sizeScale": 100,
                    "font.cjkSizeScale": 95,
                    "font.smallSizeScale": 100,
                    "font.verticalOffset": 3
                  }
                }
                """;
        final SsoConfigData migratedV3 = SsoConfig.parseJson(legacyV3DefaultJson, "test-v3-defaults");
        assertEquals(95, migratedV3.getInt(SsoConfigSchema.FONT_LARGE_SIZE_SCALE));
        assertEquals(100, migratedV3.getInt(SsoConfigSchema.FONT_BODY_SIZE_SCALE));
        assertEquals(100, migratedV3.getInt(SsoConfigSchema.FONT_COMPACT_SIZE_SCALE));
        assertEquals(95, migratedV3.getInt(SsoConfigSchema.FONT_SMALL_SIZE_SCALE));
        assertEquals(100, migratedV3.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(-3, migratedV3.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));

        final String legacyV4DefaultJson = """
                {
                  "schemaVersion": 4,
                  "values": {
                    "font.sizeScale": 100,
                    "font.cjkSizeScale": 95,
                    "font.smallSizeScale": 100,
                    "font.verticalOffset": 0
                  }
                }
                """;
        final SsoConfigData migratedV4 = SsoConfig.parseJson(legacyV4DefaultJson, "test-v4-defaults");
        assertEquals(95, migratedV4.getInt(SsoConfigSchema.FONT_LARGE_SIZE_SCALE));
        assertEquals(95, migratedV4.getInt(SsoConfigSchema.FONT_SMALL_SIZE_SCALE));
        assertEquals(100, migratedV4.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(-3, migratedV4.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));

        final String legacyCustomJson = """
                {
                  "schemaVersion": 4,
                  "values": {
                    "font.sizeScale": 85,
                    "font.cjkSizeScale": 105,
                    "font.smallSizeScale": 115,
                    "font.verticalOffset": -4
                  }
                }
                """;
        final SsoConfigData preserved = SsoConfig.parseJson(legacyCustomJson, "test-v4-custom");
        assertEquals(85, preserved.getInt(SsoConfigSchema.FONT_LARGE_SIZE_SCALE));
        assertEquals(85, preserved.getInt(SsoConfigSchema.FONT_BODY_SIZE_SCALE));
        assertEquals(85, preserved.getInt(SsoConfigSchema.FONT_COMPACT_SIZE_SCALE));
        assertEquals(115, preserved.getInt(SsoConfigSchema.FONT_SMALL_SIZE_SCALE));
        assertEquals(105, preserved.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(-4, preserved.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));

        final String v5ExplicitJson = """
                {
                  "schemaVersion": 5,
                  "values": {
                    "font.largeSizeScale": 90,
                    "font.bodySizeScale": 105,
                    "font.compactSizeScale": 110,
                    "font.smallSizeScale": 120,
                    "font.cjkSizeScale": 95,
                    "font.verticalOffset": 3
                  }
                }
                """;
        final SsoConfigData v5Kept = SsoConfig.parseJson(v5ExplicitJson, "test-v5-explicit");
        assertEquals(90, v5Kept.getInt(SsoConfigSchema.FONT_LARGE_SIZE_SCALE));
        assertEquals(105, v5Kept.getInt(SsoConfigSchema.FONT_BODY_SIZE_SCALE));
        assertEquals(110, v5Kept.getInt(SsoConfigSchema.FONT_COMPACT_SIZE_SCALE));
        assertEquals(120, v5Kept.getInt(SsoConfigSchema.FONT_SMALL_SIZE_SCALE));
        assertEquals(95, v5Kept.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(3, v5Kept.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));
    }

    @Test
    void migratesLegacyDeferredScriptLoadingDefaultAndPreservesExplicitV6Choice() {
        final String legacyV5DefaultTrueJson = """
                {
                  "schemaVersion": 5,
                  "values": {
                    "loading.deferredScriptLoading": true
                  }
                }
                """;
        final SsoConfigData migratedV5 = SsoConfig.parseJson(legacyV5DefaultTrueJson, "test-v5-deferred-true");
        assertFalse(migratedV5.getBoolean(SsoConfigSchema.LOADING_DEFERRED_SCRIPT_LOADING));

        final String legacyV5FalseJson = """
                {
                  "schemaVersion": 5,
                  "values": {
                    "loading.deferredScriptLoading": false
                  }
                }
                """;
        final SsoConfigData keptV5False = SsoConfig.parseJson(legacyV5FalseJson, "test-v5-deferred-false");
        assertFalse(keptV5False.getBoolean(SsoConfigSchema.LOADING_DEFERRED_SCRIPT_LOADING));

        final String v6ExplicitTrueJson = """
                {
                  "schemaVersion": 6,
                  "values": {
                    "loading.deferredScriptLoading": true
                  }
                }
                """;
        final SsoConfigData keptV6True = SsoConfig.parseJson(v6ExplicitTrueJson, "test-v6-deferred-true");
        assertTrue(keptV6True.getBoolean(SsoConfigSchema.LOADING_DEFERRED_SCRIPT_LOADING));
    }
}

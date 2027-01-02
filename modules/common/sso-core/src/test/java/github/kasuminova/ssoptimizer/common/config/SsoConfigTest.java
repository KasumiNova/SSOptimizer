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
        assertEquals("fonts:MiSans-Regular.ttf#0", data.getString(SsoConfigSchema.FONT_ROLE_GLOBAL_CHAIN));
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
                  "schemaVersion": 7,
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
    void migratesLegacyFontDefaultsAndChainsWhilePreservingCustomValues() {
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
        assertEquals(95, migratedV2.getInt(SsoConfigSchema.FONT_ROLE_TITLE_BOLD_SCALE));
        assertEquals(100, migratedV2.getInt(SsoConfigSchema.FONT_ROLE_BODY_REGULAR_SCALE));
        assertEquals(100, migratedV2.getInt(SsoConfigSchema.FONT_ROLE_TITLE_REGULAR_SCALE));
        assertEquals(95, migratedV2.getInt(SsoConfigSchema.FONT_ROLE_TACTICAL_MONO_SCALE));
        assertEquals(100, migratedV2.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(-3, migratedV2.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));

        final String legacyV4CustomJson = """
                {
                  "schemaVersion": 4,
                  "values": {
                    "font.sizeScale": 85,
                    "font.cjkSizeScale": 105,
                    "font.smallSizeScale": 115,
                    "font.verticalOffset": -4,
                    "font.uiFont": "fonts:CustomUi.ttf",
                    "font.cjkFont": "fonts:BodyCjk.ttf",
                    "font.titleFont": "fonts:TitleLatin.ttf",
                    "font.titleCjkFont": "fonts:TitleCjk.ttf",
                    "font.monoFont": "fonts:MonoLatin.ttf"
                  }
                }
                """;
        final SsoConfigData preserved = SsoConfig.parseJson(legacyV4CustomJson, "test-v4-custom");
        assertEquals(85, preserved.getInt(SsoConfigSchema.FONT_ROLE_TITLE_BOLD_SCALE));
        assertEquals(85, preserved.getInt(SsoConfigSchema.FONT_ROLE_BODY_REGULAR_SCALE));
        assertEquals(85, preserved.getInt(SsoConfigSchema.FONT_ROLE_TITLE_REGULAR_SCALE));
        assertEquals(115, preserved.getInt(SsoConfigSchema.FONT_ROLE_TACTICAL_MONO_SCALE));
        assertEquals(105, preserved.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(-4, preserved.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));
        assertEquals("fonts:CustomUi.ttf|fonts:BodyCjk.ttf",
                preserved.getString(SsoConfigSchema.FONT_ROLE_GLOBAL_CHAIN));
        assertEquals("fonts:TitleLatin.ttf|fonts:TitleCjk.ttf",
                preserved.getString(SsoConfigSchema.FONT_ROLE_TITLE_REGULAR_CHAIN));
        assertEquals("fonts:TitleLatin.ttf|fonts:TitleCjk.ttf",
                preserved.getString(SsoConfigSchema.FONT_ROLE_TITLE_BOLD_CHAIN));
        assertEquals("fonts:TitleLatin.ttf|fonts:TitleCjk.ttf",
                preserved.getString(SsoConfigSchema.FONT_ROLE_COMBAT_FLOATING_CHAIN));
        assertEquals("fonts:MonoLatin.ttf|fonts:BodyCjk.ttf",
                preserved.getString(SsoConfigSchema.FONT_ROLE_TACTICAL_MONO_CHAIN));

        final String v6TierJson = """
                {
                  "schemaVersion": 6,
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
        final SsoConfigData migratedV6 = SsoConfig.parseJson(v6TierJson, "test-v6-tiers");
        assertEquals(90, migratedV6.getInt(SsoConfigSchema.FONT_ROLE_BODY_EMPHASIS_SCALE));
        assertEquals(90, migratedV6.getInt(SsoConfigSchema.FONT_ROLE_TITLE_BOLD_SCALE));
        assertEquals(90, migratedV6.getInt(SsoConfigSchema.FONT_ROLE_COMBAT_FLOATING_SCALE));
        assertEquals(105, migratedV6.getInt(SsoConfigSchema.FONT_ROLE_BODY_REGULAR_SCALE));
        assertEquals(110, migratedV6.getInt(SsoConfigSchema.FONT_ROLE_TITLE_REGULAR_SCALE));
        assertEquals(110, migratedV6.getInt(SsoConfigSchema.FONT_ROLE_AUX_SMALL_SCALE));
        assertEquals(120, migratedV6.getInt(SsoConfigSchema.FONT_ROLE_TACTICAL_MONO_SCALE));
        assertEquals(95, migratedV6.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(3, migratedV6.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));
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

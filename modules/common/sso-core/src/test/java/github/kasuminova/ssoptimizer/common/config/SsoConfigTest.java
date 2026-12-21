package github.kasuminova.ssoptimizer.common.config;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SsoConfigTest {
    @TempDir
    Path tempDir;

    private final List<Consumer<SsoConfigData>> registeredListeners = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (final Consumer<SsoConfigData> listener : registeredListeners) {
            SsoConfig.removeChangeListener(listener);
        }
        registeredListeners.clear();
        System.clearProperty(SsoConfig.CONFIG_FILE_PROPERTY);
        SsoConfig.resetForTests();
    }

    @Test
    void parseJsonFillsMissingFieldsAndIgnoresUnknownKeys() {
        final String json = """
                {
                  "schemaVersion": 2,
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
                  "schemaVersion": 2,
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
    void saveAndApplyWritesAtomicallyNotifiesLiveListenersAndDetectsRestartRequired() throws Exception {
        final Path file = tempDir.resolve("roundtrip.json");
        SsoConfig.reloadFrom(file);
        assertFalse(Files.exists(file), "reloadFrom 默认不应在磁盘创建不存在的文件");

        final List<SsoConfigData> received = new ArrayList<>();
        final Consumer<SsoConfigData> listener = received::add;
        registeredListeners.add(listener);
        SsoConfig.addChangeListener(listener);

        final SsoConfigData liveDraft = SsoConfig.fileSnapshot()
                .with(SsoConfigSchema.RENDER_SHIELD_OPT, false)
                .with(SsoConfigSchema.SAVE_PROGRESS_FPS, 60);

        final SsoConfig.SaveResult liveResult = SsoConfig.saveAndApply(liveDraft);
        assertTrue(liveResult.success());
        assertFalse(liveResult.restartRequired(), "仅改动 LIVE 项时不应要求重启");
        assertEquals(List.of(SsoConfigSchema.RENDER_SHIELD_OPT, SsoConfigSchema.SAVE_PROGRESS_FPS),
                liveResult.changedOptions());
        assertEquals(1, received.size());
        assertFalse(received.getFirst().getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertEquals(60, received.getFirst().getInt(SsoConfigSchema.SAVE_PROGRESS_FPS));
        assertTrue(Files.exists(file));

        final SsoConfigData reloadedFromDisk = SsoConfig.parseJson(
                Files.readString(file, StandardCharsets.UTF_8), file.toString());
        assertFalse(reloadedFromDisk.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertEquals(60, reloadedFromDisk.getInt(SsoConfigSchema.SAVE_PROGRESS_FPS));

        final SsoConfigData restartDraft = SsoConfig.fileSnapshot()
                .with(SsoConfigSchema.LOADING_TEX_COMPRESS, true);
        final SsoConfig.SaveResult restartResult = SsoConfig.saveAndApply(restartDraft);
        assertTrue(restartResult.success());
        assertTrue(restartResult.restartRequired());
        assertEquals(List.of(SsoConfigSchema.LOADING_TEX_COMPRESS), restartResult.changedOptions());
        assertEquals(2, received.size());
    }

    @Test
    void explicitConfigFilePropertyAutoCreatesDefaultFileOnInit() throws Exception {
        final Path explicitFile = tempDir.resolve("nested/auto-created.json");
        assertFalse(Files.exists(explicitFile));
        System.setProperty(SsoConfig.CONFIG_FILE_PROPERTY, explicitFile.toString());

        SsoConfig.resetForTests();

        assertEquals(explicitFile.toAbsolutePath().normalize(), SsoConfig.configFile());
        assertTrue(Files.exists(explicitFile));
        final SsoConfigData parsed = SsoConfig.parseJson(
                Files.readString(explicitFile, StandardCharsets.UTF_8), explicitFile.toString());
        assertEquals(SsoConfigData.defaults(), parsed);
    }

    @Test
    void reloadFromMigratesV1FontDefaultsPreservesCustomValuesAndRewritesToV2() throws Exception {
        final Path legacyFile = tempDir.resolve("legacy-v1.json");
        final String legacyJson = """
                {
                  "schemaVersion": 1,
                  "values": {
                    "font.outlineStyle": "auto",
                    "font.outlineWidth": 60,
                    "font.outlineAlpha": 65,
                    "font.gamma": 145,
                    "font.weight": 20,
                    "font.sizeScale": 100,
                    "font.cjkSizeScale": 105,
                    "font.smallSizeScale": 100,
                    "font.letterSpacing": 0,
                    "font.verticalOffset": 0
                  }
                }
                """;
        Files.writeString(legacyFile, legacyJson, StandardCharsets.UTF_8);

        SsoConfig.reloadFrom(legacyFile);

        final SsoConfigData migrated = SsoConfig.current();
        assertEquals(SsoConfigSchema.FONT_OUTLINE_WIDTH.defaultValue(),
                migrated.getInt(SsoConfigSchema.FONT_OUTLINE_WIDTH));
        assertEquals(SsoConfigSchema.FONT_WEIGHT.defaultValue(),
                migrated.getInt(SsoConfigSchema.FONT_WEIGHT));
        assertEquals(SsoConfigSchema.FONT_SIZE_SCALE.defaultValue(),
                migrated.getInt(SsoConfigSchema.FONT_SIZE_SCALE));
        assertEquals(SsoConfigSchema.FONT_CJK_SIZE_SCALE.defaultValue(),
                migrated.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(SsoConfigSchema.FONT_VERTICAL_OFFSET.defaultValue(),
                migrated.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));

        final JsonObject rewrittenRoot = JsonParser.parseString(
                Files.readString(legacyFile, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(SsoConfig.SCHEMA_VERSION, rewrittenRoot.get("schemaVersion").getAsInt());
        final JsonObject rewrittenValues = rewrittenRoot.getAsJsonObject("values");
        assertEquals(SsoConfigSchema.FONT_OUTLINE_WIDTH.defaultValue(),
                rewrittenValues.get(SsoConfigSchema.FONT_OUTLINE_WIDTH.key()).getAsInt());

        final Path customFile = tempDir.resolve("legacy-v1-custom.json");
        final String customJson = """
                {
                  "schemaVersion": 1,
                  "values": {
                    "font.outlineStyle": "off",
                    "font.outlineWidth": 80,
                    "font.weight": 35,
                    "font.sizeScale": 110,
                    "font.cjkSizeScale": 90,
                    "font.verticalOffset": -3
                  }
                }
                """;
        Files.writeString(customFile, customJson, StandardCharsets.UTF_8);

        SsoConfig.reloadFrom(customFile);

        final SsoConfigData customMigrated = SsoConfig.current();
        assertEquals(0, customMigrated.getInt(SsoConfigSchema.FONT_OUTLINE_WIDTH));
        assertEquals(35, customMigrated.getInt(SsoConfigSchema.FONT_WEIGHT));
        assertEquals(110, customMigrated.getInt(SsoConfigSchema.FONT_SIZE_SCALE));
        assertEquals(90, customMigrated.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(-3, customMigrated.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));

        final Path v2File = tempDir.resolve("current-v2.json");
        final String v2Json = """
                {
                  "schemaVersion": 2,
                  "values": {
                    "font.outlineWidth": 60,
                    "font.weight": 20,
                    "font.sizeScale": 100,
                    "font.cjkSizeScale": 105,
                    "font.verticalOffset": 0
                  }
                }
                """;
        Files.writeString(v2File, v2Json, StandardCharsets.UTF_8);

        SsoConfig.reloadFrom(v2File);

        final SsoConfigData v2Loaded = SsoConfig.current();
        assertEquals(60, v2Loaded.getInt(SsoConfigSchema.FONT_OUTLINE_WIDTH));
        assertEquals(20, v2Loaded.getInt(SsoConfigSchema.FONT_WEIGHT));
        assertEquals(100, v2Loaded.getInt(SsoConfigSchema.FONT_SIZE_SCALE));
        assertEquals(105, v2Loaded.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE));
        assertEquals(0, v2Loaded.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET));
    }
}

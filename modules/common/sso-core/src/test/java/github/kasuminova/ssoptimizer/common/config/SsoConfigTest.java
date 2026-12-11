package github.kasuminova.ssoptimizer.common.config;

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

    private final List<String> touchedProperties = new ArrayList<>();
    private final List<Consumer<SsoConfigData>> registeredListeners = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (final Consumer<SsoConfigData> listener : registeredListeners) {
            SsoConfig.removeChangeListener(listener);
        }
        registeredListeners.clear();
        for (final String key : touchedProperties) {
            System.clearProperty(key);
        }
        touchedProperties.clear();
        System.clearProperty(SsoConfig.CONFIG_FILE_PROPERTY);
        SsoConfig.resetForTests();
    }

    private void setProp(final String key, final String value) {
        touchedProperties.add(key);
        System.setProperty(key, value);
    }

    @Test
    void parseJsonFillsMissingFieldsAndIgnoresUnknownKeys() {
        final String json = """
                {
                  "schemaVersion": 1,
                  "values": {
                    "render.shieldOpt": false,
                    "combat.autofireMode": "VANILLA",
                    "runtime.workerThreads": 6,
                    "unknown.legacyKey": true
                  }
                }
                """;
        final SsoConfigData data = SsoConfig.parseJson(json, "test-partial");

        assertFalse(data.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertEquals("vanilla", data.getString(SsoConfigSchema.COMBAT_AUTOFIRE_MODE));
        assertEquals(6, data.getInt(SsoConfigSchema.RUNTIME_WORKER_THREADS));
        assertEquals(SsoConfigSchema.RENDER_THREAD_SEPARATION.defaultValue(),
                data.getBoolean(SsoConfigSchema.RENDER_THREAD_SEPARATION));
        assertEquals(SsoConfigSchema.LOADING_SPEC_PREFETCH_MB.defaultValue(),
                data.getInt(SsoConfigSchema.LOADING_SPEC_PREFETCH_MB));
    }

    @Test
    void parseJsonFallsBackInvalidValuesIndividuallyAndHandlesCorruptJson() {
        final String invalidFieldsJson = """
                {
                  "schemaVersion": 1,
                  "values": {
                    "render.shieldOpt": "not-a-bool",
                    "combat.autofireMode": "unsupported",
                    "runtime.workerThreads": 999,
                    "loading.specPrefetchMb": 12.5,
                    "save.progressFps": 60
                  }
                }
                """;
        final SsoConfigData partial = SsoConfig.parseJson(invalidFieldsJson, "test-invalid-fields");

        assertTrue(partial.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertEquals("all", partial.getString(SsoConfigSchema.COMBAT_AUTOFIRE_MODE));
        assertEquals(0, partial.getInt(SsoConfigSchema.RUNTIME_WORKER_THREADS));
        assertEquals(512, partial.getInt(SsoConfigSchema.LOADING_SPEC_PREFETCH_MB));
        assertEquals(60, partial.getInt(SsoConfigSchema.SAVE_PROGRESS_FPS));

        final SsoConfigData corrupt = SsoConfig.parseJson("{broken json", "test-corrupt");
        assertEquals(SsoConfigData.defaults(), corrupt);

        final SsoConfigData empty = SsoConfig.parseJson("   ", "test-empty");
        assertEquals(SsoConfigData.defaults(), empty);
    }

    @Test
    void threeTierPrioritySystemPropertyOverridesFileAndDefault() throws Exception {
        final Path file = tempDir.resolve("priority.json");
        Files.writeString(file, """
                {
                  "schemaVersion": 1,
                  "values": {
                    "render.shieldOpt": false,
                    "loading.texCompressFormat": "bc3",
                    "loading.specPrefetchMb": 256
                  }
                }
                """, StandardCharsets.UTF_8);

        SsoConfig.reloadFrom(file);
        assertFalse(SsoConfig.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertEquals("bc3", SsoConfig.getString(SsoConfigSchema.LOADING_TEX_COMPRESS_FORMAT));
        assertEquals(256, SsoConfig.getInt(SsoConfigSchema.LOADING_SPEC_PREFETCH_MB));
        assertFalse(SsoConfig.isOverriddenBySystemProperty(SsoConfigSchema.RENDER_SHIELD_OPT));

        setProp("ssoptimizer.render.shield.enable", "true");
        setProp("ssoptimizer.texcompress.format", "bc7");
        setProp("ssoptimizer.spec.prefetch.mb", "1024");

        assertTrue(SsoConfig.isOverriddenBySystemProperty(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertTrue(SsoConfig.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertEquals("bc7", SsoConfig.getString(SsoConfigSchema.LOADING_TEX_COMPRESS_FORMAT));
        assertEquals(1024, SsoConfig.getInt(SsoConfigSchema.LOADING_SPEC_PREFETCH_MB));

        assertFalse(SsoConfig.fileSnapshot().getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertTrue(SsoConfig.current().getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
    }

    @Test
    void invertedDisablePropertySemantics() throws Exception {
        final Path file = tempDir.resolve("inverted.json");
        Files.writeString(file, """
                {
                  "schemaVersion": 1,
                  "values": {
                    "combat.aiParallel": false,
                    "ime.enable": true
                  }
                }
                """, StandardCharsets.UTF_8);
        SsoConfig.reloadFrom(file);

        assertFalse(SsoConfig.getBoolean(SsoConfigSchema.COMBAT_AI_PARALLEL));
        assertTrue(SsoConfig.getBoolean(SsoConfigSchema.IME_ENABLE));

        setProp("ssoptimizer.disable.aiparallel", "false");
        setProp("ssoptimizer.disable.ime", "true");

        assertTrue(SsoConfig.isOverriddenBySystemProperty(SsoConfigSchema.COMBAT_AI_PARALLEL));
        assertTrue(SsoConfig.getBoolean(SsoConfigSchema.COMBAT_AI_PARALLEL));
        assertTrue(SsoConfig.isOverriddenBySystemProperty(SsoConfigSchema.IME_ENABLE));
        assertFalse(SsoConfig.getBoolean(SsoConfigSchema.IME_ENABLE));
    }

    @Test
    void saveAndApplyWritesAtomicallyNotifiesLiveListenersAndPreservesLockedProperties() throws Exception {
        final Path file = tempDir.resolve("roundtrip.json");
        SsoConfig.reloadFrom(file);
        assertFalse(Files.exists(file), "reloadFrom 默认不应在磁盘创建不存在的文件");

        setProp("ssoptimizer.renderthread.enable", "false");

        final List<SsoConfigData> received = new ArrayList<>();
        final Consumer<SsoConfigData> listener = received::add;
        registeredListeners.add(listener);
        SsoConfig.addChangeListener(listener);

        final SsoConfigData liveDraft = SsoConfig.fileSnapshot()
                .with(SsoConfigSchema.RENDER_SHIELD_OPT, false)
                .with(SsoConfigSchema.SAVE_PROGRESS_FPS, 60)
                .with(SsoConfigSchema.RENDER_THREAD_SEPARATION, false);

        final SsoConfig.SaveResult liveResult = SsoConfig.saveAndApply(liveDraft);
        assertTrue(liveResult.success());
        assertFalse(liveResult.restartRequired(), "仅改动 LIVE 项且系统属性锁定的项应忽略时不应要求重启");
        assertEquals(List.of(SsoConfigSchema.RENDER_SHIELD_OPT, SsoConfigSchema.SAVE_PROGRESS_FPS),
                liveResult.changedOptions());
        assertEquals(1, received.size());
        assertFalse(received.getFirst().getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertEquals(60, received.getFirst().getInt(SsoConfigSchema.SAVE_PROGRESS_FPS));
        assertTrue(Files.exists(file));

        // 验证被系统属性锁定的选项未覆写文件原值，且磁盘 JSON 往返解析一致
        final SsoConfigData reloadedFromDisk = SsoConfig.parseJson(
                Files.readString(file, StandardCharsets.UTF_8), file.toString());
        assertTrue(reloadedFromDisk.getBoolean(SsoConfigSchema.RENDER_THREAD_SEPARATION));
        assertFalse(reloadedFromDisk.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        assertEquals(60, reloadedFromDisk.getInt(SsoConfigSchema.SAVE_PROGRESS_FPS));

        // 再修改一个 RESTART_REQUIRED 项，确认识别重启需求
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
        setProp(SsoConfig.CONFIG_FILE_PROPERTY, explicitFile.toString());

        SsoConfig.resetForTests();

        assertEquals(explicitFile.toAbsolutePath().normalize(), SsoConfig.configFile());
        assertTrue(Files.exists(explicitFile));
        final SsoConfigData parsed = SsoConfig.parseJson(
                Files.readString(explicitFile, StandardCharsets.UTF_8), explicitFile.toString());
        assertEquals(SsoConfigData.defaults(), parsed);
    }
}

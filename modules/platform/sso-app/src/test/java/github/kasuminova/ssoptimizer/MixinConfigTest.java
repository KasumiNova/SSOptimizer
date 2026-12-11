package github.kasuminova.ssoptimizer;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.mixin.LoadingMixinConfigPlugin;
import github.kasuminova.ssoptimizer.mixin.RenderMixinConfigPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MixinConfigTest {
    private static final String MIXIN_LIST_RESOURCE = "META-INF/ssoptimizer-mixins.list";
    private static final List<String> MIXIN_LISTS = List.of("mixins", "client", "server");
    private static final List<String> EXPECTED_CONFIGS = List.of(
            "mixins.ssoptimizer.automation.json",
            "mixins.ssoptimizer.campaign.json",
            "mixins.ssoptimizer.combat.json",
            "mixins.ssoptimizer.core.json",
            "mixins.ssoptimizer.debug.json",
            "mixins.ssoptimizer.font.json",
            "mixins.ssoptimizer.ime.json",
            "mixins.ssoptimizer.loading.json",
            "mixins.ssoptimizer.render.json",
            "mixins.ssoptimizer.save.json"
    );

    private static List<String> loadConfigNames() throws IOException {
        try (InputStream input = MixinConfigTest.class.getClassLoader().getResourceAsStream(MIXIN_LIST_RESOURCE)) {
            assertNotNull(input, MIXIN_LIST_RESOURCE + " 应出现在测试类路径上");
            final String content = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            final List<String> names = new ArrayList<>();
            for (final String line : content.split("\\R")) {
                final String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    names.add(trimmed);
                }
            }
            return names;
        }
    }

    private static JsonObject loadConfig(final String resourceName) throws IOException {
        try (InputStream input = MixinConfigTest.class.getClassLoader().getResourceAsStream(resourceName)) {
            assertNotNull(input, resourceName + " 应出现在测试类路径上");
            return JsonParser.parseString(new String(input.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static List<String> registeredMixins(final JsonObject config) {
        final List<String> names = new ArrayList<>();
        for (final String key : MIXIN_LISTS) {
            if (!config.has(key)) {
                continue;
            }
            for (final JsonElement mixin : config.getAsJsonArray(key)) {
                names.add(mixin.getAsString());
            }
        }
        return names;
    }

    private static boolean isOnClasspath(final String className) {
        return MixinConfigTest.class.getClassLoader().getResource(className.replace('.', '/') + ".class") != null;
    }

    private static void withConfig(final Path file, final String json, final Runnable action) throws IOException {
        Files.writeString(file, json, StandardCharsets.UTF_8);
        try {
            SsoConfig.reloadFrom(file);
            action.run();
        } finally {
            SsoConfig.resetForTests();
        }
    }

    @Test
    void mixinConfigListMatchesAllSplitModuleConfigs() throws IOException {
        assertEquals(EXPECTED_CONFIGS, loadConfigNames());
    }

    @Test
    void everySplitConfigHasResolvableMixinsPluginsAndNoDuplicates() throws IOException {
        final Set<String> seenMixins = new HashSet<>();
        for (final String configName : loadConfigNames()) {
            final JsonObject config = loadConfig(configName);
            final String basePackage = config.get("package").getAsString();
            final List<String> mixins = registeredMixins(config);
            assertFalse(mixins.isEmpty(), configName + " 必须登记至少一个 mixin");
            for (final String mixin : mixins) {
                final String fullName = basePackage + "." + mixin;
                assertTrue(isOnClasspath(fullName), configName + " 登记的 mixin 找不到对应类: " + fullName);
                assertTrue(seenMixins.add(fullName), "mixin 被重复登记: " + fullName);
            }
            if (config.has("plugin")) {
                final String plugin = config.get("plugin").getAsString();
                assertTrue(isOnClasspath(plugin), configName + " 声明的 plugin 找不到对应类: " + plugin);
            }
        }
    }

    @Test
    void renderAndLoadingPluginsSelectBridgeOrDirectVariantByRenderThreadMode(@TempDir final Path tempDir) throws IOException {
        final var render = new RenderMixinConfigPlugin();
        final var loading = new LoadingMixinConfigPlugin();
        final String sprite = "github.kasuminova.ssoptimizer.mixin.render.SpriteMixin";
        final String traversalBridge = "github.kasuminova.ssoptimizer.mixin.render.CombatStateTraversalMixin";
        final String traversalDirect = "github.kasuminova.ssoptimizer.mixin.render.CombatStateTraversalDirectMixin";
        final String uploadBridge = "github.kasuminova.ssoptimizer.mixin.loading.TextureLoaderUploadMixin";
        final String uploadDirect = "github.kasuminova.ssoptimizer.mixin.loading.TextureLoaderUploadDirectMixin";
        final String engineRender = "github.kasuminova.ssoptimizer.mixin.render.EngineRenderMixin";

        withConfig(tempDir.resolve("render-on.json"), """
                {
                  "schemaVersion": 1,
                  "values": {
                    "render.threadSeparation": true,
                    "render.shipEngineBatch": true
                  }
                }
                """, () -> {
            assertTrue(render.shouldApplyMixin("target", sprite));
            assertTrue(render.shouldApplyMixin("target", traversalBridge));
            assertFalse(render.shouldApplyMixin("target", traversalDirect));
            assertTrue(loading.shouldApplyMixin("target", uploadBridge));
            assertFalse(loading.shouldApplyMixin("target", uploadDirect));
            assertTrue(render.shouldApplyMixin("target", engineRender));
        });

        withConfig(tempDir.resolve("render-off.json"), """
                {
                  "schemaVersion": 1,
                  "values": {
                    "render.threadSeparation": false,
                    "render.shipEngineBatch": false
                  }
                }
                """, () -> {
            assertFalse(render.shouldApplyMixin("target", sprite));
            assertFalse(render.shouldApplyMixin("target", traversalBridge));
            assertTrue(render.shouldApplyMixin("target", traversalDirect));
            assertFalse(loading.shouldApplyMixin("target", uploadBridge));
            assertTrue(loading.shouldApplyMixin("target", uploadDirect));
            assertFalse(render.shouldApplyMixin("target", engineRender));
        });
    }
}

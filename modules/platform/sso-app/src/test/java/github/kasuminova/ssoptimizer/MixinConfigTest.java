package github.kasuminova.ssoptimizer;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.kasuminova.ssoptimizer.common.render.engine.ShipEngineRenderToggle;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import github.kasuminova.ssoptimizer.mixin.CampaignMixinConfigPlugin;
import github.kasuminova.ssoptimizer.mixin.CombatMixinConfigPlugin;
import github.kasuminova.ssoptimizer.mixin.FontMixinConfigPlugin;
import github.kasuminova.ssoptimizer.mixin.ImeMixinConfigPlugin;
import github.kasuminova.ssoptimizer.mixin.LoadingMixinConfigPlugin;
import github.kasuminova.ssoptimizer.mixin.RenderMixinConfigPlugin;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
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

    private static void withProperty(final String key, final String value, final Runnable action) {
        final String previous = System.getProperty(key);
        try {
            if (value == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, value);
            }
            action.run();
        } finally {
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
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
    void disablePropertiesGateModuleMixins() {
        final var campaign = new CampaignMixinConfigPlugin();
        final String weaponCache = "github.kasuminova.ssoptimizer.mixin.campaign.HullVariantSpecWeaponRenderCacheMixin";
        withProperty("ssoptimizer.disable.fleetviewrenderopt", null, () ->
                assertTrue(campaign.shouldApplyMixin("target", weaponCache)));
        withProperty("ssoptimizer.disable.fleetviewrenderopt", "true", () ->
                assertFalse(campaign.shouldApplyMixin("target", weaponCache)));

        final var font = new FontMixinConfigPlugin();
        final String fontStream = "github.kasuminova.ssoptimizer.mixin.font.OriginalFontResourceStreamMixin";
        withProperty("ssoptimizer.disable.originalfontstream", null, () ->
                assertTrue(font.shouldApplyMixin("target", fontStream)));
        withProperty("ssoptimizer.disable.originalfontstream", "true", () ->
                assertFalse(font.shouldApplyMixin("target", fontStream)));

        final var ime = new ImeMixinConfigPlugin();
        final String imeMixin = "github.kasuminova.ssoptimizer.mixin.ime.TextFieldImplementationMixin";
        withProperty("ssoptimizer.disable.textfieldimplime", null, () ->
                assertTrue(ime.shouldApplyMixin("target", imeMixin)));
        withProperty("ssoptimizer.disable.textfieldimplime", "true", () ->
                assertFalse(ime.shouldApplyMixin("target", imeMixin)));

        final var combat = new CombatMixinConfigPlugin();
        final String aiMixin = "github.kasuminova.ssoptimizer.mixin.ai.CombatEngineAiParallelMixin";
        final String unmodifyMixin = "github.kasuminova.ssoptimizer.mixin.combat.ShipEngineControllerUnmodifyMixin";
        withProperty(CombatMixinConfigPlugin.AI_PARALLEL_DISABLE_PROPERTY, null, () ->
                assertTrue(combat.shouldApplyMixin("target", aiMixin)));
        withProperty(CombatMixinConfigPlugin.AI_PARALLEL_DISABLE_PROPERTY, "true", () ->
                assertFalse(combat.shouldApplyMixin("target", aiMixin)));
        withProperty("ssoptimizer.disable.shipengineunmodify", "true", () ->
                assertFalse(combat.shouldApplyMixin("target", unmodifyMixin)));
    }

    @Test
    void renderAndLoadingPluginsSelectBridgeOrDirectVariantByRenderThreadMode() {
        final var render = new RenderMixinConfigPlugin();
        final var loading = new LoadingMixinConfigPlugin();
        final String sprite = "github.kasuminova.ssoptimizer.mixin.render.SpriteMixin";
        final String traversalBridge = "github.kasuminova.ssoptimizer.mixin.render.CombatStateTraversalMixin";
        final String traversalDirect = "github.kasuminova.ssoptimizer.mixin.render.CombatStateTraversalDirectMixin";
        final String uploadBridge = "github.kasuminova.ssoptimizer.mixin.loading.TextureLoaderUploadMixin";
        final String uploadDirect = "github.kasuminova.ssoptimizer.mixin.loading.TextureLoaderUploadDirectMixin";
        final String engineRender = "github.kasuminova.ssoptimizer.mixin.render.EngineRenderMixin";

        withProperty(RenderThreadMode.ENABLE_PROPERTY, "true", () -> {
            assertTrue(render.shouldApplyMixin("target", sprite));
            assertTrue(render.shouldApplyMixin("target", traversalBridge));
            assertFalse(render.shouldApplyMixin("target", traversalDirect));
            assertTrue(loading.shouldApplyMixin("target", uploadBridge));
            assertFalse(loading.shouldApplyMixin("target", uploadDirect));
        });

        withProperty(RenderThreadMode.ENABLE_PROPERTY, "false", () -> {
            assertFalse(render.shouldApplyMixin("target", sprite));
            assertFalse(render.shouldApplyMixin("target", traversalBridge));
            assertTrue(render.shouldApplyMixin("target", traversalDirect));
            assertFalse(loading.shouldApplyMixin("target", uploadBridge));
            assertTrue(loading.shouldApplyMixin("target", uploadDirect));
        });

        withProperty("ssoptimizer.disable.textureloader", "true", () -> {
            withProperty(RenderThreadMode.ENABLE_PROPERTY, "true", () ->
                    assertFalse(loading.shouldApplyMixin("target", uploadBridge)));
            withProperty(RenderThreadMode.ENABLE_PROPERTY, "false", () ->
                    assertFalse(loading.shouldApplyMixin("target", uploadDirect)));
        });

        withProperty(ShipEngineRenderToggle.ENABLE_PROPERTY, "true", () ->
                assertTrue(render.shouldApplyMixin("target", engineRender)));
        withProperty(ShipEngineRenderToggle.ENABLE_PROPERTY, "false", () ->
                assertFalse(render.shouldApplyMixin("target", engineRender)));
    }
}

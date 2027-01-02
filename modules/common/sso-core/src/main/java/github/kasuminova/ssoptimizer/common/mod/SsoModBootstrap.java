package github.kasuminova.ssoptimizer.common.mod;

import github.kasuminova.ssoptimizer.api.mod.SsoModCatalogQuery;
import github.kasuminova.ssoptimizer.api.mod.SsoModInitializer;
import github.kasuminova.ssoptimizer.api.mod.SsoModMetadata;
import github.kasuminova.ssoptimizer.api.mod.SsoModRecord;
import github.kasuminova.ssoptimizer.api.mod.SsoModState;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.runtime.SsoVersion;
import github.kasuminova.ssoptimizer.util.mod.SsoModDisabledStore;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

public final class SsoModBootstrap {

    private static final Logger LOGGER = Logger.getLogger(SsoModBootstrap.class);
    private static boolean      initialized;

    private record ParsedPlanMod(SsoModRecord record, String entrypoint, List<String> requiredSsoModIds) {
    }

    private SsoModBootstrap() {
    }

    public static synchronized void initialize(final @Nullable Properties planProperties,
                                               final @Nullable String ssoHomeDirText,
                                               final @Nullable String gameRootDirText,
                                               final String targetNamespace,
                                               final boolean scriptSandboxEnabled) {
        if (initialized) {
            throw new IllegalStateException("SSO 模组引导已执行，禁止重复初始化");
        }
        initialized = true;

        final Properties props = planProperties != null ? planProperties : new Properties();
        final Path ssoHome = resolvePath(ssoHomeDirText, Path.of("."));
        final Path gameRoot = resolvePath(gameRootDirText, ssoHome.getParent() != null ? ssoHome.getParent() : ssoHome);
        final Path modsDir = resolvePath(props.getProperty("sso.mods.dir"), ssoHome.resolve("mods"));
        final Path disabledFile = resolvePath(
                props.getProperty("sso.mods.disabled.file"),
                ssoHome.resolve("work").resolve(SsoModDisabledStore.DEFAULT_FILE_NAME)
        );
        final String ssoVersion = props.getProperty("sso.version", "0.0.0-dev");
        SsoVersion.setLaunchVersion(ssoVersion);
        final String gameProfile = props.getProperty("profile", "unknown");
        final Map<String, String> enabledGameMods = readEnabledGameMods(props);
        final List<ParsedPlanMod> planned = readPlannedMods(props);

        final List<SsoModRecord> liveRecords = new CopyOnWriteArrayList<>();
        for (final ParsedPlanMod item : planned) {
            liveRecords.add(item.record());
        }
        final ClassLoader loader = SsoModBootstrap.class.getClassLoader();
        final Path modsConfigRoot = ssoHome.resolve("work").resolve("mods");
        final Set<String> failedModIds = new LinkedHashSet<>();

        int invokedCount = 0;
        int failedCount = 0;
        for (int index = 0; index < planned.size(); index++) {
            final ParsedPlanMod item = planned.get(index);
            final SsoModRecord record = item.record();
            if (!record.isActive()) {
                continue;
            }
            final String failedUpstream = findFailedUpstream(item.requiredSsoModIds(), failedModIds);
            if (failedUpstream != null) {
                failedModIds.add(record.metadata().id());
                final String reason = "上游 SSO 模组初始化失败: " + failedUpstream;
                LOGGER.warn("[SSOptimizer] 跳过初始化 SSO 模组 " + record.metadata().id() + ": " + reason);
                liveRecords.set(index, new SsoModRecord(
                        record.metadata(),
                        SsoModState.INACTIVE_MISSING_SSO_MOD,
                        reason,
                        record.sourcePath(),
                        record.mixins(),
                        record.modMixins()
                ));
                continue;
            }
            if (item.entrypoint().isBlank()) {
                continue;
            }
            final Path modConfigDir = modsConfigRoot.resolve(record.metadata().id());
            final Path sourcePath = record.sourcePath() != null ? record.sourcePath() : modsDir;
            final SsoModContextImpl context = SsoModContextImpl.builder()
                    .self(record.metadata())
                    .ssoVersion(ssoVersion)
                    .gameProfile(gameProfile)
                    .targetNamespace(targetNamespace)
                    .scriptSandboxEnabled(scriptSandboxEnabled)
                    .ssoHomeDir(ssoHome)
                    .gameRootDir(gameRoot)
                    .configDir(modConfigDir)
                    .sourcePath(sourcePath)
                    .enabledGameMods(enabledGameMods)
                    .discoveredSsoModsSupplier(() -> liveRecords)
                    .build();
            try {
                final SsoModInitializer initializer = instantiateInitializer(loader, item.entrypoint());
                initializer.onBootstrap(context);
                invokedCount++;
                LOGGER.info("[SSOptimizer] SSO 模组入口初始化完成: " + record.metadata().id()
                        + " (" + record.metadata().version() + ") -> " + item.entrypoint());
            } catch (final Throwable failure) {
                failedCount++;
                failedModIds.add(record.metadata().id());
                final String reason = failure.getMessage() != null && !failure.getMessage().isBlank()
                        ? failure.getClass().getSimpleName() + ": " + failure.getMessage()
                        : failure.getClass().getSimpleName();
                LOGGER.error("[SSOptimizer] SSO 模组入口初始化失败: " + record.metadata().id()
                        + " (" + item.entrypoint() + ")", failure);
                liveRecords.set(index, new SsoModRecord(
                        record.metadata(),
                        SsoModState.FAILED_INIT,
                        "初始化失败: " + reason,
                        record.sourcePath(),
                        record.mixins(),
                        record.modMixins()
                ));
            } finally {
                context.close();
            }
        }

        ServiceRegistry.register(SsoModCatalogQuery.class,
                new SsoModCatalogQueryImpl(modsDir, disabledFile, liveRecords));

        if (!liveRecords.isEmpty()) {
            final long activeCount = liveRecords.stream().filter(SsoModRecord::isActive).count();
            LOGGER.info("[SSOptimizer] SSO 模组加载摘要: 发现 " + liveRecords.size()
                    + " 个，激活 " + activeCount + " 个，入口执行 " + invokedCount + " 个，失败 " + failedCount + " 个");
        }
    }

    private static @Nullable String findFailedUpstream(final List<String> requiredSsoModIds,
                                                       final Set<String> failedModIds) {
        for (final String depId : requiredSsoModIds) {
            if (failedModIds.contains(depId)) {
                return depId;
            }
        }
        return null;
    }

    private static SsoModInitializer instantiateInitializer(final @Nullable ClassLoader loader, final String className)
            throws Throwable {
        final Class<?> rawClass = Class.forName(className, true, loader);
        if (!SsoModInitializer.class.isAssignableFrom(rawClass)) {
            throw new IllegalArgumentException("入口类未实现 SsoModInitializer: " + className);
        }
        final MethodHandle ctor = MethodHandles.publicLookup()
                .findConstructor(rawClass, MethodType.methodType(void.class));
        return (SsoModInitializer) ctor.invoke();
    }

    private static Map<String, String> readEnabledGameMods(final Properties props) {
        final int count = parseInt("enabled.mods.count", props.getProperty("enabled.mods.count"), 0);
        final Map<String, String> result = new LinkedHashMap<>(count);
        for (int i = 0; i < count; i++) {
            final String id = props.getProperty("enabled.mods." + i, "").trim();
            if (!id.isEmpty()) {
                result.put(id, props.getProperty("enabled.mods.version." + i, "").trim());
            }
        }
        return Map.copyOf(result);
    }

    private static List<ParsedPlanMod> readPlannedMods(final Properties props) {
        final int count = parseInt("sso.mod.count", props.getProperty("sso.mod.count"), 0);
        if (count <= 0) {
            return List.of();
        }
        final List<ParsedPlanMod> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            final String prefix = "sso.mod." + i + ".";
            final String id = props.getProperty(prefix + "id", "").trim();
            if (id.isEmpty()) {
                continue;
            }
            final String name = props.getProperty(prefix + "name", id);
            final String version = props.getProperty(prefix + "version", "");
            final String description = props.getProperty(prefix + "description", "");
            final List<String> authors = readStringList(props, prefix + "author");
            final int apiVersion = parseInt(prefix + "apiVersion", props.getProperty(prefix + "apiVersion"), 0);
            final SsoModState state = parseState(props.getProperty(prefix + "state"));
            final String detail = props.getProperty(prefix + "detail", "");
            final String sourceText = props.getProperty(prefix + "source", "");
            final Path sourcePath = sourceText.isBlank() ? null : Path.of(sourceText).toAbsolutePath().normalize();
            final String entrypoint = props.getProperty(prefix + "entrypoint", "").trim();
            final List<String> mixins = readStringList(props, prefix + "mixin");
            final List<String> modMixins = readStringList(props, prefix + "modMixin");
            final List<String> reqSso = readStringList(props, prefix + "reqSso");

            final SsoModMetadata metadata = new SsoModMetadata(id, name, version, description, authors, apiVersion);
            final SsoModRecord record = new SsoModRecord(metadata, state, detail, sourcePath, mixins, modMixins);
            result.add(new ParsedPlanMod(record, entrypoint, reqSso));
        }
        return List.copyOf(result);
    }

    private static SsoModState parseState(final @Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return SsoModState.INVALID_MANIFEST;
        }
        try {
            return SsoModState.valueOf(raw.trim());
        } catch (final IllegalArgumentException unknown) {
            LOGGER.warn("[SSOptimizer] 未知的 SSO 模组状态标记: " + raw);
            return SsoModState.INVALID_MANIFEST;
        }
    }

    private static List<String> readStringList(final Properties props, final String key) {
        final int count = parseInt(key + ".count", props.getProperty(key + ".count"), 0);
        if (count <= 0) {
            return List.of();
        }
        final List<String> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            final String value = props.getProperty(key + "." + i, "").trim();
            if (!value.isEmpty()) {
                items.add(value);
            }
        }
        return List.copyOf(items);
    }

    private static Path resolvePath(final @Nullable String raw, final Path fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback.toAbsolutePath().normalize();
        }
        return Path.of(raw.trim()).toAbsolutePath().normalize();
    }

    private static int parseInt(final String key, final @Nullable String raw, final int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (final NumberFormatException e) {
            LOGGER.warn("[SSOptimizer] 启动清单整数项格式非法: " + key + "=" + raw, e);
            return fallback;
        }
    }

}

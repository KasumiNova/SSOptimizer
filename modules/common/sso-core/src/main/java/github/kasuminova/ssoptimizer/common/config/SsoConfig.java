package github.kasuminova.ssoptimizer.common.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import github.kasuminova.ssoptimizer.common.runtime.FontChainCodec;
import github.kasuminova.ssoptimizer.common.runtime.FontChoice;
import github.kasuminova.ssoptimizer.common.runtime.FontRole;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * SSOptimizer 统一配置管理中心。
 * 优先级为 JSON 配置文件高于 {@link ConfigOption#defaultValue()}。
 * 线程安全：读取无锁，保存与重载通过内部锁保持内存快照与磁盘文件一致。
 */
public final class SsoConfig {

    public static final String  CONFIG_FILE_PROPERTY = "ssoptimizer.config.file";
    private static final String DEFAULT_FILE_NAME    = "ssoptimizer.json";
    public static final int     SCHEMA_VERSION       = 7;

    private static final int SCHEMA_VERSION_FONT_DEFAULTS_V3 = 3;
    private static final int SCHEMA_VERSION_FONT_DEFAULTS_V4 = 4;
    private static final int SCHEMA_VERSION_FONT_TIERS_V5    = 5;
    private static final int SCHEMA_VERSION_FONT_ROLES_V7    = 7;

    private static final int SCHEMA_VERSION_DEFERRED_SCRIPT_DEFAULT_V6 = 6;

    private static final String LEGACY_FONT_SIZE_SCALE_KEY    = "font.sizeScale";
    private static final String LEGACY_FONT_LARGE_SCALE_KEY   = "font.largeSizeScale";
    private static final String LEGACY_FONT_BODY_SCALE_KEY    = "font.bodySizeScale";
    private static final String LEGACY_FONT_COMPACT_SCALE_KEY = "font.compactSizeScale";
    private static final String LEGACY_FONT_SMALL_SCALE_KEY   = "font.smallSizeScale";

    private static final String LEGACY_FONT_CJK_KEY       = "font.cjkFont";
    private static final String LEGACY_FONT_TITLE_CJK_KEY = "font.titleCjkFont";
    private static final String LEGACY_FONT_MONO_CJK_KEY  = "font.monoCjkFont";
    private static final String LEGACY_FONT_UI_KEY        = "font.uiFont";
    private static final String LEGACY_FONT_TITLE_KEY     = "font.titleFont";
    private static final String LEGACY_FONT_MONO_KEY      = "font.monoFont";

    private static final int     LEGACY_V2_FONT_SIZE_SCALE         = 95;
    private static final int     LEGACY_V2_FONT_VERTICAL_OFFSET    = 2;
    private static final int     LEGACY_V3_FONT_VERTICAL_OFFSET    = 3;
    private static final int     LEGACY_V4_FONT_VERTICAL_OFFSET    = 0;
    private static final int     LEGACY_V4_FONT_SMALL_SIZE_SCALE   = 100;
    private static final int     LEGACY_V4_FONT_CJK_SIZE_SCALE     = 95;
    private static final boolean LEGACY_V5_DEFERRED_SCRIPT_LOADING = true;

    private static final Logger LOGGER = Logger.getLogger(SsoConfig.class);
    private static final Gson   GSON   = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    private static final Object STATE_LOCK = new Object();

    private static final CopyOnWriteArrayList<Consumer<SsoConfigData>> LISTENERS = new CopyOnWriteArrayList<>();

    private static volatile Path          configFile;
    private static volatile SsoConfigData currentSnapshot;

    static {
        final InitialState initial = loadInitialStateFromEnvironment();
        configFile = initial.configFile();
        currentSnapshot = initial.snapshot();
    }

    private SsoConfig() {
    }

    private record InitialState(Path configFile, SsoConfigData snapshot) {
    }

    public record SaveResult(
            boolean success,
            List<ConfigOption> changedOptions,
            boolean restartRequired,
            @Nullable String errorMessage
    ) {

        public SaveResult {
            changedOptions = List.copyOf(changedOptions);
        }

        static SaveResult ok(final List<ConfigOption> changedOptions, final boolean restartRequired) {
            return new SaveResult(true, changedOptions, restartRequired, null);
        }

        static SaveResult failed(final String errorMessage) {
            return new SaveResult(false, List.of(), false, errorMessage);
        }

    }

    public static Path configFile() {
        return configFile;
    }

    public static SsoConfigData defaults() {
        return SsoConfigData.defaults();
    }

    public static SsoConfigData current() {
        return currentSnapshot;
    }

    public static boolean getBoolean(final ConfigOption option) {
        requireType(option, ConfigOption.ValueType.BOOLEAN);
        return currentSnapshot.getBoolean(option);
    }

    public static int getInt(final ConfigOption option) {
        requireType(option, ConfigOption.ValueType.INT);
        return currentSnapshot.getInt(option);
    }

    public static String getString(final ConfigOption option) {
        Objects.requireNonNull(option, "option");
        if (option.type() != ConfigOption.ValueType.ENUM && option.type() != ConfigOption.ValueType.STRING) {
            throw new IllegalArgumentException("配置项 " + option.key()
                    + " 类型为 " + option.type() + "，不能按字符串读取");
        }
        return currentSnapshot.getString(option);
    }

    /**
     * 注册配置变更监听器；保存成功或重载后会在释放内部锁后收到最新快照。
     */
    public static void addChangeListener(final Consumer<SsoConfigData> listener) {
        Objects.requireNonNull(listener, "listener");
        LISTENERS.addIfAbsent(listener);
    }

    public static void removeChangeListener(final @Nullable Consumer<SsoConfigData> listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    /**
     * 将草稿配置原子写回 JSON 文件并通知热生效监听器；写入失败时内存状态保持不变。
     */
    public static SaveResult saveAndApply(final SsoConfigData draft) {
        Objects.requireNonNull(draft, "draft");
        final List<ConfigOption> changed;
        final boolean restartRequired;

        synchronized (STATE_LOCK) {
            final SsoConfigData previous = currentSnapshot;
            changed = previous.diffOptions(draft);
            restartRequired = previous.hasRestartRequiredChanges(draft);

            final Path target = configFile;
            try {
                AtomicFileWriter.write(target, serializeJson(draft), false);
            } catch (final IOException e) {
                LOGGER.error("[SSOptimizer] 保存配置文件失败: " + target, e);
                return SaveResult.failed(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }

            currentSnapshot = draft;
        }

        if (!changed.isEmpty()) {
            notifyListeners(draft);
        }
        return SaveResult.ok(changed, restartRequired);
    }

    public static void reloadFrom(final Path targetFile) {
        reloadFrom(targetFile, false);
    }

    public static void reloadFrom(final Path targetFile, final boolean createIfMissing) {
        Objects.requireNonNull(targetFile, "targetFile");
        final SsoConfigData effective;
        synchronized (STATE_LOCK) {
            final Path normalized = targetFile.toAbsolutePath().normalize();
            configFile = normalized;
            currentSnapshot = loadFromPath(normalized, createIfMissing);
            effective = currentSnapshot;
        }
        notifyListeners(effective);
    }

    public static void resetForTests() {
        final SsoConfigData effective;
        synchronized (STATE_LOCK) {
            final InitialState initial = loadInitialStateFromEnvironment();
            configFile = initial.configFile();
            currentSnapshot = initial.snapshot();
            effective = currentSnapshot;
        }
        notifyListeners(effective);
    }

    static String serializeJson(final SsoConfigData data) {
        final JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", SCHEMA_VERSION);
        final JsonObject values = new JsonObject();
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            final Object value = data.getValue(option);
            switch (option.type()) {
                case BOOLEAN -> values.addProperty(option.key(), (Boolean) value);
                case INT -> values.addProperty(option.key(), (Integer) value);
                case ENUM, STRING -> values.addProperty(option.key(), (String) value);
            }
        }
        root.add("values", values);
        return GSON.toJson(root) + '\n';
    }

    static SsoConfigData parseJson(final @Nullable String rawJson, final String sourceLabel) {
        return parseJsonWithMigration(rawJson, sourceLabel).data();
    }

    private static ParseResult parseJsonWithMigration(final @Nullable String rawJson, final String sourceLabel) {
        if (rawJson == null || rawJson.isBlank()) {
            LOGGER.warn("[SSOptimizer] 配置文件为空（" + sourceLabel + "），已回退默认配置");
            return new ParseResult(SsoConfigData.defaults(), false);
        }
        final JsonElement parsed;
        try {
            parsed = JsonParser.parseString(rawJson);
        } catch (final JsonParseException e) {
            LOGGER.warn("[SSOptimizer] 配置文件 JSON 语法损坏（" + sourceLabel + "），已回退默认配置", e);
            return new ParseResult(SsoConfigData.defaults(), false);
        }
        if (!parsed.isJsonObject()) {
            LOGGER.warn("[SSOptimizer] 配置文件根节点不是 JSON 对象（" + sourceLabel + "），已回退默认配置");
            return new ParseResult(SsoConfigData.defaults(), false);
        }

        final JsonObject root = parsed.getAsJsonObject();
        final int sourceVersion;
        final JsonElement versionElement = root.get("schemaVersion");
        if (versionElement == null || !versionElement.isJsonPrimitive()) {
            LOGGER.warn("[SSOptimizer] 配置文件缺少 schemaVersion（" + sourceLabel + "），继续尝试读取有效配置项");
            sourceVersion = 0;
        } else {
            final Integer parsedVersion = parseExactInt(versionElement.getAsJsonPrimitive());
            if (parsedVersion == null) {
                LOGGER.warn("[SSOptimizer] 配置文件 schemaVersion 非整数（" + versionElement + "），继续尝试读取有效配置项");
                sourceVersion = 0;
            } else {
                if (parsedVersion > SCHEMA_VERSION) {
                    LOGGER.warn("[SSOptimizer] 配置文件 schemaVersion=" + parsedVersion
                            + " 高于当前版本 " + SCHEMA_VERSION + "（" + sourceLabel + "），将按已知字段兼容读取");
                }
                sourceVersion = parsedVersion;
            }
        }

        final JsonElement valuesElement = root.get("values");
        if (valuesElement == null || !valuesElement.isJsonObject()) {
            LOGGER.warn("[SSOptimizer] 配置文件缺少 values 对象（" + sourceLabel + "），已回退默认配置");
            return new ParseResult(SsoConfigData.defaults(), false);
        }

        final Map<String, Object> resolved = new LinkedHashMap<>(SsoConfigSchema.allOptions().size() * 2);
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            resolved.put(option.key(), option.defaultValue());
        }

        final JsonObject valuesObj = valuesElement.getAsJsonObject();
        for (final Map.Entry<String, JsonElement> entry : valuesObj.entrySet()) {
            final String key = entry.getKey();
            final ConfigOption option = SsoConfigSchema.findByKey(key);
            if (option == null) {
                LOGGER.debug("[SSOptimizer] 忽略配置文件中的未知项: " + key);
                continue;
            }
            final Object value = parseJsonOptionValue(option, entry.getValue());
            if (value == null) {
                LOGGER.warn("[SSOptimizer] 配置项 " + key + " 取值非法（" + entry.getValue()
                        + "），已回退默认值 " + option.defaultValue());
                continue;
            }
            resolved.put(key, value);
        }

        final boolean needsMigration = sourceVersion < SCHEMA_VERSION;
        if (sourceVersion < SCHEMA_VERSION_FONT_DEFAULTS_V3) {
            migrateLegacyDefault(resolved, SsoConfigSchema.FONT_VERTICAL_OFFSET, LEGACY_V2_FONT_VERTICAL_OFFSET);
        } else if (sourceVersion < SCHEMA_VERSION_FONT_DEFAULTS_V4) {
            migrateLegacyDefault(resolved, SsoConfigSchema.FONT_VERTICAL_OFFSET, LEGACY_V3_FONT_VERTICAL_OFFSET);
        } else if (sourceVersion < SCHEMA_VERSION_FONT_TIERS_V5) {
            migrateLegacyDefault(resolved, SsoConfigSchema.FONT_VERTICAL_OFFSET, LEGACY_V4_FONT_VERTICAL_OFFSET);
        }
        if (sourceVersion < SCHEMA_VERSION_FONT_TIERS_V5) {
            migrateLegacyDefault(resolved, SsoConfigSchema.FONT_CJK_SIZE_SCALE, LEGACY_V4_FONT_CJK_SIZE_SCALE);
        }
        if (sourceVersion < SCHEMA_VERSION_DEFERRED_SCRIPT_DEFAULT_V6) {
            migrateLegacyDefault(
                    resolved,
                    SsoConfigSchema.LOADING_DEFERRED_SCRIPT_LOADING,
                    LEGACY_V5_DEFERRED_SCRIPT_LOADING
            );
        }
        if (sourceVersion < SCHEMA_VERSION_FONT_ROLES_V7) {
            migrateLegacyFontOptionsV7(valuesObj, sourceVersion, resolved);
        }

        return new ParseResult(SsoConfigData.fromNormalizedMap(resolved), needsMigration);
    }

    private static void migrateLegacyFontOptionsV7(final JsonObject valuesObj,
                                                   final int sourceVersion,
                                                   final Map<String, Object> resolved) {
        final String uiFont = readLegacyFontId(valuesObj, LEGACY_FONT_UI_KEY);
        final String cjkFont = readLegacyFontId(valuesObj, LEGACY_FONT_CJK_KEY);
        final String titleFont = readLegacyFontId(valuesObj, LEGACY_FONT_TITLE_KEY);
        final String titleCjkFont = readLegacyFontId(valuesObj, LEGACY_FONT_TITLE_CJK_KEY);
        final String monoFont = readLegacyFontId(valuesObj, LEGACY_FONT_MONO_KEY);
        final String monoCjkFont = readLegacyFontId(valuesObj, LEGACY_FONT_MONO_CJK_KEY);

        if (!valuesObj.has(SsoConfigSchema.FONT_ROLE_GLOBAL_CHAIN.key())) {
            final String globalChain = FontChainCodec.encode(List.of(uiFont, cjkFont));
            if (!globalChain.isEmpty()) {
                resolved.put(SsoConfigSchema.FONT_ROLE_GLOBAL_CHAIN.key(), globalChain);
            }
        }
        if (!titleFont.isEmpty() || !titleCjkFont.isEmpty()) {
            final String effectiveTitleCjk = !titleCjkFont.isEmpty() ? titleCjkFont : cjkFont;
            final String effectiveTitlePrimary = !titleFont.isEmpty() ? titleFont : uiFont;
            final String titleChain = FontChainCodec.encode(List.of(effectiveTitlePrimary, effectiveTitleCjk));
            putMigratedChainIfAbsent(valuesObj, resolved, FontRole.TITLE_REGULAR, titleChain);
            putMigratedChainIfAbsent(valuesObj, resolved, FontRole.TITLE_BOLD, titleChain);
            putMigratedChainIfAbsent(valuesObj, resolved, FontRole.COMBAT_FLOATING, titleChain);
        }
        if (!monoFont.isEmpty() || !monoCjkFont.isEmpty()) {
            final String effectiveMonoCjk = !monoCjkFont.isEmpty() ? monoCjkFont : cjkFont;
            final String monoChain = FontChainCodec.encode(List.of(monoFont, effectiveMonoCjk));
            putMigratedChainIfAbsent(valuesObj, resolved, FontRole.TACTICAL_MONO, monoChain);
        }

        final Integer legacyGlobalScale = readLegacyScale(valuesObj, LEGACY_FONT_SIZE_SCALE_KEY);
        final int v2Default = sourceVersion < SCHEMA_VERSION_FONT_DEFAULTS_V3 ? LEGACY_V2_FONT_SIZE_SCALE : 100;
        final Integer effectiveGlobalScale = (sourceVersion < SCHEMA_VERSION_FONT_TIERS_V5
                && legacyGlobalScale != null && legacyGlobalScale != v2Default)
                        ? legacyGlobalScale
                        : null;

        final Integer largeScale = firstNonNull(readLegacyScale(valuesObj, LEGACY_FONT_LARGE_SCALE_KEY), effectiveGlobalScale);
        final Integer bodyScale = firstNonNull(readLegacyScale(valuesObj, LEGACY_FONT_BODY_SCALE_KEY), effectiveGlobalScale);
        final Integer compactScale = firstNonNull(readLegacyScale(valuesObj, LEGACY_FONT_COMPACT_SCALE_KEY), effectiveGlobalScale);
        Integer smallScale = readLegacyScale(valuesObj, LEGACY_FONT_SMALL_SCALE_KEY);
        if (sourceVersion < SCHEMA_VERSION_FONT_TIERS_V5
                && smallScale != null
                && smallScale == LEGACY_V4_FONT_SMALL_SIZE_SCALE) {
            smallScale = null;
        }

        putMigratedScaleIfAbsent(valuesObj, resolved, FontRole.BODY_REGULAR, bodyScale);
        putMigratedScaleIfAbsent(valuesObj, resolved, FontRole.BODY_EMPHASIS, largeScale);
        putMigratedScaleIfAbsent(valuesObj, resolved, FontRole.TITLE_REGULAR, compactScale);
        putMigratedScaleIfAbsent(valuesObj, resolved, FontRole.TITLE_BOLD, largeScale);
        putMigratedScaleIfAbsent(valuesObj, resolved, FontRole.COMBAT_FLOATING, largeScale);
        putMigratedScaleIfAbsent(valuesObj, resolved, FontRole.TACTICAL_MONO, smallScale);
        putMigratedScaleIfAbsent(valuesObj, resolved, FontRole.AUX_SMALL, compactScale);
    }

    private static void putMigratedChainIfAbsent(final JsonObject valuesObj,
                                                 final Map<String, Object> resolved,
                                                 final FontRole role,
                                                 final @Nullable String chain) {
        if (chain == null || chain.isEmpty()) {
            return;
        }
        final ConfigOption opt = SsoConfigSchema.fontChainOption(role);
        if (!valuesObj.has(opt.key())) {
            resolved.put(opt.key(), chain);
        }
    }

    private static void putMigratedScaleIfAbsent(final JsonObject valuesObj,
                                                 final Map<String, Object> resolved,
                                                 final FontRole role,
                                                 final @Nullable Integer scale) {
        if (scale == null) {
            return;
        }
        final ConfigOption opt = SsoConfigSchema.fontScaleOption(role);
        if (opt == null || valuesObj.has(opt.key())) {
            return;
        }
        if (scale >= opt.minValue() && scale <= opt.maxValue()) {
            resolved.put(opt.key(), scale);
        }
    }

    private static String readLegacyFontId(final JsonObject valuesObj, final String key) {
        final JsonElement el = valuesObj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return "";
        }
        final String trimmed = el.getAsString().trim();
        return trimmed.isEmpty() || FontChoice.DEFAULT_ID.equalsIgnoreCase(trimmed) ? "" : trimmed;
    }

    private static @Nullable Integer readLegacyScale(final JsonObject valuesObj, final String key) {
        final JsonElement el = valuesObj.get(key);
        if (el == null || !el.isJsonPrimitive()) {
            return null;
        }
        return parseExactInt(el.getAsJsonPrimitive());
    }

    private static @Nullable Integer firstNonNull(final @Nullable Integer first, final @Nullable Integer second) {
        return first != null ? first : second;
    }

    private static void migrateLegacyDefault(final Map<String, Object> resolved,
                                             final ConfigOption option,
                                             final Object legacyDefault) {
        if (Objects.equals(resolved.get(option.key()), legacyDefault)) {
            resolved.put(option.key(), option.defaultValue());
        }
    }

    private record ParseResult(SsoConfigData data, boolean migrated) {
    }

    private static InitialState loadInitialStateFromEnvironment() {
        final String configured = System.getProperty(CONFIG_FILE_PROPERTY);
        final boolean explicitPath = configured != null && !configured.isBlank();
        final Path target = Path.of(explicitPath ? configured.trim() : DEFAULT_FILE_NAME)
                .toAbsolutePath()
                .normalize();
        return new InitialState(target, loadFromPath(target, explicitPath));
    }

    private static SsoConfigData loadFromPath(final Path path, final boolean createIfMissing) {
        if (!Files.exists(path)) {
            final SsoConfigData defaults = SsoConfigData.defaults();
            if (createIfMissing) {
                try {
                    AtomicFileWriter.write(path, serializeJson(defaults), false);
                    LOGGER.debug("[SSOptimizer] 已创建默认配置文件: " + path);
                } catch (final IOException e) {
                    LOGGER.warn("[SSOptimizer] 创建默认配置文件失败，将按内存默认值运行: " + path, e);
                }
            }
            return defaults;
        }
        try {
            final ParseResult result = parseJsonWithMigration(
                    Files.readString(path, StandardCharsets.UTF_8), path.toString());
            if (result.migrated()) {
                try {
                    AtomicFileWriter.write(path, serializeJson(result.data()), false);
                    LOGGER.info("[SSOptimizer] 已将配置文件迁移至 schemaVersion=" + SCHEMA_VERSION + ": " + path);
                } catch (final IOException e) {
                    LOGGER.warn("[SSOptimizer] 写回迁移后的配置文件失败，本次仍按迁移值运行: " + path, e);
                }
            }
            return result.data();
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 读取配置文件失败，已回退默认配置: " + path, e);
            return SsoConfigData.defaults();
        }
    }

    private static @Nullable Object parseJsonOptionValue(final ConfigOption option,
                                                         final @Nullable JsonElement element) {
        if (element == null || !element.isJsonPrimitive()) {
            return null;
        }
        final JsonPrimitive primitive = element.getAsJsonPrimitive();
        return switch (option.type()) {
            case BOOLEAN -> primitive.isBoolean() ? primitive.getAsBoolean() : null;
            case INT -> {
                final Integer exact = parseExactInt(primitive);
                if (exact == null || exact < option.minValue() || exact > option.maxValue()) {
                    yield null;
                }
                yield exact;
            }
            case ENUM -> {
                if (!primitive.isString()) {
                    yield null;
                }
                final String lower = primitive.getAsString().trim().toLowerCase(Locale.ROOT);
                yield option.enumValues().contains(lower) ? lower : null;
            }
            case STRING -> primitive.isString() ? primitive.getAsString().trim() : null;
        };
    }

    private static @Nullable Integer parseExactInt(final JsonPrimitive primitive) {
        if (!primitive.isNumber()) {
            return null;
        }
        try {
            return new BigDecimal(primitive.getAsString().trim()).intValueExact();
        } catch (final NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    private static void notifyListeners(final SsoConfigData effective) {
        for (final Consumer<SsoConfigData> listener : LISTENERS) {
            try {
                listener.accept(effective);
            } catch (final RuntimeException e) {
                LOGGER.error("[SSOptimizer] 配置热生效监听器执行异常", e);
            }
        }
    }

    private static void requireType(final ConfigOption option, final ConfigOption.ValueType expected) {
        Objects.requireNonNull(option, "option");
        if (option.type() != expected) {
            throw new IllegalArgumentException("配置项 " + option.key()
                    + " 类型为 " + option.type() + "，不能按 " + expected + " 读取");
        }
    }

}

package github.kasuminova.ssoptimizer.common.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import org.apache.log4j.Logger;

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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * SSOptimizer 统一配置管理中心。
 * 遵循三层优先级：JVM 系统属性 &gt; JSON 配置文件 &gt; {@link ConfigOption#defaultValue()}。
 * 线程安全：读取操作无锁，保存与重载通过内部锁保证内存状态与磁盘文件一致。
 */
public final class SsoConfig {
    public static final String CONFIG_FILE_PROPERTY = "ssoptimizer.config.file";
    public static final int SCHEMA_VERSION = 1;
    private static final String DEFAULT_FILE_NAME = "ssoptimizer.json";

    private static final Logger LOGGER = Logger.getLogger(SsoConfig.class);
    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    private static final Object STATE_LOCK = new Object();
    private static final CopyOnWriteArrayList<Consumer<SsoConfigData>> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Set<String> WARNED_INVALID_PROPERTIES = ConcurrentHashMap.newKeySet();

    private static volatile Path configFile;
    private static volatile SsoConfigData fileSnapshot;

    static {
        initializeFromEnvironment();
    }

    private SsoConfig() {
    }

    /**
     * 配置保存并应用的结果。
     */
    public record SaveResult(boolean success,
                             List<ConfigOption> changedOptions,
                             boolean restartRequired,
                             String errorMessage) {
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

    /** 返回当前 JSON 文件快照（不含 JVM 系统属性覆盖）。 */
    public static SsoConfigData fileSnapshot() {
        return fileSnapshot;
    }

    /** 返回叠加 JVM 系统属性后的当前有效配置快照。 */
    public static SsoConfigData current() {
        return applySystemPropertyOverrides(fileSnapshot);
    }

    public static boolean getBoolean(final ConfigOption option) {
        requireType(option, ConfigOption.ValueType.BOOLEAN);
        final Object override = parseSystemPropertyValue(option);
        return override != null ? (Boolean) override : fileSnapshot.getBoolean(option);
    }

    public static int getInt(final ConfigOption option) {
        requireType(option, ConfigOption.ValueType.INT);
        final Object override = parseSystemPropertyValue(option);
        return override != null ? (Integer) override : fileSnapshot.getInt(option);
    }

    public static String getString(final ConfigOption option) {
        requireType(option, ConfigOption.ValueType.ENUM);
        final Object override = parseSystemPropertyValue(option);
        return override != null ? (String) override : fileSnapshot.getString(option);
    }

    /** 判断指定配置项当前是否正被合法的 JVM 系统属性覆盖。 */
    public static boolean isOverriddenBySystemProperty(final ConfigOption option) {
        Objects.requireNonNull(option, "option");
        return parseSystemPropertyValue(option) != null;
    }

    /**
     * 注册配置变更监听器。保存成功或测试重载后会在持有锁之外逐一收到最新有效快照。
     */
    public static void addChangeListener(final Consumer<SsoConfigData> listener) {
        Objects.requireNonNull(listener, "listener");
        LISTENERS.addIfAbsent(listener);
    }

    public static void removeChangeListener(final Consumer<SsoConfigData> listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    /**
     * 将草稿配置原子写回 JSON 文件并通知所有已注册的热生效监听器。
     * 当前被 JVM 系统属性锁定的选项保留文件原值，不覆写；写入失败时内存状态保持不变。
     */
    public static SaveResult saveAndApply(final SsoConfigData draft) {
        Objects.requireNonNull(draft, "draft");
        final SsoConfigData nextEffective;
        final List<ConfigOption> changed;
        final boolean restartRequired;

        synchronized (STATE_LOCK) {
            final SsoConfigData previousFile = fileSnapshot;
            final SsoConfigData previousEffective = applySystemPropertyOverrides(previousFile);

            final Map<String, Object> mergedFileValues = new LinkedHashMap<>(SsoConfigSchema.allOptions().size() * 2);
            for (final ConfigOption option : SsoConfigSchema.allOptions()) {
                if (isOverriddenBySystemProperty(option)) {
                    mergedFileValues.put(option.key(), previousFile.getValue(option));
                } else {
                    mergedFileValues.put(option.key(), draft.getValue(option));
                }
            }

            final SsoConfigData nextFile = SsoConfigData.fromNormalizedMap(mergedFileValues);
            nextEffective = applySystemPropertyOverrides(nextFile);
            changed = previousEffective.diffOptions(nextEffective);
            restartRequired = previousEffective.hasRestartRequiredChanges(nextEffective);

            final Path target = configFile;
            try {
                AtomicFileWriter.write(target, serializeJson(nextFile), false);
            } catch (final IOException e) {
                LOGGER.error("[SSOptimizer] 保存配置文件失败: " + target, e);
                return SaveResult.failed(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }

            fileSnapshot = nextFile;
        }

        if (!changed.isEmpty()) {
            notifyListeners(nextEffective);
        }
        return SaveResult.ok(changed, restartRequired);
    }

    /**
     * 切换并从指定路径重新加载配置文件；文件不存在时按默认值加载且不自动写入。
     */
    public static void reloadFrom(final Path targetFile) {
        reloadFrom(targetFile, false);
    }

    /**
     * 切换并从指定路径重新加载配置文件；当 {@code createIfMissing} 为 {@code true} 且文件不存在时写入默认配置。
     */
    public static void reloadFrom(final Path targetFile, final boolean createIfMissing) {
        Objects.requireNonNull(targetFile, "targetFile");
        final SsoConfigData effective;
        synchronized (STATE_LOCK) {
            WARNED_INVALID_PROPERTIES.clear();
            final Path normalized = targetFile.toAbsolutePath().normalize();
            configFile = normalized;
            fileSnapshot = loadFromPath(normalized, createIfMissing);
            effective = applySystemPropertyOverrides(fileSnapshot);
        }
        notifyListeners(effective);
    }

    /**
     * 供单元测试复位配置状态，按当前环境变量重新初始化并刷新所有已注册监听器。
     */
    public static void resetForTests() {
        final SsoConfigData effective;
        synchronized (STATE_LOCK) {
            WARNED_INVALID_PROPERTIES.clear();
            initializeFromEnvironmentLocked();
            effective = applySystemPropertyOverrides(fileSnapshot);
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
                case ENUM -> values.addProperty(option.key(), (String) value);
            }
        }
        root.add("values", values);
        return GSON.toJson(root) + '\n';
    }

    static SsoConfigData parseJson(final String rawJson, final String sourceLabel) {
        if (rawJson == null || rawJson.isBlank()) {
            LOGGER.warn("[SSOptimizer] 配置文件为空（" + sourceLabel + "），已回退默认配置");
            return SsoConfigData.defaults();
        }
        final JsonElement parsed;
        try {
            parsed = JsonParser.parseString(rawJson);
        } catch (final JsonParseException e) {
            LOGGER.warn("[SSOptimizer] 配置文件 JSON 语法损坏（" + sourceLabel + "），已回退默认配置", e);
            return SsoConfigData.defaults();
        }
        if (!parsed.isJsonObject()) {
            LOGGER.warn("[SSOptimizer] 配置文件根节点不是 JSON 对象（" + sourceLabel + "），已回退默认配置");
            return SsoConfigData.defaults();
        }

        final JsonObject root = parsed.getAsJsonObject();
        final JsonElement versionElement = root.get("schemaVersion");
        if (versionElement == null || !versionElement.isJsonPrimitive()) {
            LOGGER.warn("[SSOptimizer] 配置文件缺少 schemaVersion（" + sourceLabel + "），继续尝试读取有效配置项");
        } else {
            final Integer parsedVersion = parseExactInt(versionElement.getAsJsonPrimitive());
            if (parsedVersion == null) {
                LOGGER.warn("[SSOptimizer] 配置文件 schemaVersion 非整数（" + versionElement + "），继续尝试读取有效配置项");
            } else if (parsedVersion != SCHEMA_VERSION) {
                LOGGER.warn("[SSOptimizer] 配置文件 schemaVersion=" + parsedVersion
                        + " 与当前版本 " + SCHEMA_VERSION + " 不一致（" + sourceLabel + "），将按已知字段兼容读取");
            }
        }

        final JsonElement valuesElement = root.get("values");
        if (valuesElement == null || !valuesElement.isJsonObject()) {
            LOGGER.warn("[SSOptimizer] 配置文件缺少 values 对象（" + sourceLabel + "），已回退默认配置");
            return SsoConfigData.defaults();
        }

        final Map<String, Object> resolved = new LinkedHashMap<>(SsoConfigSchema.allOptions().size() * 2);
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            resolved.put(option.key(), option.defaultValue());
        }

        final JsonObject valuesObject = valuesElement.getAsJsonObject();
        for (final Map.Entry<String, JsonElement> entry : valuesObject.entrySet()) {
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

        return SsoConfigData.fromNormalizedMap(resolved);
    }

    private static void initializeFromEnvironment() {
        synchronized (STATE_LOCK) {
            initializeFromEnvironmentLocked();
        }
    }

    private static void initializeFromEnvironmentLocked() {
        final String configured = System.getProperty(CONFIG_FILE_PROPERTY);
        final boolean explicitPath = configured != null && !configured.isBlank();
        final Path target = Path.of(explicitPath ? configured.trim() : DEFAULT_FILE_NAME)
                .toAbsolutePath()
                .normalize();
        configFile = target;
        fileSnapshot = loadFromPath(target, explicitPath);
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
            final String content = Files.readString(path, StandardCharsets.UTF_8);
            return parseJson(content, path.toString());
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 读取配置文件失败，已回退默认配置: " + path, e);
            return SsoConfigData.defaults();
        }
    }

    private static SsoConfigData applySystemPropertyOverrides(final SsoConfigData base) {
        Map<String, Object> overridden = null;
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            final Object propValue = parseSystemPropertyValue(option);
            if (propValue != null && !Objects.equals(base.getValue(option), propValue)) {
                if (overridden == null) {
                    overridden = new LinkedHashMap<>(base.asMap());
                }
                overridden.put(option.key(), propValue);
            }
        }
        return overridden == null ? base : SsoConfigData.fromNormalizedMap(overridden);
    }

    private static Object parseSystemPropertyValue(final ConfigOption option) {
        final String raw = System.getProperty(option.propertyKey());
        if (raw == null || raw.isBlank()) {
            return null;
        }
        final String trimmed = raw.trim();
        return switch (option.type()) {
            case BOOLEAN -> {
                if ("true".equalsIgnoreCase(trimmed)) {
                    yield !option.invertProperty();
                }
                if ("false".equalsIgnoreCase(trimmed)) {
                    yield option.invertProperty();
                }
                warnInvalidPropertyOnce(option, raw);
                yield null;
            }
            case ENUM -> {
                final String lower = trimmed.toLowerCase(Locale.ROOT);
                if (option.enumValues().contains(lower)) {
                    yield lower;
                }
                warnInvalidPropertyOnce(option, raw);
                yield null;
            }
            case INT -> {
                final int parsed;
                try {
                    parsed = Integer.parseInt(trimmed);
                } catch (final NumberFormatException e) {
                    warnInvalidPropertyOnce(option, raw);
                    yield null;
                }
                if (parsed < option.minValue() || parsed > option.maxValue()) {
                    warnInvalidPropertyOnce(option, raw);
                    yield null;
                }
                yield parsed;
            }
        };
    }

    private static void warnInvalidPropertyOnce(final ConfigOption option, final String raw) {
        final String dedupKey = option.propertyKey() + '=' + raw;
        if (WARNED_INVALID_PROPERTIES.add(dedupKey)) {
            LOGGER.warn("[SSOptimizer] 系统属性 -D" + option.propertyKey() + "=" + raw
                    + " 取值非法，已忽略并回退至配置文件或默认值");
        }
    }

    private static Object parseJsonOptionValue(final ConfigOption option, final JsonElement element) {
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
        };
    }

    private static Integer parseExactInt(final JsonPrimitive primitive) {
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

package github.kasuminova.ssoptimizer.common.config;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 不可变配置值快照，按 {@link SsoConfigSchema#allOptions()} 顺序持有全部配置项的合法值。
 * 实例线程安全，修改配置请通过 {@link #with(ConfigOption, Object)} 派生新草稿。
 */
public final class SsoConfigData {

    private static final SsoConfigData DEFAULTS = createDefaults();

    private final Map<String, Object> values;

    private SsoConfigData(final Map<String, Object> values) {
        this.values = Collections.unmodifiableMap(values);
    }

    /**
     * 返回全部选项均取默认值的不可变快照。
     */
    public static SsoConfigData defaults() {
        return DEFAULTS;
    }

    /**
     * 按给定键值表构造不可变快照；缺失项采用默认值，非法值抛出 {@link IllegalArgumentException}。
     */
    public static SsoConfigData fromNormalizedMap(final Map<String, Object> rawValues) {
        Objects.requireNonNull(rawValues, "rawValues");
        final Map<String, Object> ordered = new LinkedHashMap<>(SsoConfigSchema.allOptions().size() * 2);
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            final Object candidate = rawValues.get(option.key());
            if (candidate == null) {
                ordered.put(option.key(), option.defaultValue());
                continue;
            }
            final Object normalized = option.normalizeValue(candidate);
            if (normalized == null) {
                throw new IllegalArgumentException("配置项 " + option.key() + " 取值非法: " + candidate);
            }
            ordered.put(option.key(), normalized);
        }
        return new SsoConfigData(ordered);
    }

    public boolean getBoolean(final ConfigOption option) {
        requireType(option, ConfigOption.ValueType.BOOLEAN);
        return (Boolean) getValue(option);
    }

    public int getInt(final ConfigOption option) {
        requireType(option, ConfigOption.ValueType.INT);
        return (Integer) getValue(option);
    }

    public String getString(final ConfigOption option) {
        Objects.requireNonNull(option, "option");
        if (option.type() != ConfigOption.ValueType.ENUM && option.type() != ConfigOption.ValueType.STRING) {
            throw new IllegalArgumentException("配置项 " + option.key()
                    + " 类型为 " + option.type() + "，不能按字符串读取");
        }
        return (String) getValue(option);
    }

    public Object getValue(final ConfigOption option) {
        Objects.requireNonNull(option, "option");
        final Object value = values.get(option.key());
        if (value == null) {
            throw new IllegalArgumentException("未注册的配置项: " + option.key());
        }
        return value;
    }

    public Map<String, Object> asMap() {
        return values;
    }

    /**
     * 派生更新了单个配置项的新快照；值类型或范围非法时抛出 {@link IllegalArgumentException}。
     */
    public SsoConfigData with(final ConfigOption option, final Object value) {
        Objects.requireNonNull(option, "option");
        if (!values.containsKey(option.key())) {
            throw new IllegalArgumentException("未注册的配置项: " + option.key());
        }
        final Object normalized = option.normalizeValue(value);
        if (normalized == null) {
            throw new IllegalArgumentException("配置项 " + option.key() + " 取值非法: " + value);
        }
        if (Objects.equals(values.get(option.key()), normalized)) {
            return this;
        }
        final Map<String, Object> copy = new LinkedHashMap<>(values);
        copy.put(option.key(), normalized);
        return new SsoConfigData(copy);
    }

    /**
     * 按 schema 顺序返回与目标快照取值不同的配置项列表。
     */
    public List<ConfigOption> diffOptions(final SsoConfigData other) {
        Objects.requireNonNull(other, "other");
        final List<ConfigOption> changed = new ArrayList<>();
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            if (!Objects.equals(getValue(option), other.getValue(option))) {
                changed.add(option);
            }
        }
        return List.copyOf(changed);
    }

    /**
     * 判断当前快照与目标快照的差异中是否包含需要重启游戏生效的配置项。
     */
    public boolean hasRestartRequiredChanges(final SsoConfigData other) {
        Objects.requireNonNull(other, "other");
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            if (option.effect() == ConfigEffect.RESTART_REQUIRED
                    && !Objects.equals(getValue(option), other.getValue(option))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean equals(final @Nullable Object obj) {
        if (this == obj) {
            return true;
        }
        return obj instanceof SsoConfigData other && values.equals(other.values);
    }

    @Override
    public int hashCode() {
        return values.hashCode();
    }

    @Override
    public String toString() {
        return "SsoConfigData" + values;
    }

    private static SsoConfigData createDefaults() {
        final Map<String, Object> defaults = new LinkedHashMap<>(SsoConfigSchema.allOptions().size() * 2);
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            defaults.put(option.key(), option.defaultValue());
        }
        return new SsoConfigData(defaults);
    }

    private static void requireType(final ConfigOption option, final ConfigOption.ValueType expected) {
        Objects.requireNonNull(option, "option");
        if (option.type() != expected) {
            throw new IllegalArgumentException("配置项 " + option.key()
                    + " 类型为 " + option.type() + "，不能按 " + expected + " 读取");
        }
    }

}

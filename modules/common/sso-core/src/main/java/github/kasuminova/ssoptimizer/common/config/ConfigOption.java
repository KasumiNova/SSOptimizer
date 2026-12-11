package github.kasuminova.ssoptimizer.common.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 强类型配置项定义，描述 JSON 键、对应 JVM 系统属性、值类型、取值范围与生效时机。
 * 实例不可变，可安全在多线程间共享。
 */
public final class ConfigOption {
    public enum ValueType {
        BOOLEAN,
        ENUM,
        INT
    }

    private final String key;
    private final String propertyKey;
    private final boolean invertProperty;
    private final ConfigCategory category;
    private final ConfigEffect effect;
    private final String title;
    private final String description;
    private final ValueType type;
    private final Object defaultValue;
    private final int minValue;
    private final int maxValue;
    private final int step;
    private final List<String> enumValues;

    private ConfigOption(final String key,
                         final String propertyKey,
                         final boolean invertProperty,
                         final ConfigCategory category,
                         final ConfigEffect effect,
                         final String title,
                         final String description,
                         final ValueType type,
                         final Object defaultValue,
                         final int minValue,
                         final int maxValue,
                         final int step,
                         final List<String> enumValues) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("配置项 key 不能为空");
        }
        if (propertyKey == null || propertyKey.isBlank()) {
            throw new IllegalArgumentException("配置项 propertyKey 不能为空: " + key);
        }
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("配置项 title 不能为空: " + key);
        }
        this.key = key;
        this.propertyKey = propertyKey;
        this.invertProperty = invertProperty;
        this.category = Objects.requireNonNull(category, "category");
        this.effect = Objects.requireNonNull(effect, "effect");
        this.title = title;
        this.description = Objects.requireNonNull(description, "description");
        this.type = Objects.requireNonNull(type, "type");
        this.defaultValue = Objects.requireNonNull(defaultValue, "defaultValue");
        this.minValue = minValue;
        this.maxValue = maxValue;
        this.step = step;
        this.enumValues = List.copyOf(enumValues);
    }

    public static ConfigOption boolOption(final String key,
                                          final String propertyKey,
                                          final ConfigCategory category,
                                          final ConfigEffect effect,
                                          final String title,
                                          final String description,
                                          final boolean defaultValue) {
        return new ConfigOption(
                key, propertyKey, false, category, effect, title, description,
                ValueType.BOOLEAN, defaultValue, 0, 1, 1, List.of());
    }

    public static ConfigOption invertedDisableOption(final String key,
                                                     final String disablePropertyKey,
                                                     final ConfigCategory category,
                                                     final ConfigEffect effect,
                                                     final String title,
                                                     final String description,
                                                     final boolean defaultValue) {
        return new ConfigOption(
                key, disablePropertyKey, true, category, effect, title, description,
                ValueType.BOOLEAN, defaultValue, 0, 1, 1, List.of());
    }

    public static ConfigOption enumOption(final String key,
                                          final String propertyKey,
                                          final ConfigCategory category,
                                          final ConfigEffect effect,
                                          final String title,
                                          final String description,
                                          final String defaultValue,
                                          final List<String> enumValues) {
        Objects.requireNonNull(enumValues, "enumValues");
        if (enumValues.isEmpty()) {
            throw new IllegalArgumentException("枚举配置项候选值不能为空: " + key);
        }
        final List<String> normalized = new ArrayList<>(enumValues.size());
        for (final String candidate : enumValues) {
            if (candidate == null || candidate.isBlank()) {
                throw new IllegalArgumentException("枚举候选值不能为空白: " + key);
            }
            final String lower = candidate.trim().toLowerCase(Locale.ROOT);
            if (!normalized.contains(lower)) {
                normalized.add(lower);
            }
        }
        final String normalizedDefault = Objects.requireNonNull(defaultValue, "defaultValue")
                .trim().toLowerCase(Locale.ROOT);
        if (!normalized.contains(normalizedDefault)) {
            throw new IllegalArgumentException("枚举默认值不在候选列表中: " + key + " -> " + defaultValue);
        }
        return new ConfigOption(
                key, propertyKey, false, category, effect, title, description,
                ValueType.ENUM, normalizedDefault, 0, 0, 0, normalized);
    }

    public static ConfigOption intOption(final String key,
                                         final String propertyKey,
                                         final ConfigCategory category,
                                         final ConfigEffect effect,
                                         final String title,
                                         final String description,
                                         final int defaultValue,
                                         final int minValue,
                                         final int maxValue,
                                         final int step) {
        if (minValue > maxValue) {
            throw new IllegalArgumentException("整数配置项范围非法: " + key + " [" + minValue + ", " + maxValue + "]");
        }
        if (step <= 0) {
            throw new IllegalArgumentException("整数配置项步长必须为正: " + key + " step=" + step);
        }
        if (defaultValue < minValue || defaultValue > maxValue) {
            throw new IllegalArgumentException("整数配置项默认值越界: " + key + " default=" + defaultValue);
        }
        return new ConfigOption(
                key, propertyKey, false, category, effect, title, description,
                ValueType.INT, defaultValue, minValue, maxValue, step, List.of());
    }

    public String key() {
        return key;
    }

    public String propertyKey() {
        return propertyKey;
    }

    public boolean invertProperty() {
        return invertProperty;
    }

    public ConfigCategory category() {
        return category;
    }

    public ConfigEffect effect() {
        return effect;
    }

    public String title() {
        return title;
    }

    public String description() {
        return description;
    }

    public ValueType type() {
        return type;
    }

    public Object defaultValue() {
        return defaultValue;
    }

    public int minValue() {
        return minValue;
    }

    public int maxValue() {
        return maxValue;
    }

    public int step() {
        return step;
    }

    public List<String> enumValues() {
        return enumValues;
    }

    /**
     * 校验并规范化外部传入的值；不合法时返回 {@code null}。
     */
    public Object normalizeValue(final Object raw) {
        if (raw == null) {
            return null;
        }
        return switch (type) {
            case BOOLEAN -> raw instanceof Boolean b ? b : null;
            case INT -> {
                if (raw instanceof Integer i && i >= minValue && i <= maxValue) {
                    yield i;
                }
                yield null;
            }
            case ENUM -> {
                if (raw instanceof String s) {
                    final String lower = s.trim().toLowerCase(Locale.ROOT);
                    yield enumValues.contains(lower) ? lower : null;
                }
                yield null;
            }
        };
    }

    @Override
    public String toString() {
        return "ConfigOption[" + key + ", type=" + type + ", effect=" + effect + "]";
    }
}

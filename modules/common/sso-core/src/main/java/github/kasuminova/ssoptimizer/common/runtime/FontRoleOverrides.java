package github.kasuminova.ssoptimizer.common.runtime;

import github.kasuminova.ssoptimizer.common.config.ConfigOption;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 单个字体角色对全局渲染与排版微调项的稀疏覆写集合，编码为 {@code key=value;...} 字符串。
 * 未出现在集合中的参数一律沿用全局默认配置。
 */
public final class FontRoleOverrides {

    public static final FontRoleOverrides EMPTY = new FontRoleOverrides(Map.of());

    public static final List<ConfigOption> OVERRIDABLE_OPTIONS = List.of(
            SsoConfigSchema.FONT_CJK_SIZE_SCALE,
            SsoConfigSchema.FONT_VERTICAL_OFFSET,
            SsoConfigSchema.FONT_OUTLINE_WIDTH,
            SsoConfigSchema.FONT_OUTLINE_ALPHA,
            SsoConfigSchema.FONT_GAMMA,
            SsoConfigSchema.FONT_WEIGHT,
            SsoConfigSchema.FONT_LETTER_SPACING,
            SsoConfigSchema.FONT_HINTING,
            SsoConfigSchema.FONT_FILTER_MODE
    );

    private static final Map<String, ConfigOption> BY_SHORT_KEY = buildShortKeyIndex();

    private final Map<String, Object> values;

    private FontRoleOverrides(final Map<String, Object> values) {
        this.values = values.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public static FontRoleOverrides decode(final @Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return EMPTY;
        }
        final Map<String, Object> parsed = new LinkedHashMap<>();
        final String[] parts = raw.split(";");
        for (final String part : parts) {
            final int eq = part.indexOf('=');
            if (eq <= 0 || eq >= part.length() - 1) {
                continue;
            }
            final String shortKey = part.substring(0, eq).trim();
            final String valueText = part.substring(eq + 1).trim();
            final ConfigOption option = BY_SHORT_KEY.get(shortKey);
            if (option == null || valueText.isEmpty()) {
                continue;
            }
            final Object validated = parseOptionValue(option, valueText);
            if (validated != null) {
                parsed.put(shortKey, validated);
            }
        }
        return parsed.isEmpty() ? EMPTY : new FontRoleOverrides(parsed);
    }

    public static FontRoleOverrides fromConfig(final @Nullable SsoConfigData data, final @Nullable FontRole role) {
        if (data == null || role == null || !role.concrete()) {
            return EMPTY;
        }
        final ConfigOption opt = SsoConfigSchema.fontOverridesOption(role);
        return opt != null ? decode(data.getString(opt)) : EMPTY;
    }

    public boolean isEmpty() {
        return values.isEmpty();
    }

    public boolean hasOverride(final @Nullable ConfigOption globalOption) {
        return globalOption != null && values.containsKey(shortKeyOf(globalOption));
    }

    public int resolveInt(final ConfigOption globalOption, final SsoConfigData globalData) {
        final Object override = values.get(shortKeyOf(globalOption));
        if (override instanceof Integer i) {
            return i;
        }
        return globalData.getInt(globalOption);
    }

    public String resolveString(final ConfigOption globalOption, final SsoConfigData globalData) {
        final Object override = values.get(shortKeyOf(globalOption));
        if (override instanceof String s) {
            return s;
        }
        return globalData.getString(globalOption);
    }

    public FontRoleOverrides withInt(final ConfigOption globalOption, final int value) {
        final String shortKey = requireSupportedShortKey(globalOption);
        if (globalOption.type() != ConfigOption.ValueType.INT) {
            throw new IllegalArgumentException("配置项不是整数类型: " + globalOption.key());
        }
        final int clamped = Math.max(globalOption.minValue(), Math.min(globalOption.maxValue(), value));
        final Map<String, Object> next = new LinkedHashMap<>(values);
        next.put(shortKey, clamped);
        return new FontRoleOverrides(next);
    }

    public FontRoleOverrides withString(final ConfigOption globalOption, final @Nullable String value) {
        final String shortKey = requireSupportedShortKey(globalOption);
        if (globalOption.type() != ConfigOption.ValueType.ENUM) {
            throw new IllegalArgumentException("配置项不是枚举类型: " + globalOption.key());
        }
        final String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (!globalOption.enumValues().contains(normalized)) {
            throw new IllegalArgumentException("非法枚举值: " + value + " for " + globalOption.key());
        }
        final Map<String, Object> next = new LinkedHashMap<>(values);
        next.put(shortKey, normalized);
        return new FontRoleOverrides(next);
    }

    public FontRoleOverrides without(final @Nullable ConfigOption globalOption) {
        if (globalOption == null) {
            return this;
        }
        final String shortKey = shortKeyOf(globalOption);
        if (!values.containsKey(shortKey)) {
            return this;
        }
        final Map<String, Object> next = new LinkedHashMap<>(values);
        next.remove(shortKey);
        return next.isEmpty() ? EMPTY : new FontRoleOverrides(next);
    }

    public String encode() {
        if (values.isEmpty()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder(values.size() * 20);
        for (final ConfigOption option : OVERRIDABLE_OPTIONS) {
            final String shortKey = shortKeyOf(option);
            final Object value = values.get(shortKey);
            if (value == null) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(';');
            }
            sb.append(shortKey).append('=').append(value);
        }
        return sb.toString();
    }

    static String shortKeyOf(final ConfigOption option) {
        final String full = option.key();
        return full.startsWith("font.") ? full.substring("font.".length()) : full;
    }

    private static String requireSupportedShortKey(final ConfigOption option) {
        if (option == null) {
            throw new IllegalArgumentException("option 不能为空");
        }
        final String shortKey = shortKeyOf(option);
        if (!BY_SHORT_KEY.containsKey(shortKey)) {
            throw new IllegalArgumentException("不支持逐角色覆写的配置项: " + option.key());
        }
        return shortKey;
    }

    private static @Nullable Object parseOptionValue(final ConfigOption option, final String text) {
        return switch (option.type()) {
            case INT -> {
                try {
                    final int parsed = Integer.parseInt(text);
                    yield (parsed >= option.minValue() && parsed <= option.maxValue()) ? parsed : null;
                } catch (final NumberFormatException e) {
                    yield null;
                }
            }
            case ENUM -> {
                final String lower = text.toLowerCase(Locale.ROOT);
                yield option.enumValues().contains(lower) ? lower : null;
            }
            default -> null;
        };
    }

    private static Map<String, ConfigOption> buildShortKeyIndex() {
        final Map<String, ConfigOption> map = new LinkedHashMap<>(OVERRIDABLE_OPTIONS.size() * 2);
        for (final ConfigOption option : OVERRIDABLE_OPTIONS) {
            map.put(shortKeyOf(option), option);
        }
        return Collections.unmodifiableMap(map);
    }

    @Override
    public boolean equals(final @Nullable Object obj) {
        return this == obj || (obj instanceof FontRoleOverrides other && values.equals(other.values));
    }

    @Override
    public int hashCode() {
        return values.hashCode();
    }

    @Override
    public String toString() {
        return encode();
    }

}

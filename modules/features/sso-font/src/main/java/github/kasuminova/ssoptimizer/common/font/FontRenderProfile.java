package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.config.ConfigOption;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.runtime.FontChainCodec;
import github.kasuminova.ssoptimizer.common.runtime.FontRole;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public record FontRenderProfile(List<String> globalChain,
                                Map<FontRole, RoleSettings> roleSettings,
                                float outlineWidthPx,
                                float outlineAlphaScale,
                                float gamma,
                                float weightPx,
                                float cjkSizeScale,
                                float letterSpacingPx,
                                float verticalOffsetPx,
                                String hinting,
                                FilterMode filterMode) {

    public record RoleSettings(List<String> fontChain, float sizeScale, int targetWeight) {
        public RoleSettings {
            fontChain = fontChain == null ? List.of() : List.copyOf(fontChain);
            sizeScale = Float.isFinite(sizeScale) && sizeScale > 0f ? sizeScale : 1.0f;
            targetWeight = targetWeight > 0 ? Math.max(100, Math.min(900, targetWeight)) : 0;
        }
    }

    public enum FilterMode {
        AUTO,
        LINEAR,
        NEAREST
    }

    public FontRenderProfile {
        globalChain = globalChain == null ? List.of() : List.copyOf(globalChain);
        final EnumMap<FontRole, RoleSettings> copy = new EnumMap<>(FontRole.class);
        if (roleSettings != null) {
            copy.putAll(roleSettings);
        }
        roleSettings = Collections.unmodifiableMap(copy);
    }

    public static FontRenderProfile current() {
        return from(SsoConfig.current());
    }

    public static FontRenderProfile from(final SsoConfigData data) {
        final List<String> global = FontChainCodec.decode(data.getString(SsoConfigSchema.FONT_ROLE_GLOBAL_CHAIN));
        final EnumMap<FontRole, RoleSettings> map = new EnumMap<>(FontRole.class);
        for (final FontRole role : FontRole.values()) {
            if (!role.concrete()) {
                continue;
            }
            final ConfigOption chainOpt = SsoConfigSchema.fontChainOption(role);
            final ConfigOption scaleOpt = SsoConfigSchema.fontScaleOption(role);
            final ConfigOption weightOpt = SsoConfigSchema.fontWeightOption(role);
            final List<String> chain = FontChainCodec.decode(data.getString(chainOpt));
            final float scale = scaleOpt != null ? data.getInt(scaleOpt) / 100.0f : role.defaultScalePercent() / 100.0f;
            final int weight = weightOpt != null ? data.getInt(weightOpt) : 0;
            map.put(role, new RoleSettings(chain, scale, weight));
        }
        return new FontRenderProfile(
                global,
                map,
                data.getInt(SsoConfigSchema.FONT_OUTLINE_WIDTH) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_OUTLINE_ALPHA) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_GAMMA) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_WEIGHT) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_LETTER_SPACING),
                data.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET) * 0.2f,
                data.getString(SsoConfigSchema.FONT_HINTING),
                parseFilterMode(data.getString(SsoConfigSchema.FONT_FILTER_MODE))
        );
    }

    public List<String> effectiveChainFor(final FontRole role) {
        final RoleSettings settings = role != null ? roleSettings.get(role) : null;
        if (settings != null && !settings.fontChain().isEmpty()) {
            return settings.fontChain();
        }
        return globalChain;
    }

    public float sizeScaleFor(final FontRole role) {
        final RoleSettings settings = role != null ? roleSettings.get(role) : null;
        if (settings != null) {
            return settings.sizeScale();
        }
        return role != null ? role.defaultScalePercent() / 100.0f : 1.0f;
    }

    public int targetWeightFor(final FontRole role) {
        final RoleSettings settings = role != null ? roleSettings.get(role) : null;
        return settings != null ? settings.targetWeight() : 0;
    }

    public boolean useNearestFilter() {
        return filterMode == FilterMode.NEAREST
                || (filterMode == FilterMode.AUTO && "mono".equals(hinting));
    }

    private static FilterMode parseFilterMode(final String raw) {
        if (raw == null) {
            return FilterMode.AUTO;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "linear" -> FilterMode.LINEAR;
            case "nearest" -> FilterMode.NEAREST;
            default -> FilterMode.AUTO;
        };
    }
}

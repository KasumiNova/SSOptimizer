package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.config.ConfigOption;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.runtime.FontChainCodec;
import github.kasuminova.ssoptimizer.common.runtime.FontRole;
import github.kasuminova.ssoptimizer.common.runtime.FontRoleOverrides;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public record FontRenderProfile(
        List<String> globalChain,
        Map<FontRole, RoleSettings> roleSettings,
        RenderStyle globalStyle
) {

    public record RenderStyle(
            float outlineWidthPx,
            float outlineAlphaScale,
            float gamma,
            float weightPx,
            float cjkSizeScale,
            float letterSpacingPx,
            float verticalOffsetPx,
            String hinting,
            FilterMode filterMode
    ) {

        public RenderStyle {
            hinting = (hinting == null || hinting.isBlank()) ? "auto" : hinting.trim().toLowerCase(Locale.ROOT);
            filterMode = filterMode == null ? FilterMode.AUTO : filterMode;
        }

        public boolean useNearestFilter() {
            return filterMode == FilterMode.NEAREST
                    || (filterMode == FilterMode.AUTO && "mono".equals(hinting));
        }

    }

    public record RoleSettings(
            List<String> fontChain,
            float sizeScale,
            int targetWeight,
            @Nullable RenderStyle styleOverride
    ) {

        public RoleSettings(final List<String> fontChain, final float sizeScale, final int targetWeight) {
            this(fontChain, sizeScale, targetWeight, null);
        }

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

    public FontRenderProfile(final List<String> globalChain,
                             final Map<FontRole, RoleSettings> roleSettings,
                             final float outlineWidthPx,
                             final float outlineAlphaScale,
                             final float gamma,
                             final float weightPx,
                             final float cjkSizeScale,
                             final float letterSpacingPx,
                             final float verticalOffsetPx,
                             final String hinting,
                             final FilterMode filterMode) {
        this(
                globalChain,
                roleSettings,
                new RenderStyle(
                        outlineWidthPx, outlineAlphaScale, gamma, weightPx,
                        cjkSizeScale, letterSpacingPx, verticalOffsetPx, hinting, filterMode
                )
        );
    }

    public FontRenderProfile {
        globalChain = globalChain == null ? List.of() : List.copyOf(globalChain);
        final EnumMap<FontRole, RoleSettings> copy = new EnumMap<>(FontRole.class);
        if (roleSettings != null) {
            copy.putAll(roleSettings);
        }
        roleSettings = Collections.unmodifiableMap(copy);
        globalStyle = globalStyle != null
                ? globalStyle
                : new RenderStyle(1.0f, 0.65f, 1.45f, 0.0f, 1.0f, 0.0f, -0.6f, "auto", FilterMode.AUTO);
    }

    public static FontRenderProfile current() {
        return from(SsoConfig.current());
    }

    public static FontRenderProfile from(final SsoConfigData data) {
        final List<String> global = FontChainCodec.decode(data.getString(SsoConfigSchema.FONT_ROLE_GLOBAL_CHAIN));
        final RenderStyle baseStyle = resolveStyle(data, FontRoleOverrides.EMPTY);
        final EnumMap<FontRole, RoleSettings> map = new EnumMap<>(FontRole.class);
        for (final FontRole role : FontRole.values()) {
            if (!role.concrete()) {
                continue;
            }
            final ConfigOption chainOpt = SsoConfigSchema.fontChainOption(role);
            final ConfigOption scaleOpt = SsoConfigSchema.fontScaleOption(role);
            final ConfigOption weightOpt = SsoConfigSchema.fontWeightOption(role);
            final List<String> chain = chainOpt != null ? FontChainCodec.decode(data.getString(chainOpt)) : List.of();
            final float scale = scaleOpt != null ? data.getInt(scaleOpt) / 100.0f : role.defaultScalePercent() / 100.0f;
            final int weight = weightOpt != null ? data.getInt(weightOpt) : 0;
            final FontRoleOverrides overrides = FontRoleOverrides.fromConfig(data, role);
            final RenderStyle roleStyle = overrides.isEmpty() ? null : resolveStyle(data, overrides);
            map.put(role, new RoleSettings(chain, scale, weight, roleStyle));
        }
        return new FontRenderProfile(global, map, baseStyle);
    }

    private static RenderStyle resolveStyle(final SsoConfigData data, final FontRoleOverrides overrides) {
        return new RenderStyle(
                overrides.resolveInt(SsoConfigSchema.FONT_OUTLINE_WIDTH, data) / 100.0f,
                overrides.resolveInt(SsoConfigSchema.FONT_OUTLINE_ALPHA, data) / 100.0f,
                overrides.resolveInt(SsoConfigSchema.FONT_GAMMA, data) / 100.0f,
                overrides.resolveInt(SsoConfigSchema.FONT_WEIGHT, data) / 100.0f,
                overrides.resolveInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE, data) / 100.0f,
                overrides.resolveInt(SsoConfigSchema.FONT_LETTER_SPACING, data),
                overrides.resolveInt(SsoConfigSchema.FONT_VERTICAL_OFFSET, data) * 0.2f,
                overrides.resolveString(SsoConfigSchema.FONT_HINTING, data),
                parseFilterMode(overrides.resolveString(SsoConfigSchema.FONT_FILTER_MODE, data))
        );
    }

    public RenderStyle styleFor(final @Nullable FontRole role) {
        final RoleSettings settings = role != null ? roleSettings.get(role) : null;
        if (settings != null) {
            final RenderStyle override = settings.styleOverride();
            if (override != null) {
                return override;
            }
        }
        return globalStyle;
    }

    public List<String> effectiveChainFor(final @Nullable FontRole role) {
        final RoleSettings settings = role != null ? roleSettings.get(role) : null;
        if (settings != null && !settings.fontChain().isEmpty()) {
            return settings.fontChain();
        }
        return globalChain;
    }

    public float sizeScaleFor(final @Nullable FontRole role) {
        final RoleSettings settings = role != null ? roleSettings.get(role) : null;
        if (settings != null) {
            return settings.sizeScale();
        }
        return role != null ? role.defaultScalePercent() / 100.0f : 1.0f;
    }

    public int targetWeightFor(final @Nullable FontRole role) {
        final RoleSettings settings = role != null ? roleSettings.get(role) : null;
        return settings != null ? settings.targetWeight() : 0;
    }

    public float cjkSizeScale() {
        return globalStyle.cjkSizeScale();
    }

    public float verticalOffsetPx() {
        return globalStyle.verticalOffsetPx();
    }

    public String hinting() {
        return globalStyle.hinting();
    }

    public boolean useNearestFilter() {
        return globalStyle.useNearestFilter();
    }

    private static FilterMode parseFilterMode(final @Nullable String raw) {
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

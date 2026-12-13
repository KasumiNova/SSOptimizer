package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.font.layout.OutlineGlyphProvider;

import java.util.Locale;

public record FontRenderProfile(String cjkFontId,
                                String uiFontId,
                                String titleFontId,
                                String monoFontId,
                                OutlineGlyphProvider.BorderStyle borderStyle,
                                float outlineWidthPx,
                                float outlineAlphaScale,
                                float gamma,
                                float weightPx,
                                float sizeScale,
                                float cjkSizeScale,
                                float smallSizeScale,
                                float letterSpacingPx,
                                float verticalOffsetPx,
                                String hinting,
                                FilterMode filterMode) {

    public enum FilterMode {
        AUTO,
        LINEAR,
        NEAREST
    }

    public static FontRenderProfile current() {
        return from(SsoConfig.current());
    }

    public static FontRenderProfile from(final SsoConfigData data) {
        return new FontRenderProfile(
                data.getString(SsoConfigSchema.FONT_CJK_FONT),
                data.getString(SsoConfigSchema.FONT_UI_FONT),
                data.getString(SsoConfigSchema.FONT_TITLE_FONT),
                data.getString(SsoConfigSchema.FONT_MONO_FONT),
                parseBorderStyle(data.getString(SsoConfigSchema.FONT_OUTLINE_STYLE)),
                data.getInt(SsoConfigSchema.FONT_OUTLINE_WIDTH) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_OUTLINE_ALPHA) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_GAMMA) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_WEIGHT) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_SIZE_SCALE) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_CJK_SIZE_SCALE) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_SMALL_SIZE_SCALE) / 100.0f,
                data.getInt(SsoConfigSchema.FONT_LETTER_SPACING),
                data.getInt(SsoConfigSchema.FONT_VERTICAL_OFFSET) * 0.2f,
                data.getString(SsoConfigSchema.FONT_HINTING),
                parseFilterMode(data.getString(SsoConfigSchema.FONT_FILTER_MODE))
        );
    }

    public boolean useNearestFilter() {
        return filterMode == FilterMode.NEAREST
                || (filterMode == FilterMode.AUTO && "mono".equals(hinting));
    }

    private static OutlineGlyphProvider.BorderStyle parseBorderStyle(final String raw) {
        if (raw == null) {
            return OutlineGlyphProvider.BorderStyle.AUTO;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "stroke" -> OutlineGlyphProvider.BorderStyle.STROKE;
            case "shadow" -> OutlineGlyphProvider.BorderStyle.SHADOW;
            case "off" -> OutlineGlyphProvider.BorderStyle.OFF;
            default -> OutlineGlyphProvider.BorderStyle.AUTO;
        };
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

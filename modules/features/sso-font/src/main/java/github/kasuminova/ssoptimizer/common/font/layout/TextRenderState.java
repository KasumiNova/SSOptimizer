package github.kasuminova.ssoptimizer.common.font.layout;

import org.jspecify.annotations.Nullable;

public record TextRenderState(
        @Nullable String text,
        float drawX,
        float drawY,
        float fontSize,
        int textColorRgb,
        float textAlpha,
        int outlineColorRgb,
        float borderAlpha,
        float shadowAlpha,
        int highlightColorRgb,
        float highlightAlpha,
        int @Nullable [] wordColorsRgb,
        float @Nullable [] colorAlphas,
        int selectionStart,
        int selectionEnd,
        boolean @Nullable [] charSelectionFlags,
        int @Nullable [] charWordIndexes,
        boolean underlineEnabled,
        boolean shadowEnabled,
        boolean borderEnabled,
        float shadowOffsetX,
        float shadowOffsetY,
        int shadowCopies,
        float shadowScale,
        boolean compactFont,
        float shear,
        boolean visible
) {

    public static Builder builder(final @Nullable String text) {
        return new Builder(text);
    }

    public static final class Builder {

        private final @Nullable String text;

        private float drawX;
        private float drawY;
        private float fontSize          = 15f;
        private int   textColorRgb      = 0xFFFFFF;
        private float textAlpha         = 1f;
        private int   outlineColorRgb   = 0x000000;
        private float borderAlpha       = 1f;
        private float shadowAlpha       = 1f;
        private int   highlightColorRgb = 0xFFFFFF;
        private float highlightAlpha    = 1f;

        private int @Nullable []     wordColorsRgb;
        private float @Nullable []   colorAlphas;
        private boolean @Nullable [] charSelectionFlags;
        private int @Nullable []     charWordIndexes;

        private int     selectionStart = -1;
        private int     selectionEnd   = -1;
        private boolean underlineEnabled;
        private boolean shadowEnabled;
        private boolean borderEnabled;
        private float   shadowOffsetX  = 1f;
        private float   shadowOffsetY  = -1f;
        private int     shadowCopies;
        private float   shadowScale    = 0.25f;
        private boolean compactFont;
        private float   shear;
        private boolean visible;

        private Builder(final @Nullable String text) {
            this.text = text;
        }

        public Builder draw(float drawX, float drawY) {
            this.drawX = drawX;
            this.drawY = drawY;
            return this;
        }

        public Builder fontSize(float fontSize) {
            this.fontSize = fontSize;
            return this;
        }

        public Builder textColor(int rgb, float alpha) {
            this.textColorRgb = rgb;
            this.textAlpha = alpha;
            return this;
        }

        public Builder outlineColor(int rgb) {
            this.outlineColorRgb = rgb;
            return this;
        }

        public Builder borderAlpha(float borderAlpha) {
            this.borderAlpha = borderAlpha;
            return this;
        }

        public Builder shadowAlpha(float shadowAlpha) {
            this.shadowAlpha = shadowAlpha;
            return this;
        }

        public Builder highlightColor(int rgb, float alpha) {
            this.highlightColorRgb = rgb;
            this.highlightAlpha = alpha;
            return this;
        }

        public Builder wordColors(final int @Nullable [] rgb, final float @Nullable [] alphas) {
            this.wordColorsRgb = rgb;
            this.colorAlphas = alphas;
            return this;
        }

        public Builder selection(int start, int end) {
            this.selectionStart = start;
            this.selectionEnd = end;
            return this;
        }

        public Builder charSelection(final boolean @Nullable [] flags, final int @Nullable [] wordIndexes) {
            this.charSelectionFlags = flags;
            this.charWordIndexes = wordIndexes;
            return this;
        }

        public Builder underlineEnabled(boolean underlineEnabled) {
            this.underlineEnabled = underlineEnabled;
            return this;
        }

        public Builder shadowEnabled(boolean shadowEnabled) {
            this.shadowEnabled = shadowEnabled;
            return this;
        }

        public Builder borderEnabled(boolean borderEnabled) {
            this.borderEnabled = borderEnabled;
            return this;
        }

        public Builder shadowOffset(float x, float y) {
            this.shadowOffsetX = x;
            this.shadowOffsetY = y;
            return this;
        }

        public Builder outline(int copies, float scale) {
            this.shadowCopies = copies;
            this.shadowScale = scale;
            return this;
        }

        public Builder compactFont(boolean compactFont) {
            this.compactFont = compactFont;
            return this;
        }

        public Builder shear(float shear) {
            this.shear = shear;
            return this;
        }

        public Builder visible(boolean visible) {
            this.visible = visible;
            return this;
        }

        public TextRenderState build() {
            return new TextRenderState(text, drawX, drawY, fontSize,
                    textColorRgb, textAlpha, outlineColorRgb, borderAlpha, shadowAlpha,
                    highlightColorRgb, highlightAlpha, wordColorsRgb, colorAlphas,
                    selectionStart, selectionEnd, charSelectionFlags, charWordIndexes,
                    underlineEnabled, shadowEnabled, borderEnabled,
                    shadowOffsetX, shadowOffsetY, shadowCopies, shadowScale,
                    compactFont, shear, visible);
        }

    }

}

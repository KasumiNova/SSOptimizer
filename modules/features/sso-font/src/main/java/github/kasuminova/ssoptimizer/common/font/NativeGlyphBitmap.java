package github.kasuminova.ssoptimizer.common.font;

import org.jspecify.annotations.Nullable;

public record NativeGlyphBitmap(
        int width,
        int height,
        int @Nullable [] argbPixels,
        int xOffset,
        int yOffset,
        int xAdvance
) {

    public boolean hasImage() {
        return width > 0
                && height > 0
                && argbPixels != null
                && argbPixels.length >= width * height;
    }

}

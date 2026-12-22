package github.kasuminova.ssoptimizer.common.font;

public record NativeGlyphBitmap(int width,
                                int height,
                                int[] argbPixels,
                                int xOffset,
                                int yOffset,
                                int xAdvance) {

    public boolean hasImage() {
        return width > 0
                && height > 0
                && argbPixels != null
                && argbPixels.length >= width * height;
    }
}

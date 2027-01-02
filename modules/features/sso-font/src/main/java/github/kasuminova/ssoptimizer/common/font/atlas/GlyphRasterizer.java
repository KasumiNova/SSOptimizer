package github.kasuminova.ssoptimizer.common.font.atlas;

import github.kasuminova.ssoptimizer.common.font.NativeGlyphBitmap;
import org.jspecify.annotations.Nullable;

@FunctionalInterface
public interface GlyphRasterizer {

    @Nullable
    NativeGlyphBitmap rasterize(int codePoint, int baseline, float strokeWidthPx);

}

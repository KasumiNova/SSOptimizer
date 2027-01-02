package github.kasuminova.ssoptimizer.common.font.layout;

import org.jspecify.annotations.Nullable;

public interface OutlineGlyphProvider extends GlyphProvider {

    boolean synthesizesOutline();

    @Nullable
    GlyphMetrics strokedGlyph(int codePoint, float strokeWidthLogicalPx);

    float currentBucketScale();

    default float devicePixelScale() {
        return currentBucketScale();
    }

    default float baselineLogicalPx() {
        return Float.NaN;
    }

    /**
     * 是否将字形对齐到设备像素网格；飘字等连续平移缩放场景应返回 false 以避免抖动。
     */
    default boolean snapToDeviceGrid() {
        return true;
    }

    default float borderStrokeWidthLogicalPx() {
        return 1.0f;
    }

    default float borderAlphaScale() {
        return 1.0f;
    }

}

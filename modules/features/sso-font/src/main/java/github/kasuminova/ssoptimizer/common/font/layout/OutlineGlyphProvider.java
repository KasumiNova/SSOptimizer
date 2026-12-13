package github.kasuminova.ssoptimizer.common.font.layout;

public interface OutlineGlyphProvider extends GlyphProvider {

    enum BorderStyle {
        AUTO,
        STROKE,
        SHADOW,
        OFF
    }

    boolean synthesizesOutline();

    GlyphMetrics strokedGlyph(int codePoint, float strokeWidthLogicalPx);

    float currentBucketScale();

    default BorderStyle borderStyle() {
        return BorderStyle.STROKE;
    }

    default float borderStrokeWidthLogicalPx() {
        return 1.0f;
    }

    default float borderAlphaScale() {
        return 1.0f;
    }
}

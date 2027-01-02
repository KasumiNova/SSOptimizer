package github.kasuminova.ssoptimizer.common.font.layout;

import org.jspecify.annotations.Nullable;

public interface GlyphProvider {

    @Nullable
    GlyphMetrics glyph(int codePoint);

    @Nullable
    Integer kerning(int prevCodePoint, int codePoint);

    default int kerningAmount(final int prevCodePoint, final int codePoint) {
        final Integer amount = kerning(prevCodePoint, codePoint);
        return amount == null ? 0 : amount;
    }

    int nominalFontSize();

    int lineHeight();

    /**
     * 仅允许逻辑线程调用；实现可在返回值上保存本次布局的尺寸档位状态。
     */
    default GlyphProvider forScale(final float scale) {
        return this;
    }

    /**
     * 聚合配置修订号、图集代数与当前缩放档位，值变化时调用方必须失效相对坐标布局缓存。
     */
    default long layoutEpoch(final float scale) {
        return 0L;
    }

    default void flushPendingUploads() {
    }

    default boolean usesAtlasTexture() {
        return false;
    }

}

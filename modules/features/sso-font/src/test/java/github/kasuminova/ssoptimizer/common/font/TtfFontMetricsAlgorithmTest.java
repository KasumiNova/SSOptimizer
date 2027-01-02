package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.font.atlas.GlyphAtlasPage;
import github.kasuminova.ssoptimizer.common.font.atlas.GlyphSlot;
import github.kasuminova.ssoptimizer.common.font.layout.CachedTextLayout;
import github.kasuminova.ssoptimizer.common.font.layout.GlyphMetrics;
import github.kasuminova.ssoptimizer.common.font.layout.OutlineGlyphProvider;
import github.kasuminova.ssoptimizer.common.font.layout.TextLayoutEngine;
import github.kasuminova.ssoptimizer.common.font.layout.TextRenderState;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TtfFontMetricsAlgorithmTest {

    @Test
    void calibrationCompensatesDifferentFaceInkRatiosTiersAndClampsExtremes() {
        final float normalBodyCjk = TtfGlyphProvider.computeCalibrationFactor(
                true, OriginalGameFontOverrides.FontSizeTier.BODY, 15, 15, 10.0f, 64.0f, 64.0f * 0.88f);
        assertEquals(1.0f, normalBodyCjk, 0.001f);

        final float compactInkCjk = TtfGlyphProvider.computeCalibrationFactor(
                true, OriginalGameFontOverrides.FontSizeTier.BODY, 15, 15, 10.0f, 64.0f, 64.0f * 0.70f);
        assertEquals((13.2f / 15.0f) / 0.70f, compactInkCjk, 0.001f);

        final float tinyCjkClamped = TtfGlyphProvider.computeCalibrationFactor(
                true, OriginalGameFontOverrides.FontSizeTier.BODY, 15, 15, 10.0f, 64.0f, 64.0f * 0.40f);
        assertEquals(1.30f, tinyCjkClamped, 0.001f);

        final float largeTitleCjk = TtfGlyphProvider.computeCalibrationFactor(
                true, OriginalGameFontOverrides.FontSizeTier.LARGE, 20, 20, 14.0f, 64.0f, 64.0f * 0.90f);
        assertEquals((18.0f * 0.90f / 20.0f) / 0.90f, largeTitleCjk, 0.001f);

        final float orbitron12Cjk = TtfGlyphProvider.computeCalibrationFactor(
                true, OriginalGameFontOverrides.FontSizeTier.COMPACT, 12, 15, 9.0f, 64.0f, 64.0f * 0.90f);
        assertEquals((9.0f * 1.32f / 12.0f) / 0.90f, orbitron12Cjk, 0.001f);

        final float victorPrimary = TtfGlyphProvider.computeCalibrationFactor(
                false, OriginalGameFontOverrides.FontSizeTier.SMALL, 10, 9, 5.0f, 64.0f, 64.0f * 0.62f);
        assertEquals((9.0f * 0.78f / 10.0f) / 0.62f, victorPrimary, 0.001f);

        final float victorCjk = TtfGlyphProvider.computeCalibrationFactor(
                true, OriginalGameFontOverrides.FontSizeTier.SMALL, 10, 9, 5.0f, 64.0f, 64.0f * 0.90f);
        assertEquals((9.0f * 0.96f / 10.0f) / 0.90f, victorCjk, 0.001f);
    }

    @Test
    void floatingBaselineAvoidsFractionalBucketDriftAcrossScales() {
        final GlyphAtlasPage page = new GlyphAtlasPage(64, () -> false);
        final TtfGlyphProvider.LayoutEntry layout = TtfGlyphProvider.LayoutEntry.visible(null, 10.0f);
        final GlyphSlot slot100 = new GlyphSlot(page, 0, 0, 10, 10, 0, -10, 0f, 0f, 0.1f, 0.1f);
        final GlyphSlot slot150 = new GlyphSlot(page, 0, 0, 15, 15, 0, -15, 0f, 0f, 0.1f, 0.1f);

        final GlyphMetrics m100 = TtfGlyphProvider.slotMetrics(layout, slot100, 1.0f, 11.0f, 0.0f);
        final GlyphMetrics m150 = TtfGlyphProvider.slotMetrics(layout, slot150, 1.5f, 11.0f, 0.0f);

        assertEquals(1.0f, m100.bearingY(), 0.0001f);
        assertEquals(m100.bearingY(), m150.bearingY(), 0.0001f);
    }

    @Test
    void textLayoutSnapsLineBaselineUsingDeviceScaleInsteadOfBucketScale() {
        // 模拟 ORBITRON_16（nominal=20, fontSize=16 -> scale=0.8），设备缩放 1.0x 但图集桶为 0.75x。
        final OutlineGlyphProvider provider = new OutlineGlyphProvider() {

            @Override
            public boolean synthesizesOutline() {
                return true;
            }

            @Override
            public @Nullable GlyphMetrics strokedGlyph(final int codePoint, final float strokeWidthLogicalPx) {
                return null;
            }

            @Override
            public float currentBucketScale() {
                return 0.75f;
            }

            @Override
            public float devicePixelScale() {
                return 1.0f;
            }

            @Override
            public float baselineLogicalPx() {
                return 17.0f;
            }

            @Override
            public GlyphMetrics glyph(final int codePoint) {
                if (codePoint == '_') {
                    return new GlyphMetrics(0f, 10f, 18.0f, 10f, 2f, 0f, 0f, 0.1f, 0.1f, 1);
                }
                final float bitmapTop = codePoint == 'A' ? 12.0f : 13.0f;
                return new GlyphMetrics(0f, 10f, 17.0f - bitmapTop, 10f, bitmapTop, 0f, 0f, 0.1f, 0.1f, 1);
            }

            @Override
            public @Nullable Integer kerning(final int prevCodePoint, final int codePoint) {
                return null;
            }

            @Override
            public int nominalFontSize() {
                return 20;
            }

            @Override
            public int lineHeight() {
                return 20;
            }

            @Override
            public boolean usesAtlasTexture() {
                return true;
            }

        };

        final CachedTextLayout layout = TextLayoutEngine.layoutCompact(
                TextRenderState.builder("AB")
                        .fontSize(16.0f)
                        .selection(0, 0)
                        .underlineEnabled(true)
                        .build(),
                provider);

        assertEquals(1.0f, layout.snapGrid(), 0.0001f);
        final float[] geom = layout.packed().geometry();
        // 两个字符高度不同，但底边（基线）必须完全重合在对齐到 1.0x 物理像素的同一行（-14.0）。
        final float bottomA = geom[3];
        final float bottomB = geom[8 * 2 + 3];
        assertEquals(bottomA, bottomB, 0.0001f);
        assertEquals(Math.round(bottomA), bottomA, 0.0001f);
        // 下划线也对齐到 1.0x 物理像素网格。
        final float underlineTop = geom[8 + 1];
        assertEquals(Math.round(underlineTop), underlineTop, 0.0001f);
    }

}

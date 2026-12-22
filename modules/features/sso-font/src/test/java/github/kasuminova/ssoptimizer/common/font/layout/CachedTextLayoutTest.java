package github.kasuminova.ssoptimizer.common.font.layout;

import github.kasuminova.ssoptimizer.bridge.draw.FontDraw.PackedText;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CachedTextLayoutTest {

    @Test
    void staticTextSnapsWholeStringToDeviceGridWhileFloatingTextTranslatesSmoothly() {
        final FakeOutlineProvider staticProvider = new FakeOutlineProvider(1.5f, true, 10, 10);
        final CachedTextLayout staticLayout = TextLayoutEngine.layoutSimple(
                "AB", 15f, false, false, 1f, -1f, 0, 0.25f, false, 0f, staticProvider);

        assertEquals(1.5f, staticLayout.snapGrid(), 1e-6f);
        assertEquals(Math.round(10.4f * 1.5f) / 1.5f, staticLayout.resolveOffsetX(10.4f), 1e-6f);
        assertEquals(Math.round(20.2f * 1.5f) / 1.5f, staticLayout.resolveOffsetY(20.2f), 1e-6f);
        assertTrue(staticLayout.packed().axisAligned());
        assertNull(staticLayout.packed().perQuadColors());

        final FakeOutlineProvider floatingProvider = new FakeOutlineProvider(1.5f, false, 10, 10);
        final CachedTextLayout floatingLayout = TextLayoutEngine.layoutSimple(
                "AB", 15f, false, false, 1f, -1f, 0, 0.25f, false, 0f, floatingProvider);

        assertEquals(0f, floatingLayout.snapGrid(), 1e-6f);
        assertEquals(10.4f, floatingLayout.resolveOffsetX(10.4f), 1e-6f);
        assertEquals(20.2f, floatingLayout.resolveOffsetY(20.2f), 1e-6f);
    }

    @Test
    void strokeAndFillPartitionOrderAndTextureRunSplitting() {
        final FakeOutlineProvider provider = new FakeOutlineProvider(1.0f, true, 11, 22);
        final CachedTextLayout bordered = TextLayoutEngine.layoutSimple(
                "AB", 15f, true, false, 1f, -1f, 0, 0.25f, false, 0f, provider);

        final PackedText packed = bordered.packed();
        assertEquals(4, packed.quadCount());
        assertEquals(2, packed.runCount());
        assertEquals(PackedText.COLOR_ROLE_STROKE, packed.runColorRole(0));
        assertEquals(22, packed.runTextureId(0));
        assertEquals(2, packed.runEndQuad(0));
        assertEquals(PackedText.COLOR_ROLE_FILL, packed.runColorRole(1));
        assertEquals(11, packed.runTextureId(1));
        assertEquals(4, packed.runEndQuad(1));
        assertEquals(11, packed.lastTextureId());

        final CachedTextLayout shadowed = TextLayoutEngine.layoutSimple(
                "AB", 15f, false, true, 1.4f, -1.6f, 0, 0.25f, false, 0f, provider);
        assertEquals(4, shadowed.packed().quadCount());
        assertEquals(2, shadowed.packed().runCount());
        assertEquals(PackedText.COLOR_ROLE_SHADOW, shadowed.packed().runColorRole(0));
        assertEquals(2, shadowed.packed().runEndQuad(0));
        assertEquals(PackedText.COLOR_ROLE_FILL, shadowed.packed().runColorRole(1));
        assertEquals(4, shadowed.packed().runEndQuad(1));
    }

    @Test
    void shearedTextUsesShearedStrideAndDisablesGridSnapping() {
        final FakeOutlineProvider provider = new FakeOutlineProvider(2.0f, true, 7, 7);
        final CachedTextLayout layout = TextLayoutEngine.layoutSimple(
                "A", 15f, false, false, 1f, -1f, 0, 0.25f, false, 0.25f, provider);

        final PackedText packed = layout.packed();
        assertFalse(packed.axisAligned());
        assertEquals(0f, layout.snapGrid(), 1e-6f);
        assertEquals(1, packed.quadCount());
        assertEquals(PackedText.SHEARED_STRIDE, packed.geometry().length);

        final float[] g = packed.geometry();
        final float yTop = g[1];
        final float yBottom = g[5];
        assertEquals(g[0] - 0.25f * yTop, g[4] - 0.25f * yBottom, 1e-5f);
    }

    @Test
    void selectionHighlightingProducesPerQuadColorsMatchingLegacyLayout() {
        final FakeOutlineProvider provider = new FakeOutlineProvider(1.0f, true, 5, 5);
        final TextRenderState state = TextRenderState.builder("ABC")
                .draw(0f, 0f)
                .fontSize(15f)
                .textColor(0x112233, 1.0f)
                .highlightColor(0xFF00AA, 0.5f)
                .selection(1, 1)
                .build();

        final CachedTextLayout compact = TextLayoutEngine.layoutCompact(state, provider);
        final PackedText packed = compact.packed();
        assertEquals(3, packed.quadCount());
        assertNotNull(packed.perQuadColors());
        assertEquals(PackedText.COLOR_ROLE_PER_QUAD, packed.runColorRole(0));

        final int expectedNormal = TextLayoutEngine.packColor(0x112233, 1.0f);
        final int expectedHighlight = TextLayoutEngine.packColor(0xFF00AA, 0.5f);
        assertEquals(expectedNormal, packed.perQuadColors()[0]);
        assertEquals(expectedHighlight, packed.perQuadColors()[1]);
        assertEquals(expectedNormal, packed.perQuadColors()[2]);
    }

    @Test
    void zeroAtlasTextureMarksLayoutUncacheable() {
        final FakeOutlineProvider zeroTexProvider = new FakeOutlineProvider(1.0f, true, 0, 0);
        final CachedTextLayout layout = TextLayoutEngine.layoutSimple(
                "A", 15f, false, false, 1f, -1f, 0, 0.25f, false, 0f, zeroTexProvider);
        assertFalse(layout.cacheable());
    }

    private static final class FakeOutlineProvider implements OutlineGlyphProvider {
        private final float bucketScale;
        private final boolean snap;
        private final int fillTexture;
        private final int strokeTexture;

        FakeOutlineProvider(final float bucketScale, final boolean snap,
                            final int fillTexture, final int strokeTexture) {
            this.bucketScale = bucketScale;
            this.snap = snap;
            this.fillTexture = fillTexture;
            this.strokeTexture = strokeTexture;
        }

        @Override
        public GlyphMetrics glyph(final int codePoint) {
            return new GlyphMetrics(0.3f, 9.7f, 1.0f, 8.0f, 10.0f, 0.1f, 0.2f, 0.05f, 0.06f, fillTexture);
        }

        @Override
        public GlyphMetrics strokedGlyph(final int codePoint, final float strokeWidthLogicalPx) {
            return new GlyphMetrics(-0.7f, 10.7f, 0.0f, 10.0f, 12.0f, 0.3f, 0.4f, 0.07f, 0.08f, strokeTexture);
        }

        @Override
        public Integer kerning(final int prevCodePoint, final int codePoint) {
            return null;
        }

        @Override
        public int nominalFontSize() {
            return 15;
        }

        @Override
        public int lineHeight() {
            return 18;
        }

        @Override
        public boolean usesAtlasTexture() {
            return true;
        }

        @Override
        public boolean synthesizesOutline() {
            return true;
        }

        @Override
        public float currentBucketScale() {
            return bucketScale;
        }

        @Override
        public boolean snapToDeviceGrid() {
            return snap;
        }
    }
}

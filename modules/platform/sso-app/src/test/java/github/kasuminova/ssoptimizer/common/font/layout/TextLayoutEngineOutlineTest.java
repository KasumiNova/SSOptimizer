package github.kasuminova.ssoptimizer.common.font.layout;

import github.kasuminova.ssoptimizer.common.font.gl.FontDraw.PackedText;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TextLayoutEngineOutlineTest {

    private static final GlyphMetrics GLYPH_A         = new GlyphMetrics(1, 12, 11, 10, 12, 0.10f, 0.10f, 0.05f, 0.06f, 7);
    private static final GlyphMetrics GLYPH_A_STROKED = new GlyphMetrics(0, 13, 10, 12, 14, 0.60f, 0.60f, 0.07f, 0.08f, 99);

    private record DecodedQuad(
            float x1, float y1, float u1, float v1,
            float x2, float y2, float u2, float v2,
            float x3, float y3, float u3, float v3,
            float x4, float y4, float u4, float v4,
            int color, int textureId
    ) {
    }

    private record DecodedLayout(
            int passCount,
            List<DecodedQuad> quads
    ) {
    }

    private static final class FakeOutlineGlyphs implements OutlineGlyphProvider {

        final Map<Integer, GlyphMetrics> stroked = new HashMap<>();

        final List<float[]> strokeRequests = new ArrayList<>();

        float   bucketScale   = 1f;
        boolean synthesize    = true;
        float   strokeWidthPx = 1.0f;
        float   alphaScale    = 1.0f;

        @Override
        public @Nullable GlyphMetrics glyph(final int codePoint) {
            return codePoint == 65 ? GLYPH_A : null;
        }

        @Override
        public @Nullable GlyphMetrics strokedGlyph(final int codePoint, final float strokeWidthLogicalPx) {
            strokeRequests.add(new float[] {codePoint, strokeWidthLogicalPx});
            return stroked.get(codePoint);
        }

        @Override
        public boolean usesAtlasTexture() {
            return true;
        }

        @Override
        public boolean synthesizesOutline() {
            return synthesize;
        }

        @Override
        public float currentBucketScale() {
            return bucketScale;
        }

        @Override
        public float borderStrokeWidthLogicalPx() {
            return strokeWidthPx;
        }

        @Override
        public float borderAlphaScale() {
            return alphaScale;
        }

        @Override
        public @Nullable Integer kerning(final int prevCodePoint, final int codePoint) {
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

    }

    private static FakeOutlineGlyphs font() {
        final FakeOutlineGlyphs font = new FakeOutlineGlyphs();
        font.stroked.put(65, GLYPH_A_STROKED);
        return font;
    }

    private static TextRenderState.Builder state(final String text) {
        return TextRenderState.builder(text).draw(100f, 200f).fontSize(15f);
    }

    private static DecodedLayout decode(final TextRenderState s, final GlyphProvider glyphs) {
        final CachedTextLayout layout = TextLayoutEngine.layoutCompact(s, glyphs);
        final OutlineGlyphProvider outline = glyphs instanceof OutlineGlyphProvider candidate
                && candidate.synthesizesOutline()
                        ? candidate
                        : null;
        final int shadowColor = TextLayoutEngine.resolveShadowOrBorderColor(
                outline, s.borderEnabled(), s.shadowEnabled(), s.outlineColorRgb(),
                s.borderAlpha(), s.shadowAlpha(), s.shadowCopies());
        final int strokeColor = TextLayoutEngine.resolveStrokeColor(
                outline, s.borderEnabled(), s.outlineColorRgb(), s.borderAlpha(), s.shadowCopies());
        final int fillColor = TextLayoutEngine.resolveFillColor(
                outline, s.textColorRgb(), s.textAlpha(), s.shadowCopies());
        final float offX = layout.resolveOffsetX(s.drawX());
        final float offY = layout.resolveOffsetY(s.drawY());

        final PackedText packed = layout.packed();
        final float[] g = packed.geometry();
        final int[] perQuad = packed.perQuadColors();
        final List<DecodedQuad> quads = new ArrayList<>(packed.quadCount());
        int start = 0;
        for (int r = 0; r < packed.runCount(); r++) {
            final int end = packed.runEndQuad(r);
            final int texId = packed.runTextureId(r);
            final byte role = packed.runColorRole(r);
            final int runColor = switch (role) {
                case PackedText.COLOR_ROLE_SHADOW -> shadowColor;
                case PackedText.COLOR_ROLE_STROKE -> strokeColor;
                default -> fillColor;
            };
            for (int q = start; q < end; q++) {
                final int color;
                if (role == PackedText.COLOR_ROLE_PER_QUAD) {
                    assertNotNull(perQuad);
                    color = perQuad[q];
                } else {
                    color = runColor;
                }
                final int b = q * PackedText.AXIS_ALIGNED_STRIDE;
                final float x0 = g[b] + offX;
                final float yTop = g[b + 1] + offY;
                final float x1 = g[b + 2] + offX;
                final float yBottom = g[b + 3] + offY;
                final float u0 = g[b + 4];
                final float v0 = g[b + 5];
                final float u1 = g[b + 6];
                final float v1 = g[b + 7];
                quads.add(new DecodedQuad(
                        x0, yTop, u0, v1,
                        x0, yBottom, u0, v0,
                        x1, yBottom, u1, v0,
                        x1, yTop, u1, v1,
                        color, texId));
            }
            start = end;
        }
        return new DecodedLayout(layout.passCount(), quads);
    }

    @Test
    void borderSynthesizesToSinglePassWithSilhouetteUnderFill() {
        final FakeOutlineGlyphs font = font();
        final DecodedLayout layout = decode(
                state("A").borderEnabled(true).outlineColor(0x00FF00).borderAlpha(1f).build(), font);

        assertEquals(1, layout.passCount());
        final List<DecodedQuad> quads = layout.quads();
        assertEquals(2, quads.size());

        final DecodedQuad silhouette = quads.get(0);
        assertEquals(0xFF00FF00, silhouette.color());
        assertEquals(99, silhouette.textureId());
        assertEquals(0.60f, silhouette.u1(), 1e-6f);
        assertEquals(100f, silhouette.x1(), 1e-4f);
        assertEquals(190f, silhouette.y1(), 1e-4f);
        assertEquals(100f, silhouette.x2(), 1e-4f);
        assertEquals(176f, silhouette.y2(), 1e-4f);
        assertEquals(112f, silhouette.x3(), 1e-4f);
        assertEquals(112f, silhouette.x4(), 1e-4f);

        final DecodedQuad fill = quads.get(1);
        assertEquals(0xFFFFFFFF, fill.color());
        assertEquals(7, fill.textureId());
        assertEquals(101f, fill.x1(), 1e-4f);
        assertEquals(189f, fill.y1(), 1e-4f);

        assertEquals(1, font.strokeRequests.size());
        assertEquals(1.0f, font.strokeRequests.get(0)[1], 1e-6f);
    }

    @Test
    void legacyBitmapShadowCopiesDoNotSynthesizeForegroundStrokeOnTtf() {
        final FakeOutlineGlyphs font = font();
        final DecodedLayout layout = decode(state("A").outline(2, 0.25f).build(), font);

        assertEquals(1, layout.passCount());
        final List<DecodedQuad> quads = layout.quads();
        assertEquals(1, quads.size());
        assertEquals(7, quads.get(0).textureId());
        assertEquals(0xFFFFFFFF, quads.get(0).color());
        assertTrue(font.strokeRequests.isEmpty());
    }

    @Test
    void borderWithLegacyShadowCopiesKeepsConfiguredStrokeWidth() {
        final FakeOutlineGlyphs font = font();
        final DecodedLayout layout = decode(
                state("A").borderEnabled(true).outlineColor(0x00FF00).outline(3, 1.0f).build(), font);

        assertEquals(1, layout.passCount());
        final List<DecodedQuad> quads = layout.quads();
        assertEquals(2, quads.size());
        assertEquals(0xFF00FF00, quads.get(0).color());
        assertEquals(1.0f, font.strokeRequests.get(0)[1], 1e-6f);
    }

    @Test
    void shadowOffsetSnapsToScreenPixelsAndRecombinesSplitShadowAlpha() {
        final FakeOutlineGlyphs font = font();
        font.bucketScale = 1.5f;
        final float splitShadow = 1f - (float) Math.pow(1.0 - 0.5, 1.0 / 3.0);
        final DecodedLayout layout = decode(
                state("A").shadowEnabled(true).shadowOffset(1.3f, -0.7f)
                        .outlineColor(0x000000).shadowAlpha(splitShadow).outline(2, 0.125f).build(),
                font);

        assertEquals(2, layout.passCount());
        assertEquals(2, layout.quads().size());
        final DecodedQuad shadow = layout.quads().get(0);
        final DecodedQuad fill = layout.quads().get(1);
        assertEquals(2f / 1.5f, shadow.x1() - fill.x1(), 1e-4f);
        assertEquals(-1f / 1.5f, shadow.y1() - fill.y1(), 1e-4f);
        final int shadowAlpha = shadow.color() >>> 24;
        assertTrue(shadowAlpha >= 126 && shadowAlpha <= 129, "实际=" + shadowAlpha);
        assertTrue(font.strokeRequests.isEmpty());
    }

    @Test
    void shadowAndBorderStayMutuallyExclusive() {
        final FakeOutlineGlyphs font = font();
        final DecodedLayout layout = decode(
                state("A").borderEnabled(true).shadowEnabled(true).shadowOffset(2f, 2f).build(), font);

        assertEquals(1, layout.passCount());
    }

    @Test
    void bitmapStyleMultiPassWhenProviderDeclinesSynthesis() {
        final FakeOutlineGlyphs font = font();
        font.stroked.clear();
        font.synthesize = false;
        final DecodedLayout layout = decode(
                state("A").borderEnabled(true).outlineColor(0x00FF00).build(), font);

        assertEquals(5, layout.passCount());
    }

    @Test
    void strokedGlyphMissingSkipsSilhouetteButKeepsFill() {
        final FakeOutlineGlyphs font = font();
        font.stroked.clear();
        final List<DecodedQuad> quads = decode(
                state("A").borderEnabled(true).outlineColor(0x00FF00).build(), font).quads();

        assertEquals(1, quads.size());
        assertEquals(7, quads.get(0).textureId());
    }

    @Test
    void silhouetteQuadsGroupBeforeFillsAndQueriesAreDeduplicated() {
        final Map<Integer, GlyphMetrics> fills = Map.of(
                65, GLYPH_A,
                66, new GlyphMetrics(0, 11, 11, 9, 12, 0.20f, 0.20f, 0.05f, 0.06f, 8));
        final Map<Integer, GlyphMetrics> strokes = Map.of(
                65, GLYPH_A_STROKED,
                66, new GlyphMetrics(0, 13, 10, 12, 14, 0.70f, 0.70f, 0.07f, 0.08f, 100));
        final List<Integer> glyphQueries = new ArrayList<>();
        final List<Integer> strokedQueries = new ArrayList<>();
        final OutlineGlyphProvider font = new OutlineGlyphProvider() {

            @Override
            public @Nullable GlyphMetrics glyph(final int codePoint) {
                glyphQueries.add(codePoint);
                return fills.get(codePoint);
            }

            @Override
            public @Nullable GlyphMetrics strokedGlyph(final int codePoint, final float strokeWidthLogicalPx) {
                strokedQueries.add(codePoint);
                return strokes.get(codePoint);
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
                return 1f;
            }

            @Override
            public @Nullable Integer kerning(final int prevCodePoint, final int codePoint) {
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

        };

        final DecodedLayout layout = decode(
                state("ABA").borderEnabled(true).outlineColor(0x00FF00).borderAlpha(1f).build(), font);

        assertEquals(1, layout.passCount());
        final List<DecodedQuad> quads = layout.quads();
        assertEquals(6, quads.size());
        assertEquals(List.of(99, 100, 99, 7, 8, 7),
                quads.stream().map(DecodedQuad::textureId).toList());
        assertEquals(List.of(65, 66, 65), glyphQueries);
        assertEquals(List.of(65, 66, 65), strokedQueries);
    }

    @Test
    void splitAlphasAreRecombinedForSingleLayerStrokeSynthesis() {
        final FakeOutlineGlyphs font = font();
        final float splitText = 1f - (float) Math.pow(1.0 - 0.85, 1.0 / 4.0);
        final float splitBorder = splitText * splitText;
        final DecodedLayout layout = decode(
                state("A").textColor(0xFFFFFF, splitText)
                        .borderEnabled(true).outlineColor(0x000000).borderAlpha(splitBorder)
                        .outline(3, 0.125f).build(),
                font);

        assertEquals(1, layout.passCount());
        final List<DecodedQuad> quads = layout.quads();
        assertEquals(2, quads.size());

        final int silhouetteAlpha = quads.get(0).color() >>> 24;
        assertTrue(silhouetteAlpha >= 230 && silhouetteAlpha <= 236, "实际=" + silhouetteAlpha);
        assertEquals(0x000000, quads.get(0).color() & 0xFFFFFF);

        final int fillAlpha = quads.get(1).color() >>> 24;
        assertTrue(fillAlpha >= 213 && fillAlpha <= 219, "实际=" + fillAlpha);
    }

    @Test
    void splitFillAlphaRecombinesAcrossAllLayersWithoutForegroundSilhouette() {
        final FakeOutlineGlyphs font = font();
        final float splitText = 1f - (float) Math.pow(1.0 - 0.85, 1.0 / 3.0);
        final List<DecodedQuad> quads = decode(
                state("A").textColor(0xFFFFFF, splitText).outline(2, 0.25f).build(), font).quads();

        assertEquals(1, quads.size());
        final int fillAlpha = quads.get(0).color() >>> 24;
        assertTrue(fillAlpha >= 215 && fillAlpha <= 219, "实际=" + fillAlpha);
    }

    @Test
    void compactFontDoesNotTripleDrawOnDynamicTtf() {
        final FakeOutlineGlyphs font = font();
        final DecodedLayout layout = decode(
                state("A").compactFont(true).shadowEnabled(true).build(), font);

        assertEquals(2, layout.passCount());
    }

    @Test
    void zeroStrokeWidthOmitsBorderOutline() {
        final FakeOutlineGlyphs font = font();
        font.strokeWidthPx = 0.0f;
        final DecodedLayout layout = decode(
                state("A").borderEnabled(true).outlineColor(0x000000).borderAlpha(1f).build(), font);
        assertEquals(1, layout.passCount());
        assertEquals(1, layout.quads().size());
        assertTrue(font.strokeRequests.isEmpty());
    }

}

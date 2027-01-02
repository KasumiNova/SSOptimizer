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

class TextLayoutEngineTest {

    private static final GlyphMetrics GLYPH_A     = new GlyphMetrics(1, 12, 11, 10, 12, 0.10f, 0.10f, 0.05f, 0.06f, 0);
    private static final GlyphMetrics GLYPH_B     = new GlyphMetrics(0, 11, 11, 9, 12, 0.20f, 0.10f, 0.05f, 0.06f, 0);
    private static final GlyphMetrics GLYPH_Q     = new GlyphMetrics(0, 8, 10, 7, 11, 0.30f, 0.10f, 0.05f, 0.06f, 0);
    private static final GlyphMetrics GLYPH_UL    = new GlyphMetrics(0, 10, -2, 8, 2, 0.40f, 0.10f, 0.05f, 0.06f, 0);
    private static final GlyphMetrics GLYPH_BRACE = new GlyphMetrics(0, 4, 0, 0, 0, 0.50f, 0.10f, 0f, 0f, 0);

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

    private static final class FakeGlyphs implements GlyphProvider {

        final Map<Integer, GlyphMetrics> glyphs   = new HashMap<>();
        final Map<Long, Integer>         kernings = new HashMap<>();

        final boolean hasFallback;

        FakeGlyphs(final boolean hasFallback) {
            this.hasFallback = hasFallback;
            glyphs.put(65, GLYPH_A);
            glyphs.put(66, GLYPH_B);
            glyphs.put(95, GLYPH_UL);
            glyphs.put(123, GLYPH_BRACE);
            if (hasFallback) {
                glyphs.put(63, GLYPH_Q);
            }
        }

        FakeGlyphs kern(final int prev, final int cur, final int value) {
            kernings.put(((long) prev << 32) | cur, value);
            return this;
        }

        @Override
        public @Nullable GlyphMetrics glyph(final int codePoint) {
            return glyphs.get(codePoint);
        }

        @Override
        public @Nullable Integer kerning(final int prevCodePoint, final int codePoint) {
            return kernings.get(((long) prevCodePoint << 32) | codePoint);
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

    private static FakeGlyphs font() {
        return new FakeGlyphs(true).kern(65, 66, -2);
    }

    private static TextRenderState.Builder state(final String text) {
        return TextRenderState.builder(text).draw(100f, 200f).fontSize(15f);
    }

    static DecodedLayout decode(final TextRenderState s, final GlyphProvider glyphs) {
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
                if (packed.axisAligned()) {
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
                } else {
                    final int b = q * PackedText.SHEARED_STRIDE;
                    quads.add(new DecodedQuad(
                            g[b] + offX, g[b + 1] + offY, g[b + 2], g[b + 3],
                            g[b + 4] + offX, g[b + 5] + offY, g[b + 6], g[b + 7],
                            g[b + 8] + offX, g[b + 9] + offY, g[b + 10], g[b + 11],
                            g[b + 12] + offX, g[b + 13] + offY, g[b + 14], g[b + 15],
                            color, texId));
                }
            }
            start = end;
        }
        return new DecodedLayout(layout.passCount(), quads);
    }

    @Test
    void basicLayoutMatchesVanillaGeometry() {
        final DecodedLayout layout = decode(state("AB").build(), font());
        assertEquals(1, layout.passCount());
        final List<DecodedQuad> quads = layout.quads();
        assertEquals(2, quads.size());

        final DecodedQuad a = quads.get(0);
        assertEquals(101f, a.x1());
        assertEquals(189f, a.y1());
        assertEquals(101f, a.x2());
        assertEquals(177f, a.y2());
        assertEquals(111f, a.x3());
        assertEquals(177f, a.y3());
        assertEquals(111f, a.x4());
        assertEquals(189f, a.y4());
        assertEquals(0.10f, a.u1());
        assertEquals(0.16f, a.v1(), 1e-6f);
        assertEquals(0xFFFFFFFF, a.color());

        final DecodedQuad b = quads.get(1);
        assertEquals(111f, b.x1());
        assertEquals(120f, b.x3());
        assertEquals(189f, b.y1());
    }

    @Test
    void newlineQuirkFixedTenPixelsAtSize18And15() {
        DecodedLayout layout = decode(state("A\n\nB").fontSize(18f).build(), font());
        DecodedQuad b = layout.quads().get(1);
        final float scale = 18f / 15f;
        final float lineY = -scale * 18f - 10f;
        assertEquals(200f - scale * 11f + lineY, b.y1(), 1e-4f);

        layout = decode(state("A\n\nB").fontSize(15f).build(), font());
        b = layout.quads().get(1);
        assertEquals(200f - 11f - 18f - 10f, b.y1(), 1e-4f);

        layout = decode(state("A\n\nB").fontSize(16f).build(), font());
        b = layout.quads().get(1);
        final float s16 = 16f / 15f;
        assertEquals(200f - s16 * 11f - 2f * s16 * 18f, b.y1(), 1e-4f);
    }

    @Test
    void missingGlyphFallsBackToQuestionMark() {
        final List<DecodedQuad> quads = decode(state("AC").build(), font()).quads();
        assertEquals(2, quads.size());
        final DecodedQuad c = quads.get(1);
        assertEquals(0.30f, c.u1());
        assertEquals(113f, c.x1());
    }

    @Test
    void missingGlyphWithoutFallbackIsSkippedAndKeepsPrevChar() {
        final FakeGlyphs noFallback = new FakeGlyphs(false).kern(65, 65, -3);
        final List<DecodedQuad> quads = decode(state("ACA").build(), noFallback).quads();
        assertEquals(2, quads.size());
        assertEquals(111f, quads.get(1).x1());
    }

    @Test
    void selectionStartAndEndSwitchColors() {
        final int highlight = TextLayoutEngine.packColor(0xFF0000, 1f);
        List<DecodedQuad> quads = decode(
                state("AB").selection(0, 0).highlightColor(0xFF0000, 1f).build(), font()).quads();
        assertEquals(highlight, quads.get(0).color());
        assertEquals(0xFFFFFFFF, quads.get(1).color());

        quads = decode(
                state("AB").selection(0, 1).highlightColor(0xFF0000, 1f).build(), font()).quads();
        assertEquals(highlight, quads.get(0).color());
        assertEquals(highlight, quads.get(1).color());
    }

    @Test
    void wordColorsOverrideHighlightWithOwnAlpha() {
        final List<DecodedQuad> quads = decode(
                state("ABC")
                        .charSelection(new boolean[] {true, true, false}, new int[] {0, 0, 0})
                        .wordColors(new int[] {0x0000FF}, new float[] {0.5f})
                        .build(),
                font()).quads();
        final int wordColor = TextLayoutEngine.packColor(0x0000FF, 0.5f);
        assertEquals(0x7F0000FF, wordColor);
        assertEquals(wordColor, quads.get(0).color());
        assertEquals(wordColor, quads.get(1).color());
        assertEquals(0xFFFFFFFF, quads.get(2).color());
    }

    @Test
    void visibleForcesSelectionColoringOff() {
        final List<DecodedQuad> quads = decode(
                state("AB").selection(0, 1).highlightColor(0xFF0000, 1f).visible(true).build(), font()).quads();
        for (final DecodedQuad q : quads) {
            assertEquals(0xFFFFFFFF, q.color());
        }
    }

    @Test
    void borderEmitsFourOffsetPassesBeforeMain() {
        final DecodedLayout layout = decode(
                state("A").borderEnabled(true).outlineColor(0x00FF00).borderAlpha(1f).build(), font());
        assertEquals(5, layout.passCount());
        final List<DecodedQuad> quads = layout.quads();
        assertEquals(5, quads.size());
        final int borderColor = 0xFF00FF00;
        final float[][] offsets = {{1f, 0f}, {-1f, 0f}, {0f, 1f}, {0f, -1f}};
        for (int i = 0; i < 4; i++) {
            final DecodedQuad q = quads.get(i);
            assertEquals(101f + offsets[i][0], q.x1());
            assertEquals(189f + offsets[i][1], q.y1());
            assertEquals(borderColor, q.color());
        }
        assertEquals(0xFFFFFFFF, quads.get(4).color());
    }

    @Test
    void shadowPassUsesOffsetAndShadowAlpha() {
        final DecodedLayout layout = decode(
                state("A").shadowEnabled(true).shadowOffset(2f, -3f)
                        .outlineColor(0x000000).shadowAlpha(0.5f).build(),
                font());
        assertEquals(2, layout.passCount());
        final List<DecodedQuad> quads = layout.quads();
        assertEquals(2, quads.size());
        final DecodedQuad shadow = quads.get(0);
        assertEquals(103f, shadow.x1());
        assertEquals(186f, shadow.y1());
        assertEquals(0x7F000000, shadow.color());
        assertEquals(0xFFFFFFFF, quads.get(1).color());
    }

    @Test
    void borderPassesDoNotApplySelectionColors() {
        final DecodedLayout layout = decode(
                state("AB").borderEnabled(true).outlineColor(0x00FF00)
                        .selection(0, 1).highlightColor(0xFF0000, 1f).build(),
                font());
        assertEquals(5, layout.passCount());
        final List<DecodedQuad> quads = layout.quads();
        assertEquals(10, quads.size());
        for (int i = 0; i < 8; i++) {
            assertEquals(0xFF00FF00, quads.get(i).color());
        }
    }

    @Test
    void outlineCopiesExpandWithAspectCorrection() {
        final List<DecodedQuad> quads = decode(state("A").outline(2, 0.25f).build(), font()).quads();
        assertEquals(3, quads.size());

        final float ex1 = 0.25f * 10f / 12f;
        final DecodedQuad copy1 = quads.get(0);
        assertEquals(100f + 1f - ex1, copy1.x1(), 1e-4f);
        assertEquals(200f - 11f - 0.25f, copy1.y1(), 1e-4f);
        assertEquals(100f + 1f - ex1, copy1.x2(), 1e-4f);
        assertEquals(200f - 12f - 11f + 2f * 0.25f, copy1.y2(), 1e-4f);
        assertEquals(100f + 1f + 10f + 2f * ex1, copy1.x3(), 1e-4f);
        assertEquals(copy1.u1(), quads.get(2).u1());
        assertEquals(copy1.v2(), quads.get(2).v2());

        final float ex2 = 0.5f * 10f / 12f;
        final DecodedQuad copy2 = quads.get(1);
        assertEquals(100f + 1f - ex2, copy2.x1(), 1e-4f);
        assertEquals(200f - 11f - 0.5f, copy2.y1(), 1e-4f);
    }

    @Test
    void compactFontRepeatsEveryPassThreeTimes() {
        final DecodedLayout layout = decode(state("A").compactFont(true).build(), font());
        assertEquals(3, layout.passCount());
        assertEquals(3, layout.quads().size());
        final DecodedQuad first = layout.quads().get(0);
        for (final DecodedQuad quad : layout.quads()) {
            assertEquals(first, quad);
        }
    }

    @Test
    void underlineUsesUnderscoreGlyphStretchedToCurrentGlyphWidth() {
        final List<DecodedQuad> quads = decode(
                state("AB").underlineEnabled(true).selection(0, 0).build(), font()).quads();
        assertEquals(3, quads.size());
        final DecodedQuad ul = quads.get(1);
        assertEquals(101f, ul.x1());
        assertEquals(200f + (-2f - (-2f)), ul.y1(), 1e-4f);
        assertEquals(200f + (-2f - 2f - (-2f)), ul.y2(), 1e-4f);
        assertEquals(111f, ul.x3());
        assertEquals(0.40f, ul.u1());
    }

    @Test
    void shearOffsetsXByLocalY() {
        final DecodedQuad a = decode(state("A").shear(0.5f).build(), font()).quads().get(0);
        assertEquals(100f + 1f + 0.5f * -11f, a.x1(), 1e-4f);
        assertEquals(189f, a.y1());
        assertEquals(100f + 1f + 0.5f * -23f, a.x2(), 1e-4f);
        assertEquals(177f, a.y2());
    }

    @Test
    void bracePlaceholderAdvancesLikeSpaceWithoutQuad() {
        final List<DecodedQuad> quads = decode(state("A{B").build(), font()).quads();
        assertEquals(2, quads.size());
        assertEquals(117f, quads.get(1).x1());
    }

}

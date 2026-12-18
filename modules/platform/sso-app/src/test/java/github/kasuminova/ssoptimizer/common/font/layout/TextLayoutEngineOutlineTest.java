package github.kasuminova.ssoptimizer.common.font.layout;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TextLayoutEngineOutlineTest {

    private static final GlyphMetrics GLYPH_A = new GlyphMetrics(1, 12, 11, 10, 12, 0.10f, 0.10f, 0.05f, 0.06f, 7);
    private static final GlyphMetrics GLYPH_A_STROKED =
            new GlyphMetrics(0, 13, 10, 12, 14, 0.60f, 0.60f, 0.07f, 0.08f, 99);

    private static final class FakeOutlineGlyphs implements OutlineGlyphProvider {
        final Map<Integer, GlyphMetrics> stroked = new HashMap<>();
        final List<float[]> strokeRequests = new ArrayList<>();
        float bucketScale = 1f;
        boolean synthesize = true;
        BorderStyle style = BorderStyle.STROKE;
        float strokeWidthPx = 1.0f;
        float alphaScale = 1.0f;

        @Override
        public GlyphMetrics glyph(final int codePoint) {
            return codePoint == 65 ? GLYPH_A : null;
        }

        @Override
        public GlyphMetrics strokedGlyph(final int codePoint, final float strokeWidthLogicalPx) {
            strokeRequests.add(new float[]{codePoint, strokeWidthLogicalPx});
            return stroked.get(codePoint);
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
        public BorderStyle borderStyle() {
            return style;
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
    }

    private static FakeOutlineGlyphs font() {
        final FakeOutlineGlyphs font = new FakeOutlineGlyphs();
        font.stroked.put(65, GLYPH_A_STROKED);
        return font;
    }

    private static TextRenderState.Builder state(final String text) {
        return TextRenderState.builder(text).draw(100f, 200f).fontSize(15f);
    }

    @Test
    void borderSynthesizesToSinglePassWithSilhouetteUnderFill() {
        final FakeOutlineGlyphs font = font();
        final List<TextPass> passes = TextLayoutEngine.layout(
                state("A").borderEnabled(true).outlineColor(0x00FF00).borderAlpha(1f).build(), font);

        assertEquals(1, passes.size(), "描边合成：边框不再产 4 向偏移 pass");
        final List<GlyphQuad> quads = passes.get(0).quads();
        assertEquals(2, quads.size(), "每字形 2 quad：剪影垫底 + 填充盖顶");

        final GlyphQuad silhouette = quads.get(0);
        assertEquals(0xFF00FF00, silhouette.color(), "剪影用描边色×borderAlpha");
        assertEquals(99, silhouette.textureId(), "剪影采样描边图集槽位");
        assertEquals(0.60f, silhouette.u1(), 1e-6f);
        assertEquals(100f, silhouette.x1(), 1e-4f);
        assertEquals(190f, silhouette.y1(), 1e-4f);
        assertEquals(100f, silhouette.x2(), 1e-4f);
        assertEquals(176f, silhouette.y2(), 1e-4f);
        assertEquals(112f, silhouette.x3(), 1e-4f);
        assertEquals(112f, silhouette.x4(), 1e-4f);

        final GlyphQuad fill = quads.get(1);
        assertEquals(0xFFFFFFFF, fill.color());
        assertEquals(7, fill.textureId(), "填充 quad 携带填充槽位纹理 id");
        assertEquals(101f, fill.x1(), 1e-4f);
        assertEquals(189f, fill.y1(), 1e-4f);

        assertEquals(1, font.strokeRequests.size());
        assertEquals(1.0f, font.strokeRequests.get(0)[1], 1e-6f, "边框剪影宽度恒 1px 逻辑宽");
    }

    @Test
    void legacyBitmapShadowCopiesDoNotSynthesizeForegroundStrokeOnTtf() {
        final FakeOutlineGlyphs font = font();
        final List<TextPass> passes = TextLayoutEngine.layout(
                state("A").outline(2, 0.25f).build(), font);

        assertEquals(1, passes.size());
        final List<GlyphQuad> quads = passes.get(0).quads();
        assertEquals(1, quads.size(), "动态 TTF 不把原版位图 shadowCopies 合成同色外扩描边");
        assertEquals(7, quads.get(0).textureId());
        assertEquals(0xFFFFFFFF, quads.get(0).color());
        assertTrue(font.strokeRequests.isEmpty(), "无显式边框时不请求描边剪影");
    }

    @Test
    void borderWithLegacyShadowCopiesKeepsConfiguredStrokeWidth() {
        final FakeOutlineGlyphs font = font();
        final List<TextPass> passes = TextLayoutEngine.layout(
                state("A").borderEnabled(true).outlineColor(0x00FF00).outline(3, 1.0f).build(), font);

        assertEquals(1, passes.size());
        final List<GlyphQuad> quads = passes.get(0).quads();
        assertEquals(2, quads.size());
        assertEquals(0xFF00FF00, quads.get(0).color(), "边框剪影使用描边色");
        assertEquals(1.0f, font.strokeRequests.get(0)[1], 1e-6f, "边框宽度仅遵循配置值，不被 shadowCopies 放大");
    }

    @Test
    void shadowOffsetSnapsToScreenPixelsAndRecombinesSplitShadowAlpha() {
        final FakeOutlineGlyphs font = font();
        font.bucketScale = 1.5f;
        final float splitShadow = 1f - (float) Math.pow(1.0 - 0.5, 1.0 / 3.0);
        final List<TextPass> passes = TextLayoutEngine.layout(
                state("A").shadowEnabled(true).shadowOffset(1.3f, -0.7f)
                        .outlineColor(0x000000).shadowAlpha(splitShadow).outline(2, 0.125f).build(), font);

        assertEquals(2, passes.size(), "阴影偏移黑副本维持独立 pass");
        assertEquals(1, passes.get(0).quads().size(), "动态 TTF 阴影不展开旧位图 shadowCopies 副本");
        final GlyphQuad shadow = passes.get(0).quads().get(0);
        final GlyphQuad fill = passes.get(1).quads().get(0);
        assertEquals(2f / 1.5f, shadow.x1() - fill.x1(), 1e-4f, "阴影与正文保持量化后的设备像素偏移");
        assertEquals(-1f / 1.5f, shadow.y1() - fill.y1(), 1e-4f);
        final int shadowAlpha = shadow.color() >>> 24;
        assertTrue(shadowAlpha >= 126 && shadowAlpha <= 129,
                "阴影预拆透明度应重聚合回 0.5（≈127），实际=" + shadowAlpha);
        assertTrue(font.strokeRequests.isEmpty(), "纯阴影不请求描边剪影");
    }

    @Test
    void shadowAndBorderStayMutuallyExclusive() {
        final FakeOutlineGlyphs font = font();
        final List<TextPass> passes = TextLayoutEngine.layout(
                state("A").borderEnabled(true).shadowEnabled(true).shadowOffset(2f, 2f).build(), font);

        assertEquals(1, passes.size(), "原版 border 与 shadow 互斥（else-if），合成路径保持");
    }

    @Test
    void bitmapStyleMultiPassWhenProviderDeclinesSynthesis() {
        final FakeOutlineGlyphs font = font();
        font.stroked.clear();
        font.synthesize = false;
        final List<TextPass> passes = TextLayoutEngine.layout(
                state("A").borderEnabled(true).outlineColor(0x00FF00).build(), font);

        assertEquals(5, passes.size(), "synthesizesOutline=false 回退原版 4 pass 边框 + 主 pass");
    }

    @Test
    void strokedGlyphMissingSkipsSilhouetteButKeepsFill() {
        final FakeOutlineGlyphs font = font();
        font.stroked.clear();
        final List<TextPass> passes = TextLayoutEngine.layout(
                state("A").borderEnabled(true).outlineColor(0x00FF00).build(), font);

        final List<GlyphQuad> quads = passes.get(0).quads();
        assertEquals(1, quads.size(), "剪影栅格化失败时只发填充 quad（缺失语义同 '?' 回退的宽松形态）");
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
            public GlyphMetrics glyph(final int codePoint) {
                glyphQueries.add(codePoint);
                return fills.get(codePoint);
            }

            @Override
            public GlyphMetrics strokedGlyph(final int codePoint, final float strokeWidthLogicalPx) {
                strokedQueries.add(codePoint);
                return strokes.get(codePoint);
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
        };

        final List<TextPass> passes = TextLayoutEngine.layout(
                state("ABA").borderEnabled(true).outlineColor(0x00FF00).borderAlpha(1f).build(), font);

        assertEquals(1, passes.size());
        final List<GlyphQuad> quads = passes.get(0).quads();
        assertEquals(6, quads.size(), "3 字形 × (剪影 + 填充)");
        assertEquals(List.of(99, 100, 99, 7, 8, 7),
                quads.stream().map(GlyphQuad::textureId).toList(),
                "剪影组（描边纹理 99/100）集中在 pass 头部、填充组（7/8）随后——"
                        + "发射层按 textureId 切段时不再逐字形交错（2N 段 → 2 组）");
        assertEquals(List.of(65, 66), glyphQueries, "逐码点缓存：同码点同 render 只穿透查询一次");
        assertEquals(List.of(65, 66), strokedQueries, "描边查询同样按码点去重");
    }

    @Test
    void splitAlphasAreRecombinedForSingleLayerStrokeSynthesis() {
        final FakeOutlineGlyphs font = font();
        final float splitText = 1f - (float) Math.pow(1.0 - 0.85, 1.0 / 4.0);
        final float splitBorder = splitText * splitText;
        final List<TextPass> passes = TextLayoutEngine.layout(
                state("A").textColor(0xFFFFFF, splitText)
                        .borderEnabled(true).outlineColor(0x000000).borderAlpha(splitBorder)
                        .outline(3, 0.125f).build(), font);

        assertEquals(1, passes.size());
        final List<GlyphQuad> quads = passes.get(0).quads();
        assertEquals(2, quads.size());

        final int silhouetteAlpha = quads.get(0).color() >>> 24;
        assertTrue(silhouetteAlpha >= 230 && silhouetteAlpha <= 236,
                "边框剪影 alpha 需按 16 层重聚合（≈233），实际=" + silhouetteAlpha);
        assertEquals(0x000000, quads.get(0).color() & 0xFFFFFF, "剪影仍是描边黑色");

        final int fillAlpha = quads.get(1).color() >>> 24;
        assertTrue(fillAlpha >= 213 && fillAlpha <= 219,
                "填充 alpha 需重聚合回 0.85（≈216），预分解值仅 96（实机半透明症状），实际=" + fillAlpha);
    }

    @Test
    void splitFillAlphaRecombinesAcrossAllLayersWithoutForegroundSilhouette() {
        final FakeOutlineGlyphs font = font();
        final float splitText = 1f - (float) Math.pow(1.0 - 0.85, 1.0 / 3.0);
        final List<TextPass> passes = TextLayoutEngine.layout(
                state("A").textColor(0xFFFFFF, splitText).outline(2, 0.25f).build(), font);

        final List<GlyphQuad> quads = passes.get(0).quads();
        assertEquals(1, quads.size(), "不合成同色外扩剪影，仅输出单层填充");
        final int fillAlpha = quads.get(0).color() >>> 24;
        assertTrue(fillAlpha >= 215 && fillAlpha <= 219,
                "填充按 copies+1=3 层重聚合回 0.85（≈217），实际=" + fillAlpha);
    }

    @Test
    void compactFontDoesNotTripleDrawOnDynamicTtf() {
        final FakeOutlineGlyphs font = font();
        final List<TextPass> passes = TextLayoutEngine.layout(
                state("A").compactFont(true).shadowEnabled(true).build(), font);

        assertEquals(2, passes.size(), "动态 TTF 下 compactFont 不重复 3 遍（仅阴影 + 正文共 2 pass）");
    }

    @Test
    void autoBorderStyleSwitchesToDropShadowAt1xAndStrokeAtHiDpi() {
        final FakeOutlineGlyphs lowScale = font();
        lowScale.style = OutlineGlyphProvider.BorderStyle.AUTO;
        lowScale.bucketScale = 1.0f;
        lowScale.alphaScale = 0.65f;
        lowScale.strokeWidthPx = 0.6f;

        final List<TextPass> lowPasses = TextLayoutEngine.layout(
                state("A").borderEnabled(true).outlineColor(0x000000).borderAlpha(1f).build(), lowScale);
        assertEquals(2, lowPasses.size(), "1x 下 auto 边框转为单向投影 + 填充两遍");
        assertTrue(lowScale.strokeRequests.isEmpty(), "1x 下 auto 边框不请求轮廓描边");
        final GlyphQuad dropShadow = lowPasses.get(0).quads().get(0);
        assertEquals(102f, dropShadow.x1(), 1e-4f);
        assertEquals(188f, dropShadow.y1(), 1e-4f);

        final FakeOutlineGlyphs hiScale = font();
        hiScale.style = OutlineGlyphProvider.BorderStyle.AUTO;
        hiScale.bucketScale = 1.5f;
        hiScale.alphaScale = 0.65f;
        hiScale.strokeWidthPx = 0.6f;

        final List<TextPass> hiPasses = TextLayoutEngine.layout(
                state("A").borderEnabled(true).outlineColor(0x000000).borderAlpha(1f).build(), hiScale);
        assertEquals(1, hiPasses.size(), "1.5x 下 auto 边框保持轮廓描边合成");
        assertEquals(1, hiScale.strokeRequests.size());
        assertEquals(0.6f, hiScale.strokeRequests.get(0)[1], 1e-6f);
    }

    @Test
    void offBorderStyleOmitsBorderOutline() {
        final FakeOutlineGlyphs font = font();
        font.style = OutlineGlyphProvider.BorderStyle.OFF;
        final List<TextPass> passes = TextLayoutEngine.layout(
                state("A").borderEnabled(true).outlineColor(0x000000).borderAlpha(1f).build(), font);
        assertEquals(1, passes.size());
        assertEquals(1, passes.get(0).quads().size());
        assertTrue(font.strokeRequests.isEmpty());
    }
}

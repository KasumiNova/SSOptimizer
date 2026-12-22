package github.kasuminova.ssoptimizer.common.font.layout;

import github.kasuminova.ssoptimizer.bridge.draw.FontDraw.PackedText;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class TextLayoutEngine {

    private static final int FALLBACK_GLYPH = 63;
    private static final int UNDERLINE_GLYPH = 95;

    private TextLayoutEngine() {
    }

    public static List<TextPass> layout(final TextRenderState s, final GlyphProvider glyphs) {
        final GlyphProvider sized = glyphs.forScale(s.fontSize() / glyphs.nominalFontSize());
        final float scale = s.fontSize() / sized.nominalFontSize();
        final int iterations = s.compactFont() ? 3 : 1;
        final OutlineGlyphProvider outline = sized instanceof OutlineGlyphProvider candidate
                && candidate.synthesizesOutline()
                ? candidate : null;

        final List<TextPass> passes = new ArrayList<>();
        if (outline != null) {
            // 动态 TTF 已按物理缩放倍率栅格化，无需原版位图的 isCompactFont 三遍叠画补偿。
            layoutWithStrokeSynthesis(passes, s, sized, outline, scale);
            return passes;
        }
        if (s.borderEnabled()) {
            final int borderColor = packColor(s.outlineColorRgb(), s.borderAlpha());
            buildPass(passes, s, sized, scale, 1f, 0f, borderColor, false, iterations, null, 0f, null, false);
            buildPass(passes, s, sized, scale, -1f, 0f, borderColor, false, iterations, null, 0f, null, false);
            buildPass(passes, s, sized, scale, 0f, 1f, borderColor, false, iterations, null, 0f, null, false);
            buildPass(passes, s, sized, scale, 0f, -1f, borderColor, false, iterations, null, 0f, null, false);
        } else if (s.shadowEnabled()) {
            buildPass(passes, s, sized, scale, s.shadowOffsetX(), s.shadowOffsetY(),
                    packColor(s.outlineColorRgb(), s.shadowAlpha()), false, iterations, null, 0f, null, false);
        }
        buildPass(passes, s, sized, scale, 0f, 0f,
                packColor(s.textColorRgb(), s.textAlpha()), true, iterations, null, 0f, null, false);
        return passes;
    }

    /**
     * 为无选区、无逐词变色的文本生成相对坐标紧凑布局，供渲染器跨帧缓存。
     * 运行时颜色通过 {@link #resolveShadowOrBorderColor}、{@link #resolveStrokeColor}、
     * {@link #resolveFillColor} 与绘制偏移一并传入提交接口。
     */
    public static CachedTextLayout layoutSimple(
            final String text,
            final float fontSize,
            final boolean borderEnabled,
            final boolean shadowEnabled,
            final float shadowOffsetX,
            final float shadowOffsetY,
            final int shadowCopies,
            final float shadowScale,
            final boolean compactFont,
            final float shear,
            final GlyphProvider glyphs) {
        if (text == null || text.isEmpty()) {
            return CachedTextLayout.EMPTY;
        }
        final GlyphProvider sized = glyphs.forScale(fontSize / glyphs.nominalFontSize());
        final float scale = fontSize / sized.nominalFontSize();
        final OutlineGlyphProvider outline = sized instanceof OutlineGlyphProvider candidate
                && candidate.synthesizesOutline()
                ? candidate : null;
        final boolean axisAligned = shear == 0f;
        final float snapGrid = outline != null && outline.snapToDeviceGrid() && axisAligned
                ? Math.max(0.5f, outline.currentBucketScale())
                : 0f;
        final boolean atlas = sized.usesAtlasTexture();
        final CompactQuadBuffer out = new CompactQuadBuffer(
                axisAligned, false, atlas, Math.max(16, text.length() * (borderEnabled || shadowEnabled ? 2 : 1)));

        int passCount = 0;
        if (outline != null) {
            final float bucketScale = Math.max(0.5f, outline.currentBucketScale());
            final float alphaScale = clampUnit(outline.borderAlphaScale());
            final float configuredStrokeWidth = Math.max(0f, outline.borderStrokeWidthLogicalPx());
            if (!borderEnabled && shadowEnabled) {
                final float snapX = Math.round(shadowOffsetX * bucketScale) / bucketScale;
                final float snapY = Math.round(shadowOffsetY * bucketScale) / bucketScale;
                buildCompactPass(out, null, text, fontSize, shadowCopies, shadowScale, shear,
                        sized, outline, scale, snapX, snapY, snapGrid,
                        PackedText.COLOR_ROLE_SHADOW, 0, false, false, 0f, false);
                passCount++;
            }
            final float strokeWidth = borderEnabled && configuredStrokeWidth > 0f && alphaScale > 0f
                    ? configuredStrokeWidth : 0f;
            buildCompactPass(out, null, text, fontSize, shadowCopies, shadowScale, shear,
                    sized, outline, scale, 0f, 0f, snapGrid,
                    PackedText.COLOR_ROLE_FILL, 0, false, false, strokeWidth, true);
            passCount++;
        } else {
            final int iterations = compactFont ? 3 : 1;
            if (borderEnabled) {
                for (int iter = 0; iter < iterations; iter++) {
                    buildCompactPass(out, null, text, fontSize, shadowCopies, shadowScale, shear,
                            sized, null, scale, 1f, 0f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, false, 0f, false);
                    buildCompactPass(out, null, text, fontSize, shadowCopies, shadowScale, shear,
                            sized, null, scale, -1f, 0f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, false, 0f, false);
                    buildCompactPass(out, null, text, fontSize, shadowCopies, shadowScale, shear,
                            sized, null, scale, 0f, 1f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, false, 0f, false);
                    buildCompactPass(out, null, text, fontSize, shadowCopies, shadowScale, shear,
                            sized, null, scale, 0f, -1f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, false, 0f, false);
                    passCount += 4;
                }
            } else if (shadowEnabled) {
                for (int iter = 0; iter < iterations; iter++) {
                    buildCompactPass(out, null, text, fontSize, shadowCopies, shadowScale, shear,
                            sized, null, scale, shadowOffsetX, shadowOffsetY, 0f,
                            PackedText.COLOR_ROLE_SHADOW, 0, false, false, 0f, false);
                    passCount++;
                }
            }
            for (int iter = 0; iter < iterations; iter++) {
                buildCompactPass(out, null, text, fontSize, shadowCopies, shadowScale, shear,
                        sized, null, scale, 0f, 0f, 0f, PackedText.COLOR_ROLE_FILL, 0, false, false, 0f, false);
                passCount++;
            }
        }
        return out.finish(snapGrid, passCount);
    }

    /** 为包含选区高亮、下划线或多色词的文本生成相对坐标紧凑布局。 */
    public static CachedTextLayout layoutCompact(final TextRenderState s, final GlyphProvider glyphs) {
        final String text = s.text();
        if (text == null || text.isEmpty()) {
            return CachedTextLayout.EMPTY;
        }
        final boolean hasSelectionOrWordColors = s.selectionStart() >= 0
                || s.selectionEnd() >= 0
                || s.charSelectionFlags() != null
                || s.wordColorsRgb() != null;
        if (!hasSelectionOrWordColors) {
            return layoutSimple(text, s.fontSize(), s.borderEnabled(), s.shadowEnabled(),
                    s.shadowOffsetX(), s.shadowOffsetY(), s.shadowCopies(), s.shadowScale(),
                    s.compactFont(), s.shear(), glyphs);
        }

        final GlyphProvider sized = glyphs.forScale(s.fontSize() / glyphs.nominalFontSize());
        final float scale = s.fontSize() / sized.nominalFontSize();
        final OutlineGlyphProvider outline = sized instanceof OutlineGlyphProvider candidate
                && candidate.synthesizesOutline()
                ? candidate : null;
        final boolean axisAligned = s.shear() == 0f;
        final float snapGrid = outline != null && outline.snapToDeviceGrid() && axisAligned
                ? Math.max(0.5f, outline.currentBucketScale())
                : 0f;
        final boolean atlas = sized.usesAtlasTexture();
        final int rawTextColor = packColor(s.textColorRgb(), s.textAlpha());
        final CompactQuadBuffer out = new CompactQuadBuffer(
                axisAligned, true, atlas, Math.max(16, text.length() * (s.borderEnabled() || s.shadowEnabled() ? 2 : 1)));

        int passCount = 0;
        if (outline != null) {
            final float bucketScale = Math.max(0.5f, outline.currentBucketScale());
            final float alphaScale = clampUnit(outline.borderAlphaScale());
            final float configuredStrokeWidth = Math.max(0f, outline.borderStrokeWidthLogicalPx());
            if (!s.borderEnabled() && s.shadowEnabled()) {
                final float snapX = Math.round(s.shadowOffsetX() * bucketScale) / bucketScale;
                final float snapY = Math.round(s.shadowOffsetY() * bucketScale) / bucketScale;
                buildCompactPass(out, s, text, s.fontSize(), s.shadowCopies(), s.shadowScale(), s.shear(),
                        sized, outline, scale, snapX, snapY, snapGrid,
                        PackedText.COLOR_ROLE_SHADOW, 0, false, false, 0f, false);
                passCount++;
            }
            final float strokeWidth = s.borderEnabled() && configuredStrokeWidth > 0f && alphaScale > 0f
                    ? configuredStrokeWidth : 0f;
            buildCompactPass(out, s, text, s.fontSize(), s.shadowCopies(), s.shadowScale(), s.shear(),
                    sized, outline, scale, 0f, 0f, snapGrid,
                    PackedText.COLOR_ROLE_PER_QUAD, rawTextColor, !s.visible(), s.underlineEnabled(), strokeWidth, true);
            passCount++;
        } else {
            final int iterations = s.compactFont() ? 3 : 1;
            if (s.borderEnabled()) {
                for (int iter = 0; iter < iterations; iter++) {
                    buildCompactPass(out, s, text, s.fontSize(), s.shadowCopies(), s.shadowScale(), s.shear(),
                            sized, null, scale, 1f, 0f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, s.underlineEnabled(), 0f, false);
                    buildCompactPass(out, s, text, s.fontSize(), s.shadowCopies(), s.shadowScale(), s.shear(),
                            sized, null, scale, -1f, 0f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, s.underlineEnabled(), 0f, false);
                    buildCompactPass(out, s, text, s.fontSize(), s.shadowCopies(), s.shadowScale(), s.shear(),
                            sized, null, scale, 0f, 1f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, s.underlineEnabled(), 0f, false);
                    buildCompactPass(out, s, text, s.fontSize(), s.shadowCopies(), s.shadowScale(), s.shear(),
                            sized, null, scale, 0f, -1f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, s.underlineEnabled(), 0f, false);
                    passCount += 4;
                }
            } else if (s.shadowEnabled()) {
                for (int iter = 0; iter < iterations; iter++) {
                    buildCompactPass(out, s, text, s.fontSize(), s.shadowCopies(), s.shadowScale(), s.shear(),
                            sized, null, scale, s.shadowOffsetX(), s.shadowOffsetY(), 0f,
                            PackedText.COLOR_ROLE_SHADOW, 0, false, s.underlineEnabled(), 0f, false);
                    passCount++;
                }
            }
            for (int iter = 0; iter < iterations; iter++) {
                buildCompactPass(out, s, text, s.fontSize(), s.shadowCopies(), s.shadowScale(), s.shear(),
                        sized, null, scale, 0f, 0f, 0f,
                        PackedText.COLOR_ROLE_PER_QUAD, rawTextColor, !s.visible(), s.underlineEnabled(), 0f, false);
                passCount++;
            }
        }
        return out.finish(snapGrid, passCount);
    }

    public static int resolveShadowOrBorderColor(final OutlineGlyphProvider outline,
                                                 final boolean borderEnabled,
                                                 final boolean shadowEnabled,
                                                 final int outlineColorRgb,
                                                 final float borderAlpha,
                                                 final float shadowAlpha,
                                                 final int shadowCopies) {
        if (outline != null) {
            if (!borderEnabled && shadowEnabled) {
                return packColor(outlineColorRgb, clampUnit(recombineLayers(shadowAlpha, shadowCopies + 1)));
            }
            return 0;
        }
        if (borderEnabled) {
            return packColor(outlineColorRgb, borderAlpha);
        }
        if (shadowEnabled) {
            return packColor(outlineColorRgb, shadowAlpha);
        }
        return 0;
    }

    public static int resolveStrokeColor(final OutlineGlyphProvider outline,
                                         final boolean borderEnabled,
                                         final int outlineColorRgb,
                                         final float borderAlpha,
                                         final int shadowCopies) {
        if (outline == null || !borderEnabled) {
            return 0;
        }
        final float alphaScale = clampUnit(outline.borderAlphaScale());
        if (alphaScale <= 0f || outline.borderStrokeWidthLogicalPx() <= 0f) {
            return 0;
        }
        return packColor(outlineColorRgb,
                clampUnit(recombineLayers(borderAlpha, 4 * (shadowCopies + 1)) * alphaScale));
    }

    public static int resolveFillColor(final OutlineGlyphProvider outline,
                                       final int textColorRgb,
                                       final float textAlpha,
                                       final int shadowCopies) {
        final int raw = packColor(textColorRgb, textAlpha);
        if (outline != null && shadowCopies > 0) {
            return recombineSplitAlpha(raw, shadowCopies + 1);
        }
        return raw;
    }

    private static void buildCompactPass(
            final CompactQuadBuffer out,
            final TextRenderState selectionState,
            final String text,
            final float fontSize,
            final int shadowCopies,
            final float shadowScale,
            final float shear,
            final GlyphProvider g,
            final OutlineGlyphProvider outline,
            final float scale,
            final float offX,
            final float offY,
            final float snapGrid,
            final byte fillRole,
            final int baseRawColor,
            final boolean coloring,
            final boolean underlineEnabled,
            final float strokeWidth,
            final boolean recombineFillAlpha) {
        final boolean hasStroke = outline != null && strokeWidth > 0f;
        final CompactQuadBuffer fillTarget = hasStroke
                ? new CompactQuadBuffer(out.axisAligned, fillRole == PackedText.COLOR_ROLE_PER_QUAD,
                        out.usesAtlas, Math.max(16, text.length()))
                : out;

        float penX = 0f;
        float lineY = 0f;
        int prev = -1;
        int currentColor = baseRawColor;

        for (int next = 0, len = text.length(); next < len; ) {
            final int i = next;
            final int c = text.codePointAt(i);
            next += Character.charCount(c);
            if (c == '\n') {
                if (penX == 0f && (fontSize == 18f || fontSize == 15f) && prev == 10) {
                    lineY -= 10f;
                } else {
                    lineY -= scale * g.lineHeight();
                }
                penX = 0f;
                if (coloring && isSelectionEnd(selectionState, next - 1)) {
                    currentColor = baseRawColor;
                }
                prev = 10;
                continue;
            }

            GlyphMetrics gm = g.glyph(c);
            if (gm == null) {
                gm = g.glyph(FALLBACK_GLYPH);
                if (gm == null) {
                    if (coloring && isSelectionEnd(selectionState, next - 1)) {
                        currentColor = baseRawColor;
                    }
                    continue;
                }
            }

            penX += scale * gm.xOffset();
            if (prev != -1) {
                final int kern = g.kerningAmount(prev, c);
                if (kern != 0) {
                    penX += scale * kern;
                }
            }

            if (coloring && isSelectionStart(selectionState, i)) {
                currentColor = resolveHighlight(selectionState, i);
            }

            if (gm.width() != 0f || gm.height() != 0f) {
                final float baseX = offX;
                final float baseY = offY + lineY;

                if (hasStroke) {
                    final GlyphMetrics sm = outline.strokedGlyph(c, strokeWidth);
                    if (sm != null) {
                        final float sx = penX + scale * (sm.xOffset() - gm.xOffset());
                        final float ssb = scale * sm.bearingY();
                        final float ssh = scale * sm.height();
                        final float ssw = scale * sm.width();
                        float sxL = sx;
                        float syT = -ssb;
                        if (snapGrid > 0f) {
                            sxL = Math.round((sxL + baseX) * snapGrid) / snapGrid - baseX;
                            syT = Math.round((syT + baseY) * snapGrid) / snapGrid - baseY;
                        }
                        out.appendRect(
                                baseX, baseY, shear,
                                sxL, syT, sxL + ssw, syT - ssh,
                                sm.texX(), sm.texY(), sm.texX() + sm.texWidth(), sm.texY() + sm.texHeight(),
                                sm.textureId(), PackedText.COLOR_ROLE_STROKE, 0);
                    }
                }

                final float sb = scale * gm.bearingY();
                final float sh = scale * gm.height();
                final float sw = scale * gm.width();
                final float u0 = gm.texX();
                final float v0 = gm.texY();
                final float u1 = u0 + gm.texWidth();
                final float v1 = v0 + gm.texHeight();

                if (shadowCopies > 0 && outline == null) {
                    final float w = gm.width();
                    final float h = gm.height();
                    for (int k = 1; k <= shadowCopies; k++) {
                        final float expand = k * shadowScale;
                        float ex = expand;
                        float ey = expand;
                        if (w > h) {
                            ey *= h / w;
                        }
                        if (h > w) {
                            ex *= w / h;
                        }
                        fillTarget.appendRect(
                                baseX, baseY, shear,
                                penX - ex, -sb - ey, penX + sw + ex * 2f, -sh - sb + ey * 2f,
                                u0, v0, u1, v1,
                                gm.textureId(), fillRole, currentColor);
                    }
                }

                float fxL = penX;
                float fyT = -sb;
                if (snapGrid > 0f) {
                    fxL = Math.round((fxL + baseX) * snapGrid) / snapGrid - baseX;
                    fyT = Math.round((fyT + baseY) * snapGrid) / snapGrid - baseY;
                }
                final int fillColor = fillRole == PackedText.COLOR_ROLE_PER_QUAD
                        ? (recombineFillAlpha && shadowCopies > 0
                                ? recombineSplitAlpha(currentColor, shadowCopies + 1)
                                : currentColor)
                        : 0;
                fillTarget.appendRect(
                        baseX, baseY, shear,
                        fxL, fyT, fxL + sw, fyT - sh,
                        u0, v0, u1, v1,
                        gm.textureId(), fillRole, fillColor);
            }

            if (underlineEnabled && selectionState != null && isSelectionStart(selectionState, i)) {
                final GlyphMetrics um = g.glyph(UNDERLINE_GLYPH);
                if (um == null) {
                    throw new IllegalStateException("下划线启用但字体缺失 '_'（码点 95）字形，原版在此会 NPE");
                }
                final float sb = scale * um.bearingY();
                final float sh = scale * um.height();
                final float sw = scale * gm.width();
                final int underlineColor = fillRole == PackedText.COLOR_ROLE_PER_QUAD
                        ? (recombineFillAlpha && shadowCopies > 0
                                ? recombineSplitAlpha(currentColor, shadowCopies + 1)
                                : currentColor)
                        : 0;
                fillTarget.appendRect(
                        offX, offY + lineY, shear,
                        penX, -2f - sb, penX + sw, -2f - sh - sb,
                        um.texX(), um.texY(), um.texX() + um.texWidth(), um.texY() + um.texHeight(),
                        um.textureId(), fillRole, underlineColor);
            }

            penX += scale * gm.xAdvance();
            prev = c;
            if (coloring && isSelectionEnd(selectionState, next - 1)) {
                currentColor = baseRawColor;
            }
        }

        if (hasStroke) {
            out.appendAll(fillTarget);
        }
    }

    private static void layoutWithStrokeSynthesis(
            final List<TextPass> passes,
            final TextRenderState s,
            final GlyphProvider sized,
            final OutlineGlyphProvider outline,
            final float scale) {
        final float bucketScale = Math.max(0.5f, outline.currentBucketScale());
        final boolean border = s.borderEnabled();
        final float alphaScale = clampUnit(outline.borderAlphaScale());
        final float configuredStrokeWidth = Math.max(0f, outline.borderStrokeWidthLogicalPx());

        if (!border && s.shadowEnabled()) {
            final float snapX = Math.round(s.shadowOffsetX() * bucketScale) / bucketScale;
            final float snapY = Math.round(s.shadowOffsetY() * bucketScale) / bucketScale;
            final float combinedShadowAlpha = clampUnit(
                    recombineLayers(s.shadowAlpha(), s.shadowCopies() + 1));
            buildPass(passes, s, sized, scale, snapX, snapY,
                    packColor(s.outlineColorRgb(), combinedShadowAlpha), false, 1, outline, 0f, null, false);
        }

        final boolean emitBorderStroke = border
                && configuredStrokeWidth > 0f
                && alphaScale > 0f;
        final float strokeWidth = emitBorderStroke ? configuredStrokeWidth : 0f;
        final Integer strokeColor = emitBorderStroke
                ? packColor(s.outlineColorRgb(),
                        clampUnit(recombineLayers(s.borderAlpha(), 4 * (s.shadowCopies() + 1)) * alphaScale))
                : null;
        buildPass(passes, s, sized, scale, 0f, 0f,
                packColor(s.textColorRgb(), s.textAlpha()), true, 1,
                outline, strokeWidth, strokeColor, true);
    }

    private static float clampUnit(final float value) {
        if (!Float.isFinite(value) || value <= 0f) {
            return 0f;
        }
        return Math.min(1f, value);
    }

    private static float recombineLayers(final float perLayerAlpha, final int layers) {
        if (layers <= 1) {
            return perLayerAlpha;
        }
        return 1f - (float) Math.pow(1f - perLayerAlpha, layers);
    }

    private static int recombineSplitAlpha(final int argb, final int layers) {
        if (layers <= 1) {
            return argb;
        }
        final float perLayer = ((argb >>> 24) & 0xFF) / 255f;
        final int combined = Math.min(255, Math.round((1f - (float) Math.pow(1f - perLayer, layers)) * 255f));
        return (combined << 24) | (argb & 0xFFFFFF);
    }

    private static void buildPass(
            final List<TextPass> out,
            final TextRenderState s,
            final GlyphProvider g,
            final float scale,
            final float offX,
            final float offY,
            final int baseColor,
            final boolean selectionColoring,
            final int iterations,
            final OutlineGlyphProvider outline,
            final float strokeWidth,
            final Integer strokeColor,
            final boolean recombineFillAlpha) {
        final boolean coloring = selectionColoring && !s.visible();
        final int textColor = packColor(s.textColorRgb(), s.textAlpha());
        final String text = s.text();

        for (int iter = 0; iter < iterations; iter++) {
            final List<GlyphQuad> fills = new ArrayList<>();
            final List<GlyphQuad> silhouettes =
                    outline != null && strokeWidth > 0f ? new ArrayList<>() : null;
            float penX = 0f;
            float lineY = 0f;
            int prev = -1;
            int currentColor = baseColor;

            for (int next = 0; next < text.length(); ) {
                final int i = next;
                final int c = text.codePointAt(i);
                next += Character.charCount(c);
                if (c == '\n') {
                    // 原版怪癖：空行（penX==0）且前驱也是 '\n' 时，18/15 号字固定回退 10px
                    if (penX == 0f && s.fontSize() == 18f && prev == 10) {
                        lineY -= 10f;
                    } else if (penX == 0f && s.fontSize() == 15f && prev == 10) {
                        lineY -= 10f;
                    } else {
                        lineY -= scale * g.lineHeight();
                    }
                    penX = 0f;
                    if (coloring && isSelectionEnd(s, next - 1)) {
                        currentColor = textColor;
                    }
                    prev = 10;
                    continue;
                }

                GlyphMetrics gm = g.glyph(c);
                if (gm == null) {
                    gm = g.glyph(FALLBACK_GLYPH);
                    if (gm == null) {
                        if (coloring && isSelectionEnd(s, next - 1)) {
                            currentColor = textColor;
                        }
                        continue;
                    }
                }

                penX += scale * gm.xOffset();
                if (prev != -1) {
                    final int kern = g.kerningAmount(prev, c);
                    if (kern != 0) {
                        penX += scale * kern;
                    }
                }

                if (coloring && isSelectionStart(s, i)) {
                    currentColor = resolveHighlight(s, i);
                }

                emitGlyph(fills, silhouettes, s, outline, strokeWidth, strokeColor, recombineFillAlpha,
                        c, gm, scale, penX, lineY, currentColor, offX, offY);
                if (s.underlineEnabled() && isSelectionStart(s, i)) {
                    final int underlineColor = recombineFillAlpha && s.shadowCopies() > 0
                            ? recombineSplitAlpha(currentColor, s.shadowCopies() + 1)
                            : currentColor;
                    emitUnderline(fills, s, g, gm, scale, penX, lineY, underlineColor, offX, offY);
                }

                penX += scale * gm.xAdvance();
                prev = c;
                if (coloring && isSelectionEnd(s, next - 1)) {
                    currentColor = textColor;
                }
            }
            final List<GlyphQuad> quads;
            if (silhouettes != null) {
                silhouettes.addAll(fills);
                quads = silhouettes;
            } else {
                quads = fills;
            }
            out.add(new TextPass(quads));
        }
    }

    private static void emitGlyph(
            final List<GlyphQuad> quads,
            final List<GlyphQuad> silhouetteSink,
            final TextRenderState s,
            final OutlineGlyphProvider outline,
            final float strokeWidth,
            final Integer strokeColor,
            final boolean recombineFillAlpha,
            final int codePoint,
            final GlyphMetrics gm,
            final float scale,
            final float penX,
            final float lineY,
            final int color,
            final float offX,
            final float offY) {
        if (gm.width() == 0 && gm.height() == 0) {
            return;
        }
        final float sb = scale * gm.bearingY();
        final float sh = scale * gm.height();
        final float sw = scale * gm.width();

        final float devGrid = outline != null && outline.snapToDeviceGrid() && s.shear() == 0f
                ? outline.currentBucketScale()
                : 0f;
        final float baseX = s.drawX() + offX;
        final float baseY = s.drawY() + offY + lineY;

        final boolean strokeSynthesis = outline != null && strokeWidth > 0f;
        if (strokeSynthesis) {
            final GlyphMetrics sm = outline.strokedGlyph(codePoint, strokeWidth);
            if (sm != null) {
                final float su0 = sm.texX();
                final float sv0 = sm.texY();
                final float su1 = sm.texX() + sm.texWidth();
                final float sv1 = sm.texY() + sm.texHeight();
                final int silhouetteColor = strokeColor != null ? strokeColor : color;
                final float sx = penX + scale * (sm.xOffset() - gm.xOffset());
                final float ssb = scale * sm.bearingY();
                final float ssh = scale * sm.height();
                final float ssw = scale * sm.width();
                float sxL = sx, sxR = sx + ssw, syT = -ssb, syB = -ssb - ssh;
                if (devGrid > 0f) {
                    sxL = snapToDeviceGrid(sxL, baseX, devGrid);
                    syT = snapToDeviceGrid(syT, baseY, devGrid);
                    sxR = sxL + ssw;
                    syB = syT - ssh;
                }
                (silhouetteSink != null ? silhouetteSink : quads).add(
                        quad(s, offX, offY, lineY, silhouetteColor, sm.textureId(),
                                sxL, syT, su0, sv1,
                                sxL, syB, su0, sv0,
                                sxR, syB, su1, sv0,
                                sxR, syT, su1, sv1));
            }
        }

        final float u0 = gm.texX();
        final float v0 = gm.texY();
        final float u1 = gm.texX() + gm.texWidth();
        final float v1 = gm.texY() + gm.texHeight();

        if (s.shadowCopies() > 0 && outline == null) {
            final float w = gm.width();
            final float h = gm.height();
            for (int k = 1; k <= s.shadowCopies(); k++) {
                final float expand = k * s.shadowScale();
                float ex = expand;
                float ey = expand;
                if (w > h) {
                    ey *= h / w;
                }
                if (h > w) {
                    ex *= w / h;
                }
                quads.add(quad(s, offX, offY, lineY, color, gm.textureId(),
                        penX - ex, -sb - ey, u0, v1,
                        penX - ex, -sh - sb + ey * 2f, u0, v0,
                        penX + sw + ex * 2f, -sh - sb + ey * 2f, u1, v0,
                        penX + sw + ex * 2f, -sb - ey, u1, v1));
            }
        }

        float fxL = penX, fxR = penX + sw, fyT = -sb, fyB = -sh - sb;
        if (devGrid > 0f) {
            fxL = snapToDeviceGrid(fxL, baseX, devGrid);
            fyT = snapToDeviceGrid(fyT, baseY, devGrid);
            fxR = fxL + sw;
            fyB = fyT - sh;
        }
        final int fillColor = recombineFillAlpha && s.shadowCopies() > 0
                ? recombineSplitAlpha(color, s.shadowCopies() + 1)
                : color;
        quads.add(quad(s, offX, offY, lineY, fillColor, gm.textureId(),
                fxL, fyT, u0, v1,
                fxL, fyB, u0, v0,
                fxR, fyB, u1, v0,
                fxR, fyT, u1, v1));
    }

    private static float snapToDeviceGrid(final float local, final float base, final float grid) {
        return Math.round((local + base) * grid) / grid - base;
    }

    private static void emitUnderline(
            final List<GlyphQuad> quads,
            final TextRenderState s,
            final GlyphProvider g,
            final GlyphMetrics current,
            final float scale,
            final float penX,
            final float lineY,
            final int color,
            final float offX,
            final float offY) {
        final GlyphMetrics um = g.glyph(UNDERLINE_GLYPH);
        if (um == null) {
            throw new IllegalStateException("下划线启用但字体缺失 '_'（码点 95）字形，原版在此会 NPE");
        }
        final float sb = scale * um.bearingY();
        final float sh = scale * um.height();
        final float sw = scale * current.width();
        final float u0 = um.texX();
        final float v0 = um.texY();
        final float u1 = um.texX() + um.texWidth();
        final float v1 = um.texY() + um.texHeight();
        quads.add(quad(s, offX, offY, lineY, color, um.textureId(),
                penX, -2f - sb, u0, v1,
                penX, -2f - sh - sb, u0, v0,
                penX + sw, -2f - sh - sb, u1, v0,
                penX + sw, -2f - sb, u1, v1));
    }

    private static GlyphQuad quad(
            final TextRenderState s,
            final float offX,
            final float offY,
            final float lineY,
            final int color,
            final int textureId,
            final float x1, final float y1, final float u1, final float v1,
            final float x2, final float y2, final float u2, final float v2,
            final float x3, final float y3, final float u3, final float v3,
            final float x4, final float y4, final float u4, final float v4) {
        final float baseX = s.drawX() + offX;
        final float baseY = s.drawY() + offY + lineY;
        final float shear = s.shear();
        return new GlyphQuad(
                baseX + x1 + shear * y1, baseY + y1, u1, v1,
                baseX + x2 + shear * y2, baseY + y2, u2, v2,
                baseX + x3 + shear * y3, baseY + y3, u3, v3,
                baseX + x4 + shear * y4, baseY + y4, u4, v4,
                color,
                textureId);
    }

    private static boolean isSelectionStart(final TextRenderState s, final int i) {
        if (i == s.selectionStart()) {
            return true;
        }
        final boolean[] flags = s.charSelectionFlags();
        if (flags == null || flags.length <= i) {
            return false;
        }
        return flags[i] && (i == 0 || !flags[i - 1]);
    }

    private static boolean isSelectionEnd(final TextRenderState s, final int i) {
        if (i == s.selectionEnd()) {
            return true;
        }
        final boolean[] flags = s.charSelectionFlags();
        if (flags == null || flags.length <= i) {
            return false;
        }
        return flags[i] && (i >= flags.length - 1 || !flags[i + 1]);
    }

    /** colorAlphas 缺失或越界时退回 highlightAlpha，避免原版异常调用序导致渲染崩溃。 */
    private static int resolveHighlight(final TextRenderState s, final int i) {
        int rgb = s.highlightColorRgb();
        float alpha = s.highlightAlpha();
        final int[] wordColors = s.wordColorsRgb();
        final int[] wordIndexes = s.charWordIndexes();
        if (wordColors != null && wordIndexes != null) {
            final int wordIndex = wordIndexes[i];
            if (wordColors.length > wordIndex) {
                rgb = wordColors[wordIndex];
                final float[] colorAlphas = s.colorAlphas();
                if (colorAlphas != null && colorAlphas.length > wordIndex) {
                    alpha = colorAlphas[wordIndex];
                }
            }
        }
        return packColor(rgb, alpha);
    }

    static int packColor(final int rgb, final float alpha) {
        final int a = ((byte) (255.0f * alpha)) & 0xFF;
        return (a << 24) | (rgb & 0xFFFFFF);
    }

    private static final class CompactQuadBuffer {
        final boolean axisAligned;
        final boolean usesAtlas;
        private final int stride;
        private float[] geometry;
        private int[] perQuadColors;
        private int quadCount;
        private int[] runTextures = new int[4];
        private int[] runEnds = new int[4];
        private byte[] runRoles = new byte[4];
        private int runCount;
        private boolean sawZeroAtlasTexture;

        CompactQuadBuffer(final boolean axisAligned,
                          final boolean trackPerQuadColors,
                          final boolean usesAtlas,
                          final int initialQuads) {
            this.axisAligned = axisAligned;
            this.usesAtlas = usesAtlas;
            this.stride = axisAligned ? PackedText.AXIS_ALIGNED_STRIDE : PackedText.SHEARED_STRIDE;
            final int cap = Math.max(4, initialQuads);
            this.geometry = new float[cap * stride];
            this.perQuadColors = trackPerQuadColors ? new int[cap] : null;
        }

        void appendRect(final float baseX,
                        final float baseY,
                        final float shear,
                        final float xL,
                        final float yTop,
                        final float xR,
                        final float yBottom,
                        final float u0,
                        final float v0,
                        final float u1,
                        final float v1,
                        final int textureId,
                        final byte colorRole,
                        final int argbColor) {
            if (usesAtlas && textureId == 0) {
                sawZeroAtlasTexture = true;
            }
            ensureQuadCapacity(quadCount + 1);
            final int base = quadCount * stride;
            if (axisAligned) {
                geometry[base] = baseX + xL;
                geometry[base + 1] = baseY + yTop;
                geometry[base + 2] = baseX + xR;
                geometry[base + 3] = baseY + yBottom;
                geometry[base + 4] = u0;
                geometry[base + 5] = v0;
                geometry[base + 6] = u1;
                geometry[base + 7] = v1;
            } else {
                geometry[base] = baseX + xL + shear * yTop;
                geometry[base + 1] = baseY + yTop;
                geometry[base + 2] = u0;
                geometry[base + 3] = v1;
                geometry[base + 4] = baseX + xL + shear * yBottom;
                geometry[base + 5] = baseY + yBottom;
                geometry[base + 6] = u0;
                geometry[base + 7] = v0;
                geometry[base + 8] = baseX + xR + shear * yBottom;
                geometry[base + 9] = baseY + yBottom;
                geometry[base + 10] = u1;
                geometry[base + 11] = v0;
                geometry[base + 12] = baseX + xR + shear * yTop;
                geometry[base + 13] = baseY + yTop;
                geometry[base + 14] = u1;
                geometry[base + 15] = v1;
            }
            if (perQuadColors != null) {
                perQuadColors[quadCount] = argbColor;
            }
            quadCount++;
            recordRun(usesAtlas ? textureId : 0, colorRole, quadCount);
        }

        void appendAll(final CompactQuadBuffer other) {
            if (other.quadCount == 0) {
                return;
            }
            sawZeroAtlasTexture |= other.sawZeroAtlasTexture;
            final int prevQuads = quadCount;
            ensureQuadCapacity(prevQuads + other.quadCount);
            System.arraycopy(other.geometry, 0, geometry, prevQuads * stride, other.quadCount * stride);
            if (perQuadColors != null && other.perQuadColors != null) {
                System.arraycopy(other.perQuadColors, 0, perQuadColors, prevQuads, other.quadCount);
            }
            quadCount = prevQuads + other.quadCount;
            for (int r = 0; r < other.runCount; r++) {
                recordRun(other.runTextures[r], other.runRoles[r], prevQuads + other.runEnds[r]);
            }
        }

        CachedTextLayout finish(final float snapGrid, final int passCount) {
            if (quadCount == 0 || runCount == 0) {
                return CachedTextLayout.EMPTY;
            }
            final PackedText packed = new PackedText(
                    Arrays.copyOf(geometry, quadCount * stride),
                    axisAligned,
                    quadCount,
                    Arrays.copyOf(runTextures, runCount),
                    Arrays.copyOf(runEnds, runCount),
                    Arrays.copyOf(runRoles, runCount),
                    perQuadColors == null ? null : Arrays.copyOf(perQuadColors, quadCount));
            return new CachedTextLayout(packed, snapGrid, passCount, !sawZeroAtlasTexture);
        }

        private void recordRun(final int textureId, final byte colorRole, final int endQuad) {
            if (runCount > 0
                    && runTextures[runCount - 1] == textureId
                    && runRoles[runCount - 1] == colorRole) {
                runEnds[runCount - 1] = endQuad;
                return;
            }
            if (runCount == runTextures.length) {
                final int nextLen = runTextures.length << 1;
                runTextures = Arrays.copyOf(runTextures, nextLen);
                runEnds = Arrays.copyOf(runEnds, nextLen);
                runRoles = Arrays.copyOf(runRoles, nextLen);
            }
            runTextures[runCount] = textureId;
            runRoles[runCount] = colorRole;
            runEnds[runCount] = endQuad;
            runCount++;
        }

        private void ensureQuadCapacity(final int needed) {
            final int currentQuads = geometry.length / stride;
            if (needed <= currentQuads) {
                return;
            }
            int nextQuads = currentQuads;
            while (nextQuads < needed) {
                nextQuads <<= 1;
            }
            geometry = Arrays.copyOf(geometry, nextQuads * stride);
            if (perQuadColors != null) {
                perQuadColors = Arrays.copyOf(perQuadColors, nextQuads);
            }
        }
    }
}

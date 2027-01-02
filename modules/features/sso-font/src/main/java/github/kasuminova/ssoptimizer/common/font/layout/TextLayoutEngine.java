package github.kasuminova.ssoptimizer.common.font.layout;

import github.kasuminova.ssoptimizer.common.font.gl.FontDraw.PackedText;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

public final class TextLayoutEngine {

    private static final int FALLBACK_GLYPH  = 63;
    private static final int UNDERLINE_GLYPH = 95;

    private static final int MAX_RETAINED_SCRATCH_FLOATS = 65_536;
    private static final int MAX_RETAINED_SCRATCH_QUADS  = 8_192;
    private static final int MAX_RETAINED_SCRATCH_RUNS   = 256;

    private static final ThreadLocal<LayoutScratch> LAYOUT_SCRATCH = ThreadLocal.withInitial(LayoutScratch::new);

    private TextLayoutEngine() {
    }

    /**
     * 为无选区、无逐词变色的文本生成相对坐标紧凑布局，供渲染器跨帧缓存。
     * 运行时颜色通过 {@link #resolveShadowOrBorderColor}、{@link #resolveStrokeColor}、
     * {@link #resolveFillColor} 与绘制偏移一并传入提交接口。
     */
    public static CachedTextLayout layoutSimple(
            final @Nullable String text,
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
        return layoutInternal(null, text, fontSize, borderEnabled, shadowEnabled,
                shadowOffsetX, shadowOffsetY, shadowCopies, shadowScale, compactFont, shear,
                false, false, 0, false, glyphs);
    }

    /**
     * 为包含选区高亮、下划线或多色词的文本生成相对坐标紧凑布局。
     */
    public static CachedTextLayout layoutCompact(final TextRenderState s, final GlyphProvider glyphs) {
        final String text = s.text();
        return layoutComplex(
                text,
                s.fontSize(),
                s.textColorRgb(),
                s.textAlpha(),
                s.highlightColorRgb(),
                s.highlightAlpha(),
                s.wordColorsRgb(),
                s.colorAlphas(),
                s.selectionStart(),
                s.selectionEnd(),
                s.charSelectionFlags(),
                s.charWordIndexes(),
                s.underlineEnabled(),
                s.shadowEnabled(),
                s.borderEnabled(),
                s.shadowOffsetX(),
                s.shadowOffsetY(),
                s.shadowCopies(),
                s.shadowScale(),
                s.compactFont(),
                s.shear(),
                s.visible(),
                glyphs);
    }

    /**
     * 无中间 {@link TextRenderState} 构造开销的复杂文本布局入口，供热路径直接传标量与数组参数。
     * 调用方传入的数组仅在本次调用期间同步只读访问，不会被长期持有。
     */
    public static CachedTextLayout layoutComplex(
            final @Nullable String text,
            final float fontSize,
            final int textColorRgb,
            final float textAlpha,
            final int highlightColorRgb,
            final float highlightAlpha,
            final int @Nullable [] wordColorsRgb,
            final float @Nullable [] colorAlphas,
            final int selectionStart,
            final int selectionEnd,
            final boolean @Nullable [] charSelectionFlags,
            final int @Nullable [] charWordIndexes,
            final boolean underlineEnabled,
            final boolean shadowEnabled,
            final boolean borderEnabled,
            final float shadowOffsetX,
            final float shadowOffsetY,
            final int shadowCopies,
            final float shadowScale,
            final boolean compactFont,
            final float shear,
            final boolean visible,
            final GlyphProvider glyphs) {
        final boolean hasSelectionOrWordColors = selectionStart >= 0
                || selectionEnd >= 0
                || charSelectionFlags != null
                || wordColorsRgb != null;
        if (!hasSelectionOrWordColors) {
            return layoutSimple(text, fontSize, borderEnabled, shadowEnabled,
                    shadowOffsetX, shadowOffsetY, shadowCopies, shadowScale,
                    compactFont, shear, glyphs);
        }
        final LayoutScratch scratch = LAYOUT_SCRATCH.get();
        final SelectionParams selection = scratch.borrowSelection(
                highlightColorRgb, highlightAlpha, wordColorsRgb, colorAlphas,
                selectionStart, selectionEnd, charSelectionFlags, charWordIndexes);
        try {
            return layoutInternal(selection, text, fontSize, borderEnabled, shadowEnabled,
                    shadowOffsetX, shadowOffsetY, shadowCopies, shadowScale,
                    compactFont, shear, true, !visible,
                    packColor(textColorRgb, textAlpha), underlineEnabled, glyphs);
        } finally {
            scratch.releaseSelection(selection);
        }
    }

    private static CachedTextLayout layoutInternal(
            final @Nullable SelectionParams selectionState,
            final @Nullable String text,
            final float fontSize,
            final boolean borderEnabled,
            final boolean shadowEnabled,
            final float shadowOffsetX,
            final float shadowOffsetY,
            final int shadowCopies,
            final float shadowScale,
            final boolean compactFont,
            final float shear,
            final boolean perQuadColors,
            final boolean coloring,
            final int rawTextColor,
            final boolean underlineEnabled,
            final GlyphProvider glyphs) {
        if (text == null || text.isEmpty()) {
            return CachedTextLayout.EMPTY;
        }
        final GlyphProvider sized = glyphs.forScale(fontSize / glyphs.nominalFontSize());
        final float scale = fontSize / sized.nominalFontSize();
        final OutlineGlyphProvider outline = sized instanceof OutlineGlyphProvider candidate
                && candidate.synthesizesOutline()
                        ? candidate
                        : null;
        final boolean axisAligned = shear == 0f;
        final float deviceScale = outline != null ? Math.max(0.5f, outline.devicePixelScale()) : 0f;
        final float snapGrid = outline != null && outline.snapToDeviceGrid() && axisAligned
                ? deviceScale
                : 0f;
        final boolean atlas = sized.usesAtlasTexture();
        final byte mainFillRole = perQuadColors ? PackedText.COLOR_ROLE_PER_QUAD : PackedText.COLOR_ROLE_FILL;
        final LayoutScratch scratch = LAYOUT_SCRATCH.get();
        final CompactQuadBuffer out = scratch.borrowPrimary(
                axisAligned, perQuadColors, atlas, Math.max(16, text.length() * (borderEnabled || shadowEnabled ? 2 : 1)));
        try {
            int passCount = 0;
            if (outline != null) {
                final float alphaScale = clampUnit(outline.borderAlphaScale());
                final float configuredStrokeWidth = Math.max(0f, outline.borderStrokeWidthLogicalPx());
                if (!borderEnabled && shadowEnabled) {
                    final float snapX = Math.round(shadowOffsetX * deviceScale) / deviceScale;
                    final float snapY = Math.round(shadowOffsetY * deviceScale) / deviceScale;
                    buildCompactPass(scratch, out, selectionState, text, fontSize, shadowCopies, shadowScale, shear,
                            sized, outline, scale, snapX, snapY, snapGrid,
                            PackedText.COLOR_ROLE_SHADOW, 0, false, false, 0f, false);
                    passCount++;
                }
                final float strokeWidth = borderEnabled && configuredStrokeWidth > 0f && alphaScale > 0f
                        ? configuredStrokeWidth
                        : 0f;
                buildCompactPass(scratch, out, selectionState, text, fontSize, shadowCopies, shadowScale, shear,
                        sized, outline, scale, 0f, 0f, snapGrid,
                        mainFillRole, rawTextColor, coloring, underlineEnabled, strokeWidth, true);
                passCount++;
            } else {
                final int iterations = compactFont ? 3 : 1;
                if (borderEnabled) {
                    for (int iter = 0; iter < iterations; iter++) {
                        buildCompactPass(scratch, out, selectionState, text, fontSize, shadowCopies, shadowScale, shear,
                                sized, null, scale, 1f, 0f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, underlineEnabled, 0f, false);
                        buildCompactPass(scratch, out, selectionState, text, fontSize, shadowCopies, shadowScale, shear,
                                sized, null, scale, -1f, 0f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, underlineEnabled, 0f, false);
                        buildCompactPass(scratch, out, selectionState, text, fontSize, shadowCopies, shadowScale, shear,
                                sized, null, scale, 0f, 1f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, underlineEnabled, 0f, false);
                        buildCompactPass(scratch, out, selectionState, text, fontSize, shadowCopies, shadowScale, shear,
                                sized, null, scale, 0f, -1f, 0f, PackedText.COLOR_ROLE_SHADOW, 0, false, underlineEnabled, 0f, false);
                        passCount += 4;
                    }
                } else if (shadowEnabled) {
                    for (int iter = 0; iter < iterations; iter++) {
                        buildCompactPass(scratch, out, selectionState, text, fontSize, shadowCopies, shadowScale, shear,
                                sized, null, scale, shadowOffsetX, shadowOffsetY, 0f,
                                PackedText.COLOR_ROLE_SHADOW, 0, false, underlineEnabled, 0f, false);
                        passCount++;
                    }
                }
                for (int iter = 0; iter < iterations; iter++) {
                    buildCompactPass(scratch, out, selectionState, text, fontSize, shadowCopies, shadowScale, shear,
                            sized, null, scale, 0f, 0f, 0f,
                            mainFillRole, rawTextColor, coloring, underlineEnabled, 0f, false);
                    passCount++;
                }
            }
            return out.finish(snapGrid, passCount);
        } finally {
            scratch.releasePrimary(out);
        }
    }

    public static int resolveShadowOrBorderColor(final @Nullable OutlineGlyphProvider outline,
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

    public static int resolveStrokeColor(final @Nullable OutlineGlyphProvider outline,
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

    public static int resolveFillColor(final @Nullable OutlineGlyphProvider outline,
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
            final LayoutScratch scratch,
            final CompactQuadBuffer out,
            final @Nullable SelectionParams selectionState,
            final String text,
            final float fontSize,
            final int shadowCopies,
            final float shadowScale,
            final float shear,
            final GlyphProvider g,
            final @Nullable OutlineGlyphProvider outline,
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
                ? scratch.borrowFill(out.axisAligned, fillRole == PackedText.COLOR_ROLE_PER_QUAD,
                        out.usesAtlas, Math.max(16, text.length()))
                : out;
        try {
            final float baselineLogicalPx = outline != null ? outline.baselineLogicalPx() : Float.NaN;
            final boolean useBaselineSnap = snapGrid > 0f && Float.isFinite(baselineLogicalPx);
            float penX = 0f;
            float lineY = 0f;
            float baselineDelta = useBaselineSnap
                    ? resolveBaselineSnapDelta(offY, scale, baselineLogicalPx, snapGrid)
                    : 0f;
            int prev = -1;
            int currentColor = baseRawColor;

            for (int next = 0, len = text.length(); next < len;) {
                final int i = next;
                final int c = text.codePointAt(i);
                next += Character.charCount(c);
                if (coloring && selectionState != null && isHighlightColorStart(selectionState, i)) {
                    currentColor = resolveHighlight(selectionState, i);
                }
                if (c == '\n') {
                    if (penX == 0f && (fontSize == 18f || fontSize == 15f) && prev == 10) {
                        lineY -= 10f;
                    } else {
                        lineY -= scale * g.lineHeight();
                    }
                    penX = 0f;
                    if (useBaselineSnap) {
                        baselineDelta = resolveBaselineSnapDelta(offY + lineY, scale, baselineLogicalPx, snapGrid);
                    }
                    if (coloring && selectionState != null && isSelectionEnd(selectionState, next - 1)) {
                        currentColor = baseRawColor;
                    }
                    prev = 10;
                    continue;
                }

                GlyphMetrics gm = g.glyph(c);
                if (gm == null) {
                    gm = g.glyph(FALLBACK_GLYPH);
                    if (gm == null) {
                        if (coloring && selectionState != null && isSelectionEnd(selectionState, next - 1)) {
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

                if (gm.width() != 0f || gm.height() != 0f) {
                    final float baseX = offX;
                    final float baseY = offY + lineY;

                    if (hasStroke && outline != null) {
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
                                syT = useBaselineSnap
                                        ? syT + baselineDelta
                                        : Math.round((syT + baseY) * snapGrid) / snapGrid - baseY;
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
                        fyT = useBaselineSnap
                                ? fyT + baselineDelta
                                : Math.round((fyT + baseY) * snapGrid) / snapGrid - baseY;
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
                    final float baseY = offY + lineY;
                    float uxL = penX;
                    float uyT = -2f - sb;
                    if (snapGrid > 0f) {
                        uxL = Math.round((uxL + offX) * snapGrid) / snapGrid - offX;
                        uyT = useBaselineSnap
                                ? Math.round((uyT + baselineDelta + baseY) * snapGrid) / snapGrid - baseY
                                : Math.round((uyT + baseY) * snapGrid) / snapGrid - baseY;
                    }
                    fillTarget.appendRect(
                            offX, baseY, shear,
                            uxL, uyT, uxL + sw, uyT - sh,
                            um.texX(), um.texY(), um.texX() + um.texWidth(), um.texY() + um.texHeight(),
                            um.textureId(), fillRole, underlineColor);
                }

                penX += scale * gm.xAdvance();
                prev = c;
                if (coloring && selectionState != null && isSelectionEnd(selectionState, next - 1)) {
                    currentColor = baseRawColor;
                }
            }

            if (hasStroke) {
                out.appendAll(fillTarget);
            }
        } finally {
            if (hasStroke) {
                scratch.releaseFill(fillTarget);
            }
        }
    }

    private static float resolveBaselineSnapDelta(final float baseY,
                                                  final float scale,
                                                  final float baselineLogicalPx,
                                                  final float snapGrid) {
        final float rawLineBaseY = baseY - scale * baselineLogicalPx;
        final float snappedLineBaseY = Math.round(rawLineBaseY * snapGrid) / snapGrid;
        return snappedLineBaseY - rawLineBaseY;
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

    private static boolean isSelectionStart(final SelectionParams s, final int i) {
        if (i == s.selectionStart) {
            return true;
        }
        final boolean[] flags = s.charSelectionFlags;
        if (flags == null || flags.length <= i) {
            return false;
        }
        return flags[i] && (i == 0 || !flags[i - 1]);
    }

    // 相邻高亮字符切换 wordIndex 或离开 wordIndexes 有效范围时重新取色，避免连续片段沿用上一段颜色。
    private static boolean isHighlightColorStart(final SelectionParams s, final int i) {
        if (isSelectionStart(s, i)) {
            return true;
        }
        final boolean[] flags = s.charSelectionFlags;
        if (flags == null || i <= 0 || flags.length <= i || !flags[i]) {
            return false;
        }
        final int[] wordIndexes = s.charWordIndexes;
        if (wordIndexes == null || wordIndexes.length == 0) {
            return false;
        }
        if (i < wordIndexes.length) {
            return wordIndexes[i] != wordIndexes[i - 1];
        }
        return i == wordIndexes.length;
    }

    private static boolean isSelectionEnd(final SelectionParams s, final int i) {
        if (i == s.selectionEnd) {
            return true;
        }
        final boolean[] flags = s.charSelectionFlags;
        if (flags == null || flags.length <= i) {
            return false;
        }
        return flags[i] && (i >= flags.length - 1 || !flags[i + 1]);
    }

    /**
     * colorAlphas 缺失或越界时退回 highlightAlpha，避免原版异常调用序导致渲染崩溃。
     */
    private static int resolveHighlight(final SelectionParams s, final int i) {
        int rgb = s.highlightColorRgb;
        float alpha = s.highlightAlpha;
        final int[] wordColors = s.wordColorsRgb;
        final int[] wordIndexes = s.charWordIndexes;
        if (wordColors != null && wordIndexes != null && i >= 0 && i < wordIndexes.length) {
            final int wordIndex = wordIndexes[i];
            if (wordIndex >= 0 && wordColors.length > wordIndex) {
                rgb = wordColors[wordIndex];
                final float[] colorAlphas = s.colorAlphas;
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

    private static final class SelectionParams {

        int   highlightColorRgb;
        float highlightAlpha;
        int   selectionStart;
        int   selectionEnd;

        int @Nullable []     wordColorsRgb;
        float @Nullable []   colorAlphas;
        boolean @Nullable [] charSelectionFlags;
        int @Nullable []     charWordIndexes;

        void set(final int highlightColorRgb,
                 final float highlightAlpha,
                 final int @Nullable [] wordColorsRgb,
                 final float @Nullable [] colorAlphas,
                 final int selectionStart,
                 final int selectionEnd,
                 final boolean @Nullable [] charSelectionFlags,
                 final int @Nullable [] charWordIndexes) {
            this.highlightColorRgb = highlightColorRgb;
            this.highlightAlpha = highlightAlpha;
            this.wordColorsRgb = wordColorsRgb;
            this.colorAlphas = colorAlphas;
            this.selectionStart = selectionStart;
            this.selectionEnd = selectionEnd;
            this.charSelectionFlags = charSelectionFlags;
            this.charWordIndexes = charWordIndexes;
        }

        void clearRefs() {
            this.wordColorsRgb = null;
            this.colorAlphas = null;
            this.charSelectionFlags = null;
            this.charWordIndexes = null;
        }

    }

    private static final class LayoutScratch {

        private final CompactQuadBuffer primary   = new CompactQuadBuffer(true, false, true, 64);
        private final CompactQuadBuffer fill      = new CompactQuadBuffer(true, false, true, 32);
        private final SelectionParams   selection = new SelectionParams();

        private boolean primaryInUse;
        private boolean fillInUse;
        private boolean selectionInUse;

        CompactQuadBuffer borrowPrimary(final boolean axisAligned,
                                        final boolean trackPerQuadColors,
                                        final boolean usesAtlas,
                                        final int initialQuads) {
            if (!primaryInUse) {
                primaryInUse = true;
                primary.reset(axisAligned, trackPerQuadColors, usesAtlas, initialQuads);
                return primary;
            }
            return new CompactQuadBuffer(axisAligned, trackPerQuadColors, usesAtlas, initialQuads);
        }

        void releasePrimary(final CompactQuadBuffer buf) {
            if (buf == primary) {
                primary.trimOversized();
                primaryInUse = false;
            }
        }

        CompactQuadBuffer borrowFill(final boolean axisAligned,
                                     final boolean trackPerQuadColors,
                                     final boolean usesAtlas,
                                     final int initialQuads) {
            if (!fillInUse) {
                fillInUse = true;
                fill.reset(axisAligned, trackPerQuadColors, usesAtlas, initialQuads);
                return fill;
            }
            return new CompactQuadBuffer(axisAligned, trackPerQuadColors, usesAtlas, initialQuads);
        }

        void releaseFill(final CompactQuadBuffer buf) {
            if (buf == fill) {
                fill.trimOversized();
                fillInUse = false;
            }
        }

        SelectionParams borrowSelection(final int highlightColorRgb,
                                        final float highlightAlpha,
                                        final int @Nullable [] wordColorsRgb,
                                        final float @Nullable [] colorAlphas,
                                        final int selectionStart,
                                        final int selectionEnd,
                                        final boolean @Nullable [] charSelectionFlags,
                                        final int @Nullable [] charWordIndexes) {
            final SelectionParams target;
            if (!selectionInUse) {
                selectionInUse = true;
                target = selection;
            } else {
                target = new SelectionParams();
            }
            target.set(highlightColorRgb, highlightAlpha, wordColorsRgb, colorAlphas,
                    selectionStart, selectionEnd, charSelectionFlags, charWordIndexes);
            return target;
        }

        void releaseSelection(final SelectionParams params) {
            if (params == selection) {
                selection.clearRefs();
                selectionInUse = false;
            }
        }

    }

    private static final class CompactQuadBuffer {

        boolean         axisAligned;
        boolean         usesAtlas;
        private boolean trackPerQuadColors;
        private int     stride;
        private float[] geometry    = new float[0];
        private int     quadCount;
        private int[]   runTextures = new int[4];
        private int[]   runEnds     = new int[4];
        private byte[]  runRoles    = new byte[4];
        private int     runCount;
        private boolean sawZeroAtlasTexture;

        private int @Nullable [] perQuadColors;

        CompactQuadBuffer(final boolean axisAligned,
                          final boolean trackPerQuadColors,
                          final boolean usesAtlas,
                          final int initialQuads) {
            reset(axisAligned, trackPerQuadColors, usesAtlas, initialQuads);
        }

        void reset(final boolean axisAligned,
                   final boolean trackPerQuadColors,
                   final boolean usesAtlas,
                   final int initialQuads) {
            this.axisAligned = axisAligned;
            this.usesAtlas = usesAtlas;
            this.trackPerQuadColors = trackPerQuadColors;
            this.stride = axisAligned ? PackedText.AXIS_ALIGNED_STRIDE : PackedText.SHEARED_STRIDE;
            final int cap = Math.max(4, initialQuads);
            final int requiredFloats = cap * stride;
            if (this.geometry.length < requiredFloats) {
                this.geometry = new float[requiredFloats];
            }
            if (trackPerQuadColors && (this.perQuadColors == null || this.perQuadColors.length < cap)) {
                this.perQuadColors = new int[cap];
            }
            this.quadCount = 0;
            this.runCount = 0;
            this.sawZeroAtlasTexture = false;
        }

        void trimOversized() {
            this.quadCount = 0;
            this.runCount = 0;
            this.sawZeroAtlasTexture = false;
            if (geometry.length > MAX_RETAINED_SCRATCH_FLOATS) {
                geometry = new float[64 * PackedText.AXIS_ALIGNED_STRIDE];
            }
            if (perQuadColors != null && perQuadColors.length > MAX_RETAINED_SCRATCH_QUADS) {
                perQuadColors = new int[64];
            }
            if (runTextures.length > MAX_RETAINED_SCRATCH_RUNS) {
                runTextures = new int[4];
                runEnds = new int[4];
                runRoles = new byte[4];
            }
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
            if (trackPerQuadColors && perQuadColors != null) {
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
            if (trackPerQuadColors && other.trackPerQuadColors && perQuadColors != null && other.perQuadColors != null) {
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
                    trackPerQuadColors && perQuadColors != null ? Arrays.copyOf(perQuadColors, quadCount) : null);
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
            if (needed > currentQuads) {
                int nextQuads = Math.max(4, currentQuads);
                while (nextQuads < needed) {
                    nextQuads <<= 1;
                }
                geometry = Arrays.copyOf(geometry, nextQuads * stride);
            }
            if (trackPerQuadColors && (perQuadColors == null || needed > perQuadColors.length)) {
                int nextColors = perQuadColors != null ? Math.max(4, perQuadColors.length) : 4;
                while (nextColors < needed) {
                    nextColors <<= 1;
                }
                perQuadColors = perQuadColors == null
                        ? new int[nextColors]
                        : Arrays.copyOf(perQuadColors, nextColors);
            }
        }

    }

}

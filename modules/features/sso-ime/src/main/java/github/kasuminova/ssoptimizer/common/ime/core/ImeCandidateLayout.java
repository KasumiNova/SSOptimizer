package github.kasuminova.ssoptimizer.common.ime.core;

import org.jspecify.annotations.Nullable;

/**
 * 输入法候选框纯几何布局与命中检测算法（左下角为原点的 Starsector UI 坐标系）。
 */
public final class ImeCandidateLayout {

    public static final float PANEL_PAD_X       = 12.0f;
    public static final float PANEL_PAD_Y       = 7.0f;
    public static final float ITEM_PAD_X        = 5.0f;
    public static final float ITEM_PAD_Y        = 2.0f;
    public static final float ITEM_GAP          = 6.0f;
    public static final float SECTION_GAP       = 5.0f;
    public static final float ANCHOR_GAP        = 6.0f;
    public static final float SCREEN_MARGIN     = 8.0f;
    public static final float PAGE_BUTTON_WIDTH = 22.0f;
    public static final float PAGE_BUTTON_GAP   = 4.0f;

    private static final float[] EMPTY_WIDTHS = new float[0];

    private ImeCandidateLayout() {
    }

    public record Rect(float x, float y, float width, float height) {

        public boolean contains(final float px, final float py) {
            return px >= x && px <= x + width && py >= y && py <= y + height;
        }

    }

    public enum HitKind {
        MISS,
        PANEL_BACKGROUND,
        CANDIDATE,
        PREV_PAGE,
        NEXT_PAGE
    }

    public record HitResult(HitKind kind, int candidateIndex) {

        public static final HitResult MISS = new HitResult(HitKind.MISS, -1);
        public static final HitResult PANEL = new HitResult(HitKind.PANEL_BACKGROUND, -1);
        public static final HitResult PREV = new HitResult(HitKind.PREV_PAGE, -1);
        public static final HitResult NEXT = new HitResult(HitKind.NEXT_PAGE, -1);

        public static HitResult candidate(final int index) {
            return new HitResult(HitKind.CANDIDATE, index);
        }

    }

    public record LayoutResult(
            Rect panelRect,
            float headerBaselineY,
            float headerDividerY,
            boolean hasHeader,
            float footerBaselineY,
            float footerDividerY,
            boolean hasFooter,
            Rect[] itemRects,
            @Nullable Rect prevButtonRect,
            @Nullable Rect nextButtonRect,
            boolean placedAbove
    ) {

        public HitResult hitTest(final float uiX, final float uiY) {
            if (!panelRect.contains(uiX, uiY)) {
                return HitResult.MISS;
            }
            if (prevButtonRect != null && prevButtonRect.contains(uiX, uiY)) {
                return HitResult.PREV;
            }
            if (nextButtonRect != null && nextButtonRect.contains(uiX, uiY)) {
                return HitResult.NEXT;
            }
            for (int i = 0; i < itemRects.length; i++) {
                if (itemRects[i].contains(uiX, uiY)) {
                    return HitResult.candidate(i);
                }
            }
            return HitResult.PANEL;
        }

    }

    /**
     * 计算候选框面板与各子区域的精确 UI 坐标，自动处理底部翻转与屏幕边界钳制。
     */
    public static LayoutResult compute(final float anchorX,
                                       final float anchorBottomY,
                                       final float anchorTopY,
                                       final float screenWidth,
                                       final float screenHeight,
                                       final float headerWidth,
                                       final float footerWidth,
                                       final float @Nullable [] itemContentWidths,
                                       final float lineHeight,
                                       final boolean vertical,
                                       final boolean showPaging) {
        final float safeLineHeight = Math.max(12.0f, lineHeight);
        final float itemHeight = safeLineHeight + ITEM_PAD_Y * 2.0f;
        final float[] widths = itemContentWidths != null ? itemContentWidths : EMPTY_WIDTHS;
        final int itemCount = widths.length;
        final boolean hasHeader = headerWidth > 0.0f;
        final boolean hasFooter = footerWidth > 0.0f;

        final float pagingBlockWidth = showPaging
                ? (PAGE_BUTTON_WIDTH * 2.0f + PAGE_BUTTON_GAP + ITEM_GAP)
                : 0.0f;

        float candidatesWidth = 0.0f;
        float candidatesHeight = 0.0f;
        if (itemCount > 0) {
            if (vertical) {
                float maxItemW = 0.0f;
                for (int i = 0; i < itemCount; i++) {
                    final float w = Math.max(24.0f, widths[i]) + ITEM_PAD_X * 2.0f;
                    if (w > maxItemW) {
                        maxItemW = w;
                    }
                }
                candidatesWidth = Math.max(maxItemW, pagingBlockWidth);
                candidatesHeight = itemCount * itemHeight + (itemCount - 1) * ITEM_GAP
                        + (showPaging ? (SECTION_GAP + itemHeight) : 0.0f);
            } else {
                for (int i = 0; i < itemCount; i++) {
                    if (i > 0) {
                        candidatesWidth += ITEM_GAP;
                    }
                    candidatesWidth += Math.max(24.0f, widths[i]) + ITEM_PAD_X * 2.0f;
                }
                candidatesWidth += pagingBlockWidth;
                candidatesHeight = itemHeight;
            }
        }

        final float contentWidth = Math.max(candidatesWidth, Math.max(headerWidth, footerWidth));
        final float panelWidth = (float) Math.ceil(Math.max(48.0f, contentWidth + PANEL_PAD_X * 2.0f));

        float contentHeight = candidatesHeight;
        if (hasHeader) {
            contentHeight += safeLineHeight + (contentHeight > 0.0f ? SECTION_GAP : 0.0f);
        }
        if (hasFooter) {
            contentHeight += safeLineHeight + (contentHeight > 0.0f ? SECTION_GAP : 0.0f);
        }
        final float panelHeight = (float) Math.ceil(Math.max(24.0f, contentHeight + PANEL_PAD_Y * 2.0f));

        final float safeScreenW = Math.max(panelWidth + SCREEN_MARGIN * 2.0f, screenWidth);
        final float safeScreenH = Math.max(panelHeight + SCREEN_MARGIN * 2.0f, screenHeight);

        final float panelX = Math.round(clamp(anchorX, SCREEN_MARGIN, safeScreenW - SCREEN_MARGIN - panelWidth));
        final float belowY = anchorBottomY - ANCHOR_GAP - panelHeight;
        final float aboveY = anchorTopY + ANCHOR_GAP;
        final boolean placedAbove = belowY < SCREEN_MARGIN && aboveY + panelHeight <= safeScreenH - SCREEN_MARGIN;
        final float rawPanelY = placedAbove ? aboveY : belowY;
        final float panelY = Math.round(clamp(rawPanelY, SCREEN_MARGIN, safeScreenH - SCREEN_MARGIN - panelHeight));

        float cursorTop = panelY + panelHeight - PANEL_PAD_Y;
        float headerBaselineY = 0.0f;
        float headerDividerY = 0.0f;
        if (hasHeader) {
            headerBaselineY = cursorTop - safeLineHeight;
            cursorTop = headerBaselineY;
            if (itemCount > 0 || hasFooter) {
                headerDividerY = cursorTop - SECTION_GAP * 0.5f;
                cursorTop -= SECTION_GAP;
            }
        }

        final Rect[] itemRects = new Rect[itemCount];
        Rect prevButtonRect = null;
        Rect nextButtonRect = null;

        if (itemCount > 0) {
            final float startX = panelX + PANEL_PAD_X;
            if (vertical) {
                final float fullRowWidth = panelWidth - PANEL_PAD_X * 2.0f;
                for (int i = 0; i < itemCount; i++) {
                    final float itemY = cursorTop - itemHeight;
                    itemRects[i] = new Rect(startX, itemY, fullRowWidth, itemHeight);
                    cursorTop = itemY - (i + 1 < itemCount ? ITEM_GAP : 0.0f);
                }
                if (showPaging) {
                    cursorTop -= SECTION_GAP;
                    final float btnY = cursorTop - itemHeight;
                    final float rightEdge = panelX + panelWidth - PANEL_PAD_X;
                    nextButtonRect = new Rect(rightEdge - PAGE_BUTTON_WIDTH, btnY, PAGE_BUTTON_WIDTH, itemHeight);
                    prevButtonRect = new Rect(
                            nextButtonRect.x() - PAGE_BUTTON_GAP - PAGE_BUTTON_WIDTH,
                            btnY,
                            PAGE_BUTTON_WIDTH,
                            itemHeight
                    );
                    cursorTop = btnY;
                }
            } else {
                final float rowY = cursorTop - itemHeight;
                float cursorX = startX;
                for (int i = 0; i < itemCount; i++) {
                    final float w = Math.max(24.0f, widths[i]) + ITEM_PAD_X * 2.0f;
                    itemRects[i] = new Rect(cursorX, rowY, w, itemHeight);
                    cursorX += w + ITEM_GAP;
                }
                if (showPaging) {
                    final float rightEdge = panelX + panelWidth - PANEL_PAD_X;
                    nextButtonRect = new Rect(rightEdge - PAGE_BUTTON_WIDTH, rowY, PAGE_BUTTON_WIDTH, itemHeight);
                    prevButtonRect = new Rect(
                            nextButtonRect.x() - PAGE_BUTTON_GAP - PAGE_BUTTON_WIDTH,
                            rowY,
                            PAGE_BUTTON_WIDTH,
                            itemHeight
                    );
                }
                cursorTop = rowY;
            }
        }

        float footerBaselineY = 0.0f;
        float footerDividerY = 0.0f;
        if (hasFooter) {
            if (itemCount > 0 || hasHeader) {
                footerDividerY = cursorTop - SECTION_GAP * 0.5f;
                cursorTop -= SECTION_GAP;
            }
            footerBaselineY = cursorTop - safeLineHeight;
        }

        return new LayoutResult(
                new Rect(panelX, panelY, panelWidth, panelHeight),
                headerBaselineY,
                headerDividerY,
                hasHeader,
                footerBaselineY,
                footerDividerY,
                hasFooter,
                itemRects,
                prevButtonRect,
                nextButtonRect,
                placedAbove
        );
    }

    private static float clamp(final float value, final float min, final float max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(value, max));
    }

}

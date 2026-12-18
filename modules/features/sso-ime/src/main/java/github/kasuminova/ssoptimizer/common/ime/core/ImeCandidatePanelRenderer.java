package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapFontManager;
import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.graphics.util.RenderStateUtils;
import com.fs.starfarer.UISettingsColors;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TextFieldAPI;
import com.fs.starfarer.renderers.ShapeRenderer;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.ui.LabelImpl;
import com.fs.starfarer.util.InputEvent;
import com.fs.starfarer.util.InputEventList;
import github.kasuminova.ssoptimizer.util.window.ImeCandidateState;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

import java.awt.Color;
import java.util.List;

/**
 * 复用 Starsector 原版船插/悬浮卡全息细线框（{@code ui_border1b}）、原版色板与切角按钮风格的输入法候选框渲染器。
 *
 * <p>在每帧 {@code BaseGameState} / {@code CombatState} 渲染结束后于全屏顶层 UI 投影中绘制（临时禁用 Scissor 裁切），
 * 保证候选框不被滚动面板、弹窗或 Wayland 真全屏图层遮挡，并支持鼠标点击选词与滚轮/按钮翻页。</p>
 */
final class ImeCandidatePanelRenderer {
    private static final Logger LOGGER = Logger.getLogger(ImeCandidatePanelRenderer.class);

    private static final String TOOLTIP_BORDER_SPRITE = "ui_border1b";
    private static final int GL_CLAMP_TO_EDGE = 0x812F;
    private static final float BACKDROP_BLACK_ALPHA = 0.88f;
    private static final float BUTTON_CUT_SIZE = 4.0f;
    private static final float LABEL_TEXT_GAP = 4.0f;

    private HoloBracketBorderSprites borderSprites;
    private BitmapFont cachedFont;
    private BitmapFontRenderer textRenderer;
    private boolean warnedDefaultFontMissing;

    private volatile ImeCandidateLayout.LayoutResult lastLayout;
    private volatile ImeCandidateState lastState = ImeCandidateState.EMPTY;

    void render() {
        final ImeCoordinator coordinator = ImeCoordinator.getInstance();
        final TextFieldAPI focused = coordinator.focusedTextField();
        if (focused == null || !coordinator.shouldCaptureImeInput()) {
            clearActiveLayout();
            return;
        }
        final ImeCandidateState state = coordinator.currentCandidateState();
        if (state == null || !state.isPanelVisible()) {
            clearActiveLayout();
            return;
        }

        final LabelAPI labelApi = focused.getTextLabelAPI();
        if (!(labelApi instanceof LabelImpl labelImpl)) {
            clearActiveLayout();
            return;
        }
        final BitmapFontRenderer sourceRenderer = labelImpl.getRenderer();
        if (sourceRenderer == null || sourceRenderer.getFont() == null) {
            clearActiveLayout();
            return;
        }

        final PositionAPI fieldPos = focused.getPosition();
        final PositionAPI labelPos = labelApi.getPosition();
        if (!ImeCaretLocator.hasValidLayout(fieldPos)) {
            clearActiveLayout();
            return;
        }

        final float[] uiSize = resolveUiDimensions();
        if (uiSize[0] <= 0.0f || uiSize[1] <= 0.0f) {
            clearActiveLayout();
            return;
        }

        final BitmapFontRenderer renderer = acquireRenderer(sourceRenderer);
        if (renderer == null) {
            clearActiveLayout();
            return;
        }
        final float lineHeight = resolveLineHeight(renderer);

        final String committed = focused.getText() != null ? focused.getText() : "";
        float committedWidth = 0.0f;
        if (!committed.isEmpty()) {
            final float measured = labelApi.computeTextWidth(committed);
            if (Float.isFinite(measured) && measured > 0.0f) {
                committedWidth = measured;
            }
        }
        final float anchorX = (ImeCaretLocator.hasValidLayout(labelPos) ? labelPos.getX() : fieldPos.getX())
                + committedWidth;
        final float anchorBottomY = fieldPos.getY();
        final float anchorTopY = fieldPos.getY() + fieldPos.getHeight();

        final String headerText = state.auxUp();
        final String footerText = state.auxDown();
        final float headerWidth = headerText.isEmpty() ? 0.0f : measureTextWidth(renderer, headerText);
        final float footerWidth = footerText.isEmpty() ? 0.0f : measureTextWidth(renderer, footerText);

        final List<String> candidates = state.candidates();
        final int count = candidates.size();
        final float[] labelWidths = new float[count];
        final float[] itemWidths = new float[count];
        for (int i = 0; i < count; i++) {
            final String label = state.labelAt(i);
            final String word = candidates.get(i);
            final float lw = measureTextWidth(renderer, label);
            final float ww = measureTextWidth(renderer, word);
            labelWidths[i] = lw;
            itemWidths[i] = lw + LABEL_TEXT_GAP + ww;
        }

        final boolean showPaging = state.hasPrev() || state.hasNext();
        final ImeCandidateLayout.LayoutResult layout = ImeCandidateLayout.compute(
                anchorX,
                anchorBottomY,
                anchorTopY,
                uiSize[0],
                uiSize[1],
                headerWidth,
                footerWidth,
                itemWidths,
                lineHeight,
                state.vertical(),
                showPaging
        );
        lastLayout = layout;
        lastState = state;

        try {
            RenderStateUtils.beginFullScreenOverlay(uiSize[0], uiSize[1], 1000.0f);
            try {
                // beginFullScreenOverlay 已压栈 GL_ENABLE_BIT，endScreenOverlay 弹出时自动恢复原裁切状态。
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
                drawPanel(renderer, state, layout, labelWidths, lineHeight);
            } finally {
                RenderStateUtils.endScreenOverlay();
            }
        } catch (RuntimeException e) {
            LOGGER.warn("[SSOptimizer] 绘制输入法候选框失败", e);
        }
    }

    void handleMouseEvents(final InputEventList events) {
        final ImeCandidateLayout.LayoutResult layout = lastLayout;
        final ImeCandidateState state = lastState;
        if (events == null || layout == null || state == null || !state.isPanelVisible()) {
            return;
        }
        final ImeCoordinator coordinator = ImeCoordinator.getInstance();
        for (final InputEvent event : events) {
            if (event == null || event.isConsumed() || !event.isMouseEvent()) {
                continue;
            }
            final float mx = event.getX();
            final float my = event.getY();
            final ImeCandidateLayout.HitResult hit = layout.hitTest(mx, my);
            if (hit.kind() == ImeCandidateLayout.HitKind.MISS) {
                continue;
            }
            if (event.isMouseScrollEvent()) {
                event.consume();
                if (event.getEventValue() > 0 && state.hasPrev()) {
                    coordinator.prevPage();
                } else if (event.getEventValue() < 0 && state.hasNext()) {
                    coordinator.nextPage();
                }
                continue;
            }
            if (event.isLMBDownEvent()) {
                event.consume();
                switch (hit.kind()) {
                    case CANDIDATE -> coordinator.selectCandidate(hit.candidateIndex());
                    case PREV_PAGE -> {
                        if (state.hasPrev()) {
                            coordinator.prevPage();
                        }
                    }
                    case NEXT_PAGE -> {
                        if (state.hasNext()) {
                            coordinator.nextPage();
                        }
                    }
                    default -> {
                    }
                }
            } else if (event.isLMBUpEvent()) {
                event.consume();
            }
        }
    }

    void clearActiveLayout() {
        lastLayout = null;
        lastState = ImeCandidateState.EMPTY;
    }

    private void drawPanel(final BitmapFontRenderer renderer,
                           final ImeCandidateState state,
                           final ImeCandidateLayout.LayoutResult layout,
                           final float[] labelWidths,
                           final float lineHeight) {
        final ImeCandidateLayout.Rect panel = layout.panelRect();
        final Color buttonBgDark = UISettingsColors.buttonBgDark;
        final Color buttonText = UISettingsColors.buttonText;
        final Color highlightGold = UISettingsColors.buttonShortcut;
        final Color standardText = UISettingsColors.standardTextColor;
        final Color grayText = UISettingsColors.textGrayColor;
        final Color dividerColor = RenderStateUtils.setAlpha(buttonBgDark, 175);
        final Color disabledButtonFill = RenderStateUtils.scaleAlpha(buttonBgDark, 0.4f);

        // 沿用原版 StandardTooltipV2 黑色半透明底板，紧贴左右 ui_border1b 全息细线框。
        ShapeRenderer.drawRectStandard(
                panel.x() + 1.0f,
                panel.y() + 1.0f,
                Math.max(0.0f, panel.width() - 2.0f),
                Math.max(0.0f, panel.height() - 2.0f),
                Color.BLACK,
                BACKDROP_BLACK_ALPHA
        );

        final float textLeft = panel.x() + ImeCandidateLayout.PANEL_PAD_X;
        final float dividerWidth = Math.max(0.0f, panel.width() - ImeCandidateLayout.PANEL_PAD_X * 2.0f);
        if (layout.hasHeader()) {
            drawText(renderer, state.auxUp(), textLeft, layout.headerBaselineY(), buttonText);
            if (layout.headerDividerY() > 0.0f) {
                ShapeRenderer.drawRectStandard(
                        textLeft, layout.headerDividerY(), dividerWidth, 1.0f, dividerColor, 1.0f
                );
            }
        }

        final List<String> candidates = state.candidates();
        final ImeCandidateLayout.Rect[] itemRects = layout.itemRects();
        for (int i = 0; i < itemRects.length && i < candidates.size(); i++) {
            final ImeCandidateLayout.Rect rect = itemRects[i];
            final boolean selected = i == state.selectedIndex();
            final float textY = rect.y() + ImeCandidateLayout.ITEM_PAD_Y;
            final float labelX = rect.x() + ImeCandidateLayout.ITEM_PAD_X;
            final String label = state.labelAt(i);
            drawText(renderer, label, labelX, textY, grayText);
            drawText(renderer, candidates.get(i), labelX + labelWidths[i] + LABEL_TEXT_GAP, textY,
                    selected ? highlightGold : standardText);
        }

        if (layout.prevButtonRect() != null) {
            drawCutPagingButton(
                    renderer, layout.prevButtonRect(), "<", state.hasPrev(),
                    lineHeight, buttonBgDark, disabledButtonFill, buttonText, grayText
            );
        }
        if (layout.nextButtonRect() != null) {
            drawCutPagingButton(
                    renderer, layout.nextButtonRect(), ">", state.hasNext(),
                    lineHeight, buttonBgDark, disabledButtonFill, buttonText, grayText
            );
        }

        if (layout.hasFooter()) {
            if (layout.footerDividerY() > 0.0f) {
                ShapeRenderer.drawRectStandard(
                        textLeft, layout.footerDividerY(), dividerWidth, 1.0f, dividerColor, 1.0f
                );
            }
            drawText(renderer, state.auxDown(), textLeft, layout.footerBaselineY(), buttonText);
        }

        acquireBorderSprites().render(panel.x(), panel.y(), panel.width(), panel.height(), 1.0f);
    }

    private void drawCutPagingButton(final BitmapFontRenderer renderer,
                                     final ImeCandidateLayout.Rect rect,
                                     final String glyph,
                                     final boolean enabled,
                                     final float lineHeight,
                                     final Color activeFill,
                                     final Color disabledFill,
                                     final Color activeGlyph,
                                     final Color inactiveGlyph) {
        drawCutCornerQuad(rect.x(), rect.y(), rect.width(), rect.height(), BUTTON_CUT_SIZE,
                enabled ? activeFill : disabledFill);
        final float gw = measureTextWidth(renderer, glyph);
        final float gx = rect.x() + (rect.width() - gw) * 0.5f;
        final float gy = rect.y() + (rect.height() - lineHeight) * 0.5f;
        drawText(renderer, glyph, gx, gy, enabled ? activeGlyph : inactiveGlyph);
    }

    /** 绘制与原版 {@code CutStyle.TL_BR} 一致的左上/右下 45° 切角按钮填充。 */
    private static void drawCutCornerQuad(final float x,
                                          final float y,
                                          final float width,
                                          final float height,
                                          final float cutSize,
                                          final Color color) {
        final float cut = Math.max(0.0f, Math.min(cutSize, Math.min(width, height) * 0.45f));
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4ub(
                (byte) color.getRed(),
                (byte) color.getGreen(),
                (byte) color.getBlue(),
                (byte) color.getAlpha()
        );
        GL11.glBegin(GL11.GL_POLYGON);
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x + width - cut, y);
        GL11.glVertex2f(x + width, y + cut);
        GL11.glVertex2f(x + width, y + height);
        GL11.glVertex2f(x + cut, y + height);
        GL11.glVertex2f(x, y + height - cut);
        GL11.glEnd();
        GL11.glDisable(GL11.GL_BLEND);
    }

    private HoloBracketBorderSprites acquireBorderSprites() {
        if (borderSprites == null) {
            borderSprites = HoloBracketBorderSprites.load(TOOLTIP_BORDER_SPRITE);
        }
        return borderSprites;
    }

    /**
     * 复用原版船插/悬浮提示卡的 {@code ui_border1b_*} 左右对称全息细线框贴图，
     * 对上下端帽设置 {@code GL_CLAMP_TO_EDGE} 防止 HiDPI 下水平渐隐端线发生卷绕漏像素。
     */
    private static final class HoloBracketBorderSprites {
        private final Sprite westTop;
        private final Sprite westMid;
        private final Sprite westBot;
        private final Sprite eastTop;
        private final Sprite eastMid;
        private final Sprite eastBot;
        private final float capWidth;
        private final float capHeight;

        private HoloBracketBorderSprites(final Sprite westTop,
                                         final Sprite westMid,
                                         final Sprite westBot,
                                         final Sprite eastTop,
                                         final Sprite eastMid,
                                         final Sprite eastBot) {
            this.westTop = westTop;
            this.westMid = westMid;
            this.westBot = westBot;
            this.eastTop = eastTop;
            this.eastMid = eastMid;
            this.eastBot = eastBot;
            this.capWidth = westTop.getWidth();
            this.capHeight = westTop.getHeight();
        }

        static HoloBracketBorderSprites load(final String prefix) {
            final Sprite westTop = loadCap(prefix + "_w_top");
            final Sprite westMid = loadVerticalEdge(prefix + "_w");
            final Sprite westBot = loadCap(prefix + "_w_bot");
            final Sprite eastTop = loadCap(prefix + "_e_top");
            final Sprite eastMid = loadVerticalEdge(prefix + "_e");
            final Sprite eastBot = loadCap(prefix + "_e_bot");
            return new HoloBracketBorderSprites(westTop, westMid, westBot, eastTop, eastMid, eastBot);
        }

        void render(final float x, final float y, final float width, final float height, final float alpha) {
            final float innerH = Math.max(0.0f, height - capHeight * 2.0f);
            final float scaleY = innerH / capHeight;
            final float eastX = x + width - capWidth;
            final float topY = y + height - capHeight;

            westTop.setAlphaMult(alpha);
            westMid.setAlphaMult(alpha);
            westBot.setAlphaMult(alpha);
            eastTop.setAlphaMult(alpha);
            eastMid.setAlphaMult(alpha);
            eastBot.setAlphaMult(alpha);

            westBot.render(x, y);
            westTop.render(x, topY);
            eastBot.render(eastX, y);
            eastTop.render(eastX, topY);

            if (scaleY > 0.0f) {
                westMid.renderRegion(x, y + capHeight, 0.0f, 0.0f, 1.0f, scaleY);
                eastMid.renderRegion(eastX, y + capHeight, 0.0f, 0.0f, 1.0f, scaleY);
            }
        }

        private static Sprite loadCap(final String spriteKey) {
            final Sprite sprite = StarfarerSettings.getSpriteStrict("ui", spriteKey);
            sprite.setTexClamp(true);
            applyWrapMode(sprite, GL_CLAMP_TO_EDGE, GL_CLAMP_TO_EDGE);
            return sprite;
        }

        private static Sprite loadVerticalEdge(final String spriteKey) {
            final Sprite sprite = StarfarerSettings.getSpriteStrict("ui", spriteKey);
            applyWrapMode(sprite, GL_CLAMP_TO_EDGE, GL11.GL_REPEAT);
            return sprite;
        }

        private static void applyWrapMode(final Sprite sprite, final int wrapS, final int wrapT) {
            final TextureObject texture = sprite.getTexture();
            if (texture == null) {
                return;
            }
            texture.bind();
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, wrapS);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, wrapT);
        }
    }

    private static void drawText(final BitmapFontRenderer renderer,
                                 final String text,
                                 final float x,
                                 final float y,
                                 final Color color) {
        if (text == null || text.isEmpty()) {
            return;
        }
        renderer.setTextColor(color);
        renderer.setAlpha(1.0f);
        renderer.setText(text);
        renderer.drawTextBottomLeft(x, y);
    }

    private static float measureTextWidth(final BitmapFontRenderer renderer, final String text) {
        if (text == null || text.isEmpty()) {
            return 0.0f;
        }
        final float w = renderer.getTextWidth(text);
        return Float.isFinite(w) && w > 0.0f ? w : 0.0f;
    }

    private static float resolveLineHeight(final BitmapFontRenderer renderer) {
        final float fontLine = renderer.getFontLineHeight();
        if (Float.isFinite(fontLine) && fontLine > 0.0f) {
            return fontLine;
        }
        return 15.0f;
    }

    private static float[] resolveUiDimensions() {
        final SettingsAPI settings = Global.getSettings();
        if (settings != null) {
            final float w = settings.getScreenWidth();
            final float h = settings.getScreenHeight();
            if (Float.isFinite(w) && w > 0.0f && Float.isFinite(h) && h > 0.0f) {
                return new float[]{w, h};
            }
        }
        return new float[]{Math.max(0, Display.getWidth()), Math.max(0, Display.getHeight())};
    }

    private BitmapFontRenderer acquireRenderer(final BitmapFontRenderer fallbackSource) {
        BitmapFont font = resolveGlobalUiBodyFont();
        if (font == null) {
            if (!warnedDefaultFontMissing) {
                warnedDefaultFontMissing = true;
                LOGGER.warn("[SSOptimizer] 无法获取全局正文 UI 字体 " + StarfarerSettings.defaultFont
                        + "，输入法候选框回退至当前输入框字体");
            }
            font = fallbackSource.getFont();
        }
        if (font == null) {
            return null;
        }
        if (textRenderer == null || cachedFont != font) {
            textRenderer = new BitmapFontRenderer(font);
            textRenderer.setShadowEnabled(true);
            cachedFont = font;
        }
        return textRenderer;
    }

    private static BitmapFont resolveGlobalUiBodyFont() {
        final String defaultFontPath = StarfarerSettings.defaultFont;
        if (defaultFontPath == null || defaultFontPath.isBlank()) {
            return null;
        }
        return BitmapFontManager.getFont(defaultFontPath);
    }
}

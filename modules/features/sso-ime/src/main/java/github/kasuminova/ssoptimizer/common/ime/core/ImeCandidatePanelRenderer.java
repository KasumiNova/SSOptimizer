package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import com.fs.graphics.font.BitmapFont;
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
 * 复用 Starsector 原版 TriPad 面板边框（{@code ui_border1}）与官方 UI 蓝色色板的输入法候选框渲染与交互处理器。
 *
 * <p>在每帧 {@code BaseGameState} / {@code CombatState} 渲染结束后于全屏顶层 UI 投影中绘制（临时禁用 Scissor 裁切），
 * 保证候选框不被滚动面板、弹窗或 Wayland 真全屏图层遮挡，并支持鼠标点击选词与滚轮/按钮翻页。</p>
 */
final class ImeCandidatePanelRenderer {
    private static final Logger LOGGER = Logger.getLogger(ImeCandidatePanelRenderer.class);

    private static final String TRIPAD_BORDER_SPRITE = "ui_border1";
    private static final int GL_CLAMP_TO_EDGE = 0x812F;
    /** 略大于 4px 外斜角宽度，保证深色底板完全收进 8px 圆角金属外框内部不溢出。 */
    private static final float BG_INSET = 4.0f;
    private static final float BACKDROP_BLACK_ALPHA = 0.88f;
    private static final float SELECTED_ADDITIVE_ALPHA = 0.14f;
    private static final float LABEL_TEXT_GAP = 4.0f;

    private TriPadBorderSprites borderSprites;
    private BitmapFont cachedFont;
    private float cachedFontSize = -1.0f;
    private BitmapFontRenderer textRenderer;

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
        final float lineHeight = resolveLineHeight(renderer, labelPos);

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
        final Color buttonBg = UISettingsColors.buttonBg;
        final Color buttonText = UISettingsColors.buttonText;
        final Color selectedText = RenderStateUtils.blendColors(buttonText, Color.WHITE, 0.5f);
        final Color standardText = UISettingsColors.standardTextColor;
        final Color disabledText = UISettingsColors.textGrayColor;

        // 内部底色遵循原版 HoloPanel + TextFieldImpl 配色：黑色衬底叠加低亮度 buttonBgDark。
        final float bgX = panel.x() + BG_INSET;
        final float bgY = panel.y() + BG_INSET;
        final float bgW = Math.max(0.0f, panel.width() - BG_INSET * 2.0f);
        final float bgH = Math.max(0.0f, panel.height() - BG_INSET * 2.0f);
        final Color panelTint = RenderStateUtils.setAlpha(RenderStateUtils.scaleColor(buttonBgDark, 0.32f), 190);
        final Color dividerColor = RenderStateUtils.setAlpha(buttonBgDark, 185);
        final Color subtleBorder = RenderStateUtils.setAlpha(buttonBgDark, 210);
        final Color pagingFill = RenderStateUtils.scaleAlpha(buttonBgDark, 0.55f);

        ShapeRenderer.drawRectStandard(bgX, bgY, bgW, bgH, Color.BLACK, BACKDROP_BLACK_ALPHA);
        ShapeRenderer.drawRectStandard(bgX, bgY, bgW, bgH, panelTint, 1.0f);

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
            if (selected) {
                // 复用原版 StandardButtonRenderer 选中配色：原生 buttonBgDark 底色叠加轻度 buttonText 加法提亮。
                ShapeRenderer.drawRectStandard(rect.x(), rect.y(), rect.width(), rect.height(), buttonBgDark, 1.0f);
                ShapeRenderer.drawRectAdditive(
                        rect.x(), rect.y(), rect.width(), rect.height(), buttonText, SELECTED_ADDITIVE_ALPHA
                );
                ShapeRenderer.drawRectBorder(rect.x(), rect.y(), rect.width(), rect.height(), 1.0f, subtleBorder, 1.0f);
            }
            final float textY = rect.y() + ImeCandidateLayout.ITEM_PAD_Y;
            final float labelX = rect.x() + ImeCandidateLayout.ITEM_PAD_X;
            final String label = state.labelAt(i);
            drawText(renderer, label, labelX, textY, selected ? buttonBg : buttonText);
            drawText(renderer, candidates.get(i), labelX + labelWidths[i] + LABEL_TEXT_GAP, textY,
                    selected ? selectedText : standardText);
        }

        if (layout.prevButtonRect() != null) {
            drawPagingButton(
                    renderer, layout.prevButtonRect(), "<", state.hasPrev(),
                    lineHeight, pagingFill, subtleBorder, buttonText, disabledText
            );
        }
        if (layout.nextButtonRect() != null) {
            drawPagingButton(
                    renderer, layout.nextButtonRect(), ">", state.hasNext(),
                    lineHeight, pagingFill, subtleBorder, buttonText, disabledText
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

    private void drawPagingButton(final BitmapFontRenderer renderer,
                                  final ImeCandidateLayout.Rect rect,
                                  final String glyph,
                                  final boolean enabled,
                                  final float lineHeight,
                                  final Color bgColor,
                                  final Color borderColor,
                                  final Color activeColor,
                                  final Color inactiveColor) {
        ShapeRenderer.drawRectStandard(rect.x(), rect.y(), rect.width(), rect.height(), bgColor, 1.0f);
        ShapeRenderer.drawRectBorder(rect.x(), rect.y(), rect.width(), rect.height(), 1.0f, borderColor, 1.0f);
        final float gw = measureTextWidth(renderer, glyph);
        final float gx = rect.x() + (rect.width() - gw) * 0.5f;
        final float gy = rect.y() + (rect.height() - lineHeight) * 0.5f;
        drawText(renderer, glyph, gx, gy, enabled ? activeColor : inactiveColor);
    }

    private TriPadBorderSprites acquireBorderSprites() {
        if (borderSprites == null) {
            borderSprites = TriPadBorderSprites.load(TRIPAD_BORDER_SPRITE);
        }
        return borderSprites;
    }

    /**
     * 复用原版 {@code ui_border1_*} 九宫格贴图并按方向配置 {@code GL_CLAMP_TO_EDGE}，
     * 消除原版 {@code PanelBorderRenderer} 在 HiDPI 下因 {@code GL_REPEAT} 引起的四角接缝漏像素与边线卷绕。
     */
    private static final class TriPadBorderSprites {
        private final Sprite botLeft;
        private final Sprite botRight;
        private final Sprite topLeft;
        private final Sprite topRight;
        private final Sprite left;
        private final Sprite right;
        private final Sprite top;
        private final Sprite bot;
        private final float cornerSize;

        private TriPadBorderSprites(final Sprite botLeft,
                                    final Sprite botRight,
                                    final Sprite topLeft,
                                    final Sprite topRight,
                                    final Sprite left,
                                    final Sprite right,
                                    final Sprite top,
                                    final Sprite bot) {
            this.botLeft = botLeft;
            this.botRight = botRight;
            this.topLeft = topLeft;
            this.topRight = topRight;
            this.left = left;
            this.right = right;
            this.top = top;
            this.bot = bot;
            this.cornerSize = botLeft.getWidth();
        }

        static TriPadBorderSprites load(final String prefix) {
            final Sprite botLeft = loadCorner(prefix + "_bot_left");
            final Sprite botRight = loadCorner(prefix + "_bot_right");
            final Sprite topLeft = loadCorner(prefix + "_top_left");
            final Sprite topRight = loadCorner(prefix + "_top_right");
            final Sprite left = loadEdge(prefix + "_left", GL_CLAMP_TO_EDGE, GL11.GL_REPEAT);
            final Sprite right = loadEdge(prefix + "_right", GL_CLAMP_TO_EDGE, GL11.GL_REPEAT);
            final Sprite top = loadEdge(prefix + "_top", GL11.GL_REPEAT, GL_CLAMP_TO_EDGE);
            final Sprite bot = loadEdge(prefix + "_bot", GL11.GL_REPEAT, GL_CLAMP_TO_EDGE);
            return new TriPadBorderSprites(botLeft, botRight, topLeft, topRight, left, right, top, bot);
        }

        void render(final float x, final float y, final float width, final float height, final float alpha) {
            final float innerW = Math.max(0.0f, width - cornerSize * 2.0f);
            final float innerH = Math.max(0.0f, height - cornerSize * 2.0f);
            final float scaleX = innerW / cornerSize;
            final float scaleY = innerH / cornerSize;

            botLeft.setAlphaMult(alpha);
            botRight.setAlphaMult(alpha);
            topLeft.setAlphaMult(alpha);
            topRight.setAlphaMult(alpha);
            left.setAlphaMult(alpha);
            right.setAlphaMult(alpha);
            top.setAlphaMult(alpha);
            bot.setAlphaMult(alpha);

            botLeft.render(x, y);
            botRight.render(x + width - cornerSize, y);
            topLeft.render(x, y + height - cornerSize);
            topRight.render(x + width - cornerSize, y + height - cornerSize);

            if (scaleY > 0.0f) {
                left.renderRegion(x, y + cornerSize, 0.0f, 0.0f, 1.0f, scaleY);
                right.renderRegion(x + width - cornerSize, y + cornerSize, 0.0f, 0.0f, 1.0f, scaleY);
            }
            if (scaleX > 0.0f) {
                top.renderRegion(x + cornerSize, y + height - cornerSize, 0.0f, 0.0f, scaleX, 1.0f);
                bot.renderRegion(x + cornerSize, y, 0.0f, 0.0f, scaleX, 1.0f);
            }
        }

        private static Sprite loadCorner(final String spriteKey) {
            final Sprite sprite = StarfarerSettings.getSpriteStrict("ui", spriteKey);
            sprite.setTexClamp(true);
            applyWrapMode(sprite, GL_CLAMP_TO_EDGE, GL_CLAMP_TO_EDGE);
            return sprite;
        }

        private static Sprite loadEdge(final String spriteKey, final int wrapS, final int wrapT) {
            final Sprite sprite = StarfarerSettings.getSpriteStrict("ui", spriteKey);
            applyWrapMode(sprite, wrapS, wrapT);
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

    private static float resolveLineHeight(final BitmapFontRenderer renderer, final PositionAPI labelPos) {
        final float fontLine = renderer.getFontLineHeight();
        if (Float.isFinite(fontLine) && fontLine > 0.0f) {
            return fontLine;
        }
        if (ImeCaretLocator.hasValidLayout(labelPos) && labelPos.getHeight() > 0.0f) {
            return labelPos.getHeight();
        }
        return 18.0f;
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

    private BitmapFontRenderer acquireRenderer(final BitmapFontRenderer source) {
        final BitmapFont font = source.getFont();
        final float fontSize = source.getFontSize();
        if (textRenderer == null || cachedFont != font) {
            textRenderer = new BitmapFontRenderer(font);
            textRenderer.setShadowEnabled(true);
            cachedFont = font;
            cachedFontSize = -1.0f;
        }
        if (Float.isFinite(fontSize) && fontSize > 0.0f && Float.compare(cachedFontSize, fontSize) != 0) {
            textRenderer.setFontSize(fontSize);
            cachedFontSize = fontSize;
        }
        return textRenderer;
    }
}

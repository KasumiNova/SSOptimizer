package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.graphics.util.RenderStateUtils;
import com.fs.starfarer.UISettingsColors;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TextFieldAPI;
import com.fs.starfarer.renderers.ShapeRenderer;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.awt.Color;

/**
 * 在聚焦的 {@link TextFieldAPI} 已提交文本右侧绘制输入法预编辑串及下划线，不修改 {@link TextFieldAPI#getText()}。
 */
final class ImePreeditOverlayRenderer {

    private static final Logger LOGGER = Logger.getLogger(ImePreeditOverlayRenderer.class);

    private static final float UNDERLINE_HEIGHT = 1.5f;
    private static final float BG_PAD_X         = 2.0f;
    private static final float BG_PAD_Y         = 1.0f;

    private @Nullable BitmapFont         cachedFont;
    private @Nullable BitmapFontRenderer cachedRenderer;

    private float  cachedFontSize = -1.0f;
    private String cachedText     = "";

    void render(final @Nullable TextFieldAPI textField, final float alphaMult) {
        if (textField == null || alphaMult <= 0.0f) {
            return;
        }
        final String preedit = ImeCoordinator.getInstance().currentPreeditFor(textField);
        if (preedit.isEmpty()) {
            return;
        }
        final LabelAPI labelApi = textField.getTextLabelAPI();
        final BitmapFontRenderer sourceRenderer = ImeTextRenderSupport.resolveSourceRenderer(labelApi);
        if (labelApi == null || sourceRenderer == null) {
            return;
        }
        final PositionAPI labelPos = labelApi.getPosition();
        if (!ImeCaretLocator.hasValidLayout(labelPos)) {
            return;
        }

        final float committedWidth = ImeTextRenderSupport.measureCommittedWidth(textField, labelApi);
        final BitmapFontRenderer renderer = acquireRenderer(sourceRenderer, preedit);
        final float preeditWidth = Math.max(4.0f, renderer.getTextWidth());
        final float lineHeight = ImeTextRenderSupport.resolveLineHeight(renderer, Math.max(12.0f, labelPos.getHeight()));

        final float x = labelPos.getX() + committedWidth;
        final float y = labelPos.getY();

        final Color bgColor = RenderStateUtils.setAlpha(
                RenderStateUtils.scaleColor(UISettingsColors.buttonBgDark, 0.55f), 230);
        final Color underlineColor = RenderStateUtils.setAlpha(UISettingsColors.buttonBg, 225);

        try {
            ShapeRenderer.drawRectStandard(
                    x - BG_PAD_X, y - BG_PAD_Y,
                    preeditWidth + BG_PAD_X * 2.0f, lineHeight + BG_PAD_Y * 2.0f,
                    bgColor, alphaMult);
            ShapeRenderer.drawRectStandard(
                    x, y - 1.0f, preeditWidth, UNDERLINE_HEIGHT, underlineColor, alphaMult);
            renderer.setTextColor(UISettingsColors.tooltipTitleAndLightHighlightColor);
            renderer.setAlpha(alphaMult);
            renderer.drawTextBottomLeft(x, y);
        } catch (RuntimeException e) {
            LOGGER.warn("[SSOptimizer] 绘制输入法预编辑文本失败", e);
        }
    }

    private BitmapFontRenderer acquireRenderer(final BitmapFontRenderer source, final String preedit) {
        final BitmapFont font = source.getFont();
        final float fontSize = source.getFontSize();
        BitmapFontRenderer renderer = cachedRenderer;
        if (renderer == null || cachedFont != font) {
            renderer = ImeTextRenderSupport.createTextRenderer(font);
            renderer.setTextColor(UISettingsColors.tooltipTitleAndLightHighlightColor);
            cachedRenderer = renderer;
            cachedFont = font;
            cachedFontSize = -1.0f;
            cachedText = "";
        }
        if (Float.isFinite(fontSize) && fontSize > 0.0f && Float.compare(cachedFontSize, fontSize) != 0) {
            renderer.setFontSize(fontSize);
            cachedFontSize = fontSize;
        }
        if (!preedit.equals(cachedText)) {
            renderer.setText(preedit);
            cachedText = preedit;
        }
        return renderer;
    }

}

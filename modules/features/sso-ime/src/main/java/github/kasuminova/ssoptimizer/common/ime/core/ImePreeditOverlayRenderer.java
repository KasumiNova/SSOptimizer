package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.graphics.util.RenderStateUtils;
import com.fs.starfarer.UISettingsColors;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TextFieldAPI;
import com.fs.starfarer.renderers.ShapeRenderer;
import com.fs.starfarer.ui.LabelImpl;
import org.apache.log4j.Logger;

import java.awt.Color;

/**
 * 在聚焦的 {@link TextFieldAPI} 当前已提交文本右侧内嵌绘制输入法预编辑串（例如拼音组合文本）及下划线。
 *
 * <p>绘制过程不修改 {@link TextFieldAPI#getText()}，避免未提交的预编辑拼音污染游戏或模组的文本监听与搜索过滤逻辑。</p>
 */
final class ImePreeditOverlayRenderer {
    private static final Logger LOGGER = Logger.getLogger(ImePreeditOverlayRenderer.class);

    private static final float UNDERLINE_HEIGHT = 1.5f;
    private static final float BG_PAD_X = 2.0f;
    private static final float BG_PAD_Y = 1.0f;

    private BitmapFont cachedFont;
    private float cachedFontSize = -1.0f;
    private String cachedText = "";
    private BitmapFontRenderer cachedRenderer;

    void render(final TextFieldAPI textField, final float alphaMult) {
        if (textField == null || alphaMult <= 0.0f) {
            return;
        }
        final String preedit = ImeCoordinator.getInstance().currentPreeditFor(textField);
        if (preedit.isEmpty()) {
            return;
        }
        final LabelAPI labelApi = textField.getTextLabelAPI();
        if (!(labelApi instanceof LabelImpl labelImpl)) {
            return;
        }
        final BitmapFontRenderer sourceRenderer = labelImpl.getRenderer();
        if (sourceRenderer == null || sourceRenderer.getFont() == null) {
            return;
        }
        final PositionAPI labelPos = labelApi.getPosition();
        if (!ImeCaretLocator.hasValidLayout(labelPos)) {
            return;
        }

        final String committed = textField.getText() != null ? textField.getText() : "";
        float committedWidth = 0.0f;
        if (!committed.isEmpty()) {
            final float measured = labelApi.computeTextWidth(committed);
            if (Float.isFinite(measured) && measured > 0.0f) {
                committedWidth = measured;
            }
        }

        final BitmapFontRenderer renderer = acquireRenderer(sourceRenderer, preedit);
        final float preeditWidth = Math.max(4.0f, renderer.getTextWidth());
        float lineHeight = renderer.getFontLineHeight();
        if (!Float.isFinite(lineHeight) || lineHeight <= 0.0f) {
            lineHeight = Math.max(12.0f, labelPos.getHeight());
        }

        final float x = labelPos.getX() + committedWidth;
        final float y = labelPos.getY();

        final Color bgColor = RenderStateUtils.setAlpha(
                RenderStateUtils.scaleColor(UISettingsColors.buttonBgDark, 0.55f), 230);
        final Color underlineColor = RenderStateUtils.setAlpha(UISettingsColors.buttonBg, 225);

        try {
            ShapeRenderer.drawRectStandard(
                    x - BG_PAD_X,
                    y - BG_PAD_Y,
                    preeditWidth + BG_PAD_X * 2.0f,
                    lineHeight + BG_PAD_Y * 2.0f,
                    bgColor,
                    alphaMult
            );
            ShapeRenderer.drawRectStandard(
                    x,
                    y - 1.0f,
                    preeditWidth,
                    UNDERLINE_HEIGHT,
                    underlineColor,
                    alphaMult
            );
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
        if (cachedRenderer == null || cachedFont != font) {
            cachedRenderer = new BitmapFontRenderer(font);
            cachedRenderer.setTextColor(UISettingsColors.tooltipTitleAndLightHighlightColor);
            cachedRenderer.setShadowEnabled(true);
            cachedFont = font;
            cachedFontSize = -1.0f;
            cachedText = "";
        }
        if (Float.isFinite(fontSize) && fontSize > 0.0f && Float.compare(cachedFontSize, fontSize) != 0) {
            cachedRenderer.setFontSize(fontSize);
            cachedFontSize = fontSize;
        }
        if (!preedit.equals(cachedText)) {
            cachedRenderer.setText(preedit);
            cachedText = preedit;
        }
        return cachedRenderer;
    }
}

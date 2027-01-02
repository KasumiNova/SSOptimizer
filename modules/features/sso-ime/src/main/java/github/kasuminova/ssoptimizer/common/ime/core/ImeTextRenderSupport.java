package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.TextFieldAPI;
import com.fs.starfarer.ui.LabelImpl;
import org.jspecify.annotations.Nullable;

import java.awt.Color;

final class ImeTextRenderSupport {

    private ImeTextRenderSupport() {
    }

    static @Nullable BitmapFontRenderer resolveSourceRenderer(final @Nullable LabelAPI labelApi) {
        if (!(labelApi instanceof LabelImpl labelImpl)) {
            return null;
        }
        final BitmapFontRenderer renderer = labelImpl.getRenderer();
        return renderer != null && renderer.getFont() != null ? renderer : null;
    }

    static float measureCommittedWidth(final TextFieldAPI textField, final @Nullable LabelAPI labelApi) {
        final String committed = textField.getText();
        if (committed == null || committed.isEmpty() || labelApi == null) {
            return 0.0f;
        }
        final float measured = labelApi.computeTextWidth(committed);
        return Float.isFinite(measured) && measured > 0.0f ? measured : 0.0f;
    }

    static float measureTextWidth(final BitmapFontRenderer renderer, final @Nullable String text) {
        if (text == null || text.isEmpty()) {
            return 0.0f;
        }
        final float width = renderer.getTextWidth(text);
        return Float.isFinite(width) && width > 0.0f ? width : 0.0f;
    }

    static float resolveLineHeight(final BitmapFontRenderer renderer, final float fallback) {
        final float fontLine = renderer.getFontLineHeight();
        return Float.isFinite(fontLine) && fontLine > 0.0f ? fontLine : fallback;
    }

    static BitmapFontRenderer createTextRenderer(final BitmapFont font) {
        final BitmapFontRenderer renderer = new BitmapFontRenderer(font);
        renderer.setShadowEnabled(true);
        return renderer;
    }

    static void drawText(final BitmapFontRenderer renderer,
                         final @Nullable String text,
                         final float x,
                         final float y,
                         final Color color,
                         final float alpha) {
        if (text == null || text.isEmpty()) {
            return;
        }
        renderer.setTextColor(color);
        renderer.setAlpha(alpha);
        renderer.setText(text);
        renderer.drawTextBottomLeft(x, y);
    }

}

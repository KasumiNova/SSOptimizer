package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import com.fs.graphics.Sprite;
import com.fs.graphics.font.BitmapFont;
import com.fs.graphics.font.BitmapFontManager;
import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.graphics.util.RenderStateUtils;
import com.fs.starfarer.UISettingsColors;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.settings.StarfarerSettings;
import github.kasuminova.flare2d.bridge.opengl.mirror.Display;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.ssoptimizer.common.render.atlas.ShipWeaponAtlas;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.awt.Color;

/**
 * 在 BC 纹理后台压缩期间，于游戏窗口正中间顶部绘制原版存档进度条风格的常驻进度指示器。
 * 复用原版 {@code graphics/ui/loading_widget.png} 与 {@code graphics/ui/loading_widget_glow.png} 贴图，
 * 并在进度条下方居中显示压缩进度与预计剩余时间。
 */
public final class TextureCompressionOverlayRenderer {

    private static final Logger LOGGER = Logger.getLogger(TextureCompressionOverlayRenderer.class);

    private static final String PROGRESS_WIDGET_SPRITE_PATH = "graphics/ui/loading_widget.png";
    private static final String PROGRESS_GLOW_SPRITE_PATH   = "graphics/ui/loading_widget_glow.png";

    private static final float BAR_SCALE  = 0.55f;
    private static final float TOP_MARGIN = 12.0f;
    private static final float TEXT_GAP   = 4.0f;

    private static final float PROGRESS_SMOOTH_SPEED = 10.0f;
    private static final float FALLBACK_LINE_HEIGHT  = 15.0f;

    private static @Nullable Sprite progressWidgetSprite;
    private static @Nullable Sprite progressGlowSprite;

    private static float   barWidth;
    private static float   barHeight;
    private static boolean spriteLoadFailed;

    private static @Nullable BitmapFont         cachedFont;
    private static @Nullable BitmapFontRenderer textRenderer;

    private static boolean warnedFontMissing;

    private static boolean wasVisible;
    private static float   displayedProgress;
    private static long    lastFrameNanos;

    private TextureCompressionOverlayRenderer() {
    }

    public static void renderOverlay() {
        if (!TextureCompressionSupport.isEnabled()) {
            resetVisualState();
            return;
        }

        // 游戏进入主循环渲染首帧后，放行启动阶段暂存的延迟预烘焙队列，并排空已压完的图集页原地升级。
        TextureCompressionScheduler.releaseDeferredPrepass();
        ShipWeaponAtlas.drainPendingUpgrades();

        final TextureCompressionProgressTracker.ProgressSnapshot snapshot = TextureCompressionScheduler.progressSnapshot();
        if (!snapshot.visible() || snapshot.alpha() <= 0.001f) {
            resetVisualState();
            return;
        }

        final float[] uiSize = resolveUiDimensions();
        if (uiSize[0] <= 0.0f || uiSize[1] <= 0.0f) {
            return;
        }

        if (!ensureSpritesLoaded()) {
            return;
        }

        final BitmapFontRenderer renderer = acquireTextRenderer();
        if (renderer == null) {
            return;
        }

        final long nowNanos = System.nanoTime();
        final float targetProgress = snapshot.progress();
        if (!wasVisible) {
            displayedProgress = targetProgress;
            wasVisible = true;
        } else {
            final float dtSeconds = lastFrameNanos > 0L
                    ? Math.max(0.0f, Math.min(0.25f, (nowNanos - lastFrameNanos) / 1_000_000_000.0f))
                    : 0.016f;
            if (snapshot.completed()) {
                displayedProgress = 1.0f;
            } else {
                final float lerp = Math.min(1.0f, dtSeconds * PROGRESS_SMOOTH_SPEED);
                displayedProgress += (targetProgress - displayedProgress) * lerp;
                if (Math.abs(targetProgress - displayedProgress) < 0.001f) {
                    displayedProgress = targetProgress;
                }
            }
        }
        lastFrameNanos = nowNanos;

        final String statusText = TextureCompressionProgressTracker.formatStatusText(snapshot);
        final float clampedProgress = Math.max(0.0f, Math.min(1.0f, displayedProgress));
        final float alpha = Math.max(0.0f, Math.min(1.0f, snapshot.alpha()));

        try {
            RenderStateUtils.beginFullScreenOverlay(uiSize[0], uiSize[1], 1000.0f);
            try {
                // beginFullScreenOverlay 已压栈 GL_ENABLE_BIT，endScreenOverlay 弹出时自动恢复原有裁切状态。
                GL11.glDisable(org.lwjgl.opengl.GL11.GL_SCISSOR_TEST);
                drawOverlay(uiSize[0], uiSize[1], clampedProgress, alpha, statusText, snapshot.completed(), renderer);
            } finally {
                RenderStateUtils.endScreenOverlay();
            }
        } catch (RuntimeException e) {
            LOGGER.warn("[SSOptimizer] 绘制 BC 纹理压缩进度条失败", e);
        }
    }

    private static void drawOverlay(final float uiWidth,
                                    final float uiHeight,
                                    final float progress,
                                    final float alpha,
                                    final @Nullable String statusText,
                                    final boolean completed,
                                    final BitmapFontRenderer renderer) {
        final Sprite widgetSprite = progressWidgetSprite;
        final Sprite glowSprite = progressGlowSprite;
        if (widgetSprite == null || glowSprite == null) {
            return;
        }
        final float barX = (float) Math.round((uiWidth - barWidth) * 0.5f);
        final float barY = (float) Math.round(uiHeight - TOP_MARGIN - barHeight);

        widgetSprite.setAlphaMult(alpha);
        widgetSprite.render(barX, barY);

        if (progress > 0.001f) {
            glowSprite.setAlphaMult(alpha);
            glowSprite.renderRegion(barX, barY, 0.0f, 0.0f, progress, 1.0f);
        }

        if (statusText == null || statusText.isEmpty()) {
            return;
        }

        final float textWidth = measureTextWidth(renderer, statusText);
        final float lineHeight = resolveLineHeight(renderer);
        final float textX = (float) Math.round((uiWidth - textWidth) * 0.5f);
        final float textY = (float) Math.round(barY - TEXT_GAP - lineHeight);
        final Color color = completed ? UISettingsColors.buttonText : UISettingsColors.standardTextColor;

        renderer.setTextColor(color);
        renderer.setAlpha(alpha);
        renderer.setText(statusText);
        renderer.drawTextBottomLeft(textX, textY);
    }

    private static boolean ensureSpritesLoaded() {
        if (progressWidgetSprite != null && progressGlowSprite != null) {
            return true;
        }
        if (spriteLoadFailed) {
            return false;
        }
        try {
            final Sprite widget = new Sprite(PROGRESS_WIDGET_SPRITE_PATH);
            final Sprite glow = new Sprite(PROGRESS_GLOW_SPRITE_PATH);
            final float w = Math.max(1.0f, (float) Math.round(widget.getWidth() * BAR_SCALE));
            final float h = Math.max(1.0f, (float) Math.round(widget.getHeight() * BAR_SCALE));
            widget.setSize(w, h);
            glow.setSize(w, h);
            progressWidgetSprite = widget;
            progressGlowSprite = glow;
            barWidth = w;
            barHeight = h;
            return true;
        } catch (RuntimeException e) {
            spriteLoadFailed = true;
            LOGGER.warn("[SSOptimizer] 加载原版进度条贴图失败，禁用 BC 纹理压缩进度条渲染", e);
            return false;
        }
    }

    private static @Nullable BitmapFontRenderer acquireTextRenderer() {
        final String fontPath = StarfarerSettings.defaultFont;
        if (fontPath == null || fontPath.isBlank()) {
            return null;
        }
        final BitmapFont font = BitmapFontManager.getFont(fontPath);
        if (font == null) {
            if (!warnedFontMissing) {
                warnedFontMissing = true;
                LOGGER.warn("[SSOptimizer] 无法获取全局正文 UI 字体 " + fontPath + "，暂缓渲染 BC 纹理压缩进度文本");
            }
            return null;
        }
        BitmapFontRenderer renderer = textRenderer;
        if (renderer == null || cachedFont != font) {
            renderer = new BitmapFontRenderer(font);
            renderer.setBorderEnabled(true);
            textRenderer = renderer;
            cachedFont = font;
        }
        return renderer;
    }

    private static float measureTextWidth(final BitmapFontRenderer renderer, final String text) {
        final float width = renderer.getTextWidth(text);
        return Float.isFinite(width) && width > 0.0f ? width : 0.0f;
    }

    private static float resolveLineHeight(final BitmapFontRenderer renderer) {
        final float fontLine = renderer.getFontLineHeight();
        return Float.isFinite(fontLine) && fontLine > 0.0f ? fontLine : FALLBACK_LINE_HEIGHT;
    }

    private static float[] resolveUiDimensions() {
        final SettingsAPI settings = Global.getSettings();
        if (settings != null) {
            final float w = settings.getScreenWidth();
            final float h = settings.getScreenHeight();
            if (Float.isFinite(w) && w > 0.0f && Float.isFinite(h) && h > 0.0f) {
                return new float[] {w, h};
            }
        }
        return new float[] {Math.max(0, Display.getWidth()), Math.max(0, Display.getHeight())};
    }

    private static void resetVisualState() {
        wasVisible = false;
        displayedProgress = 0.0f;
        lastFrameNanos = 0L;
    }

}

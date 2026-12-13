package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TextFieldAPI;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.Display;

import java.util.function.Supplier;

final class ImeCaretLocator {
    private static final Logger LOGGER = Logger.getLogger(ImeCaretLocator.class);

    private final Supplier<ViewportMetrics> viewportSupplier;

    ImeCaretLocator() {
        this(ImeCaretLocator::readCurrentViewportMetrics);
    }

    ImeCaretLocator(final Supplier<ViewportMetrics> viewportSupplier) {
        this.viewportSupplier = viewportSupplier != null ? viewportSupplier : ImeCaretLocator::readCurrentViewportMetrics;
    }

    ImeCaretRect locate(final TextFieldAPI focused) {
        if (focused == null) {
            return null;
        }

        final PositionAPI fieldPosition = focused.getPosition();
        if (!hasValidLayout(fieldPosition)) {
            return null;
        }

        final ViewportMetrics viewport = readViewportMetrics();
        if (viewport.windowWidth() <= 0 || viewport.windowHeight() <= 0) {
            return null;
        }

        String text = focused.getText();
        if (text == null) {
            text = "";
        }

        float textWidth = 0.0f;
        final LabelAPI label = focused.getTextLabelAPI();
        if (label != null) {
            final float measured = label.computeTextWidth(text);
            if (Float.isFinite(measured) && measured > 0.0f) {
                textWidth = measured;
            }
        }

        final PositionAPI caretPosition = caretPosition(fieldPosition, label);
        final float caretHeight = caretHeight(fieldPosition, label, text);
        final float scaleX = resolveAxisScale(viewport.windowWidth(), viewport.screenWidth(), viewport.screenScale());
        final float scaleY = resolveAxisScale(viewport.windowHeight(), viewport.screenHeight(), viewport.screenScale());

        final int windowWidth = viewport.windowWidth();
        final int windowHeight = viewport.windowHeight();
        final int rawX = Math.round((caretPosition.getX() + textWidth) * scaleX);
        final int rawHeight = Math.max(1, Math.round(caretHeight * scaleY));
        final int clampedHeight = Math.min(rawHeight, windowHeight);
        final int rawY = windowHeight - Math.round((caretPosition.getY() + caretHeight) * scaleY);

        final int clampedX = clamp(rawX, 0, Math.max(0, windowWidth - 1));
        final int clampedY = clamp(rawY, 0, Math.max(0, windowHeight - clampedHeight));
        return new ImeCaretRect(clampedX, clampedY, clampedHeight);
    }

    static float resolveAxisScale(final int windowSize,
                                  final float screenSize,
                                  final float fallbackScale) {
        if (windowSize > 0 && Float.isFinite(screenSize) && screenSize > 0.0f) {
            final float ratio = windowSize / screenSize;
            if (Float.isFinite(ratio) && ratio > 0.0f) {
                return ratio;
            }
        }
        if (Float.isFinite(fallbackScale) && fallbackScale > 0.0f) {
            return fallbackScale;
        }
        return 1.0f;
    }

    static boolean hasValidLayout(final PositionAPI position) {
        if (position == null) {
            return false;
        }
        final float x = position.getX();
        final float y = position.getY();
        final float width = position.getWidth();
        final float height = position.getHeight();
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(width) || !Float.isFinite(height)) {
            return false;
        }
        return width > 0.0f || height > 0.0f || x != 0.0f || y != 0.0f;
    }

    private PositionAPI caretPosition(final PositionAPI fieldPosition,
                                      final LabelAPI label) {
        if (label == null) {
            return fieldPosition;
        }

        final PositionAPI labelPosition = label.getPosition();
        return hasValidLayout(labelPosition) ? labelPosition : fieldPosition;
    }

    private float caretHeight(final PositionAPI fieldPosition,
                              final LabelAPI label,
                              final String text) {
        if (label != null) {
            final PositionAPI labelPosition = label.getPosition();
            if (hasValidLayout(labelPosition) && labelPosition.getHeight() > 0.0f) {
                return labelPosition.getHeight();
            }

            final float textHeight = label.computeTextHeight(text);
            if (Float.isFinite(textHeight) && textHeight > 0.0f) {
                return textHeight;
            }
        }
        final float fieldHeight = fieldPosition.getHeight();
        return Float.isFinite(fieldHeight) && fieldHeight > 0.0f ? fieldHeight : 1.0f;
    }

    private ViewportMetrics readViewportMetrics() {
        try {
            final ViewportMetrics metrics = viewportSupplier.get();
            return metrics != null ? metrics : ViewportMetrics.EMPTY;
        } catch (RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Failed to read viewport metrics for IME caret.", e);
            return ViewportMetrics.EMPTY;
        }
    }

    private static ViewportMetrics readCurrentViewportMetrics() {
        int windowWidth = 0;
        int windowHeight = 0;
        try {
            windowWidth = Math.max(Display.getWidth(), 0);
            windowHeight = Math.max(Display.getHeight(), 0);
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("[SSOptimizer] Failed to read display dimensions for IME caret.", e);
        }

        float screenWidth = 0.0f;
        float screenHeight = 0.0f;
        float screenScale = 1.0f;
        try {
            final SettingsAPI settings = Global.getSettings();
            if (settings != null) {
                screenWidth = settings.getScreenWidth();
                screenHeight = settings.getScreenHeight();
                screenScale = settings.getScreenScaleMult();
            }
        } catch (RuntimeException | LinkageError e) {
            LOGGER.warn("[SSOptimizer] Failed to read game screen metrics for IME caret.", e);
        }

        return new ViewportMetrics(windowWidth, windowHeight, screenWidth, screenHeight, screenScale);
    }

    private static int clamp(final int value, final int min, final int max) {
        return Math.max(min, Math.min(value, max));
    }

    record ViewportMetrics(int windowWidth, int windowHeight, float screenWidth, float screenHeight, float screenScale) {
        static final ViewportMetrics EMPTY = new ViewportMetrics(0, 0, 0.0f, 0.0f, 1.0f);
    }
}

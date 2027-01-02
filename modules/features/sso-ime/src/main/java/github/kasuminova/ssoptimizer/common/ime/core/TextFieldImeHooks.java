package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.starfarer.api.ui.TextFieldAPI;
import com.fs.starfarer.util.InputEvent;
import com.fs.starfarer.util.InputEventList;
import org.jspecify.annotations.Nullable;

public final class TextFieldImeHooks {

    private static final ImePreeditOverlayRenderer PREEDIT_OVERLAY_RENDERER = new ImePreeditOverlayRenderer();
    private static final ImeCandidatePanelRenderer CANDIDATE_PANEL_RENDERER = new ImeCandidatePanelRenderer();

    private TextFieldImeHooks() {
    }

    public static void registerCreatedTextField(final @Nullable TextFieldAPI textField) {
        if (textField != null) {
            ImeCoordinator.getInstance().register(textField);
        }
    }

    public static void onTextFieldFocusGained(final @Nullable TextFieldAPI textField) {
        if (textField != null) {
            ImeCoordinator.getInstance().onFocusGained(textField);
        }
    }

    public static void onTextFieldFocusLost(final @Nullable TextFieldAPI textField) {
        if (textField != null) {
            ImeCoordinator.getInstance().onFocusLost(textField);
        }
    }

    public static void onFocusedComponentChanged() {
        ImeCoordinator.getInstance().onFocusedComponentChanged();
    }

    public static void renderPreeditOverlay(final @Nullable TextFieldAPI textField, final float alphaMult) {
        ImeCoordinator.getInstance().onTextFieldRendered(textField);
        PREEDIT_OVERLAY_RENDERER.render(textField, alphaMult);
    }

    public static void renderCandidatePanelOverlay() {
        CANDIDATE_PANEL_RENDERER.render();
    }

    public static void handleCandidatePanelMouseEvents(final @Nullable InputEventList events) {
        CANDIDATE_PANEL_RENDERER.handleMouseEvents(events);
    }

    public static void consumeLeakedTextFieldKeys(final @Nullable InputEventList events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        for (final InputEvent event : events) {
            if (event == null || event.isConsumed() || !event.isKeyboardEvent()) {
                continue;
            }
            if (!event.isKeyDownEvent() && !event.isRepeat()) {
                continue;
            }
            if (event.isCtrlDown() || event.isAltDown()) {
                continue;
            }
            if (TextFieldKeyFilter.isTextShortcutKey(event.getEventValue())) {
                event.consume();
            }
        }
    }

}

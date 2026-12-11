package github.kasuminova.ssoptimizer.common.ime.core;

import com.fs.starfarer.api.ui.TextFieldAPI;

public final class TextFieldImeHooks {
    private TextFieldImeHooks() {
    }

    public static void registerCreatedTextField(final TextFieldAPI textField) {
        if (textField != null) {
            ImeCoordinator.getInstance().register(textField);
        }
    }

    public static void onTextFieldFocusGained(final TextFieldAPI textField) {
        if (textField != null) {
            ImeCoordinator.getInstance().onFocusGained(textField);
        }
    }

    public static void onTextFieldFocusLost(final TextFieldAPI textField) {
        if (textField != null) {
            ImeCoordinator.getInstance().onFocusLost(textField);
        }
    }
}

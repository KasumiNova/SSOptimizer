package github.kasuminova.ssoptimizer.common.ime.core;

import org.lwjgl.input.Keyboard;

final class TextFieldKeyFilter {

    private TextFieldKeyFilter() {
    }

    static boolean isTextShortcutKey(final int lwjglKeyCode) {
        return switch (lwjglKeyCode) {
            case Keyboard.KEY_1,
                 Keyboard.KEY_2,
                 Keyboard.KEY_3,
                 Keyboard.KEY_4,
                 Keyboard.KEY_5,
                 Keyboard.KEY_6,
                 Keyboard.KEY_7,
                 Keyboard.KEY_8,
                 Keyboard.KEY_9,
                 Keyboard.KEY_0,
                 Keyboard.KEY_MINUS,
                 Keyboard.KEY_EQUALS,
                 Keyboard.KEY_Q,
                 Keyboard.KEY_W,
                 Keyboard.KEY_E,
                 Keyboard.KEY_R,
                 Keyboard.KEY_T,
                 Keyboard.KEY_Y,
                 Keyboard.KEY_U,
                 Keyboard.KEY_I,
                 Keyboard.KEY_O,
                 Keyboard.KEY_P,
                 Keyboard.KEY_LBRACKET,
                 Keyboard.KEY_RBRACKET,
                 Keyboard.KEY_A,
                 Keyboard.KEY_S,
                 Keyboard.KEY_D,
                 Keyboard.KEY_F,
                 Keyboard.KEY_G,
                 Keyboard.KEY_H,
                 Keyboard.KEY_J,
                 Keyboard.KEY_K,
                 Keyboard.KEY_L,
                 Keyboard.KEY_SEMICOLON,
                 Keyboard.KEY_APOSTROPHE,
                 Keyboard.KEY_GRAVE,
                 Keyboard.KEY_BACKSLASH,
                 Keyboard.KEY_Z,
                 Keyboard.KEY_X,
                 Keyboard.KEY_C,
                 Keyboard.KEY_V,
                 Keyboard.KEY_B,
                 Keyboard.KEY_N,
                 Keyboard.KEY_M,
                 Keyboard.KEY_COMMA,
                 Keyboard.KEY_PERIOD,
                 Keyboard.KEY_SLASH,
                 Keyboard.KEY_SPACE,
                 Keyboard.KEY_MULTIPLY,
                 Keyboard.KEY_NUMPAD7,
                 Keyboard.KEY_NUMPAD8,
                 Keyboard.KEY_NUMPAD9,
                 Keyboard.KEY_SUBTRACT,
                 Keyboard.KEY_NUMPAD4,
                 Keyboard.KEY_NUMPAD5,
                 Keyboard.KEY_NUMPAD6,
                 Keyboard.KEY_ADD,
                 Keyboard.KEY_NUMPAD1,
                 Keyboard.KEY_NUMPAD2,
                 Keyboard.KEY_NUMPAD3,
                 Keyboard.KEY_NUMPAD0,
                 Keyboard.KEY_DECIMAL,
                 Keyboard.KEY_YEN,
                 Keyboard.KEY_NUMPADEQUALS,
                 Keyboard.KEY_CIRCUMFLEX,
                 Keyboard.KEY_AT,
                 Keyboard.KEY_COLON,
                 Keyboard.KEY_UNDERLINE,
                 Keyboard.KEY_SECTION,
                 Keyboard.KEY_NUMPADCOMMA,
                 Keyboard.KEY_DIVIDE ->
                true;
            default -> false;
        };
    }

}

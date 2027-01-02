package github.kasuminova.ssoptimizer.common.ime.core;

import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TextFieldKeyFilterTest {

    @Test
    void matchesLettersDigitsPunctuationSpaceAndNumpadTextKeys() {
        final int[] textKeys = {
                Keyboard.KEY_A, Keyboard.KEY_F, Keyboard.KEY_M, Keyboard.KEY_Q, Keyboard.KEY_W, Keyboard.KEY_Z,
                Keyboard.KEY_0, Keyboard.KEY_1, Keyboard.KEY_3, Keyboard.KEY_9,
                Keyboard.KEY_SPACE,
                Keyboard.KEY_MINUS, Keyboard.KEY_EQUALS, Keyboard.KEY_LBRACKET, Keyboard.KEY_RBRACKET,
                Keyboard.KEY_SEMICOLON, Keyboard.KEY_APOSTROPHE, Keyboard.KEY_GRAVE, Keyboard.KEY_BACKSLASH,
                Keyboard.KEY_COMMA, Keyboard.KEY_PERIOD, Keyboard.KEY_SLASH,
                Keyboard.KEY_NUMPAD0, Keyboard.KEY_NUMPAD5, Keyboard.KEY_NUMPAD9,
                Keyboard.KEY_ADD, Keyboard.KEY_SUBTRACT, Keyboard.KEY_MULTIPLY, Keyboard.KEY_DIVIDE,
                Keyboard.KEY_DECIMAL, Keyboard.KEY_NUMPADEQUALS, Keyboard.KEY_NUMPADCOMMA
        };
        for (final int key : textKeys) {
            assertTrue(TextFieldKeyFilter.isTextShortcutKey(key), "Expected text key: " + key);
        }
    }

    @Test
    void excludesControlNavigationFunctionAndModifierKeys() {
        final int[] nonTextKeys = {
                Keyboard.KEY_NONE,
                Keyboard.KEY_RETURN, Keyboard.KEY_NUMPADENTER,
                Keyboard.KEY_TAB, Keyboard.KEY_ESCAPE,
                Keyboard.KEY_BACK, Keyboard.KEY_DELETE, Keyboard.KEY_INSERT,
                Keyboard.KEY_HOME, Keyboard.KEY_END, Keyboard.KEY_PRIOR, Keyboard.KEY_NEXT,
                Keyboard.KEY_UP, Keyboard.KEY_DOWN, Keyboard.KEY_LEFT, Keyboard.KEY_RIGHT,
                Keyboard.KEY_F1, Keyboard.KEY_F5, Keyboard.KEY_F10, Keyboard.KEY_F11, Keyboard.KEY_F12,
                Keyboard.KEY_LCONTROL, Keyboard.KEY_RCONTROL,
                Keyboard.KEY_LSHIFT, Keyboard.KEY_RSHIFT,
                Keyboard.KEY_LMENU, Keyboard.KEY_RMENU,
                Keyboard.KEY_LMETA, Keyboard.KEY_RMETA,
                Keyboard.KEY_CAPITAL, Keyboard.KEY_NUMLOCK, Keyboard.KEY_SCROLL,
                -1, 1024
        };
        for (final int key : nonTextKeys) {
            assertFalse(TextFieldKeyFilter.isTextShortcutKey(key), "Expected non-text key: " + key);
        }
    }

}

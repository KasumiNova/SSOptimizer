package github.kasuminova.ssoptimizer.common.ime.fcitx5;

/**
 * 将 SDL3 键盘事件（Keycode + Keymod）映射为 Fcitx5 D-Bus 协议所需的 X11 KeySym 与 {@code fcitx::KeyState} 位掩码。
 */
public final class SdlToX11KeySym {

    // SDL3 Keycode 常量（与 org.lwjgl.sdl.SDLKeycode 对齐）
    public static final int SDLK_BACKSPACE   = 8;
    public static final int SDLK_TAB         = 9;
    public static final int SDLK_RETURN      = 13;
    public static final int SDLK_ESCAPE      = 27;
    public static final int SDLK_SPACE       = 32;
    public static final int SDLK_DELETE      = 127;
    public static final int SDLK_CAPSLOCK    = 1073741881;
    public static final int SDLK_F1          = 1073741882;
    public static final int SDLK_F12         = 1073741893;
    public static final int SDLK_INSERT      = 1073741897;
    public static final int SDLK_HOME        = 1073741898;
    public static final int SDLK_PAGEUP      = 1073741899;
    public static final int SDLK_END         = 1073741901;
    public static final int SDLK_PAGEDOWN    = 1073741902;
    public static final int SDLK_RIGHT       = 1073741903;
    public static final int SDLK_LEFT        = 1073741904;
    public static final int SDLK_DOWN        = 1073741905;
    public static final int SDLK_UP          = 1073741906;
    public static final int SDLK_KP_DIVIDE   = 1073741908;
    public static final int SDLK_KP_MULTIPLY = 1073741909;
    public static final int SDLK_KP_MINUS    = 1073741910;
    public static final int SDLK_KP_PLUS     = 1073741911;
    public static final int SDLK_KP_ENTER    = 1073741912;
    public static final int SDLK_KP_1        = 1073741913;
    public static final int SDLK_KP_9        = 1073741921;
    public static final int SDLK_KP_0        = 1073741922;
    public static final int SDLK_KP_PERIOD   = 1073741923;
    public static final int SDLK_LCTRL       = 1073742048;
    public static final int SDLK_LSHIFT      = 1073742049;
    public static final int SDLK_LALT        = 1073742050;
    public static final int SDLK_LGUI        = 1073742051;
    public static final int SDLK_RCTRL       = 1073742052;
    public static final int SDLK_RSHIFT      = 1073742053;
    public static final int SDLK_RALT        = 1073742054;
    public static final int SDLK_RGUI        = 1073742055;

    // SDL3 Keymod 掩码
    public static final int SDL_KMOD_SHIFT = 0x0003;
    public static final int SDL_KMOD_CTRL  = 0x00C0;
    public static final int SDL_KMOD_ALT   = 0x0300;
    public static final int SDL_KMOD_GUI   = 0x0C00;
    public static final int SDL_KMOD_NUM   = 0x1000;
    public static final int SDL_KMOD_CAPS  = 0x2000;

    // fcitx::KeyState 位掩码（来自 fcitx-utils/keysym.h）
    public static final int FCITX_STATE_SHIFT     = 1 << 0;
    public static final int FCITX_STATE_CAPS_LOCK = 1 << 1;
    public static final int FCITX_STATE_CTRL      = 1 << 2;
    public static final int FCITX_STATE_ALT       = 1 << 3;
    public static final int FCITX_STATE_NUM_LOCK  = 1 << 4;
    public static final int FCITX_STATE_SUPER     = 1 << 6;
    public static final int FCITX_STATE_REPEAT    = 1 << 31;

    private SdlToX11KeySym() {
    }

    /**
     * 将 SDL3 键码与修饰键转换为 X11 KeySym；无法识别时返回 0。
     */
    public static int toKeySym(final int sdlKeycode, final int sdlMods) {
        if (sdlKeycode >= 0x20 && sdlKeycode <= 0x7E) {
            return applyAsciiShift(sdlKeycode, sdlMods);
        }
        if (sdlKeycode >= SDLK_F1 && sdlKeycode <= SDLK_F12) {
            return 0xFFBE + (sdlKeycode - SDLK_F1);
        }
        if (sdlKeycode >= SDLK_KP_1 && sdlKeycode <= SDLK_KP_9) {
            return 0xFFB1 + (sdlKeycode - SDLK_KP_1);
        }
        return switch (sdlKeycode) {
            case SDLK_BACKSPACE -> 0xFF08;
            case SDLK_TAB -> (sdlMods & SDL_KMOD_SHIFT) != 0 ? 0xFE20 : 0xFF09;
            case SDLK_RETURN -> 0xFF0D;
            case SDLK_ESCAPE -> 0xFF1B;
            case SDLK_DELETE -> 0xFFFF;
            case SDLK_CAPSLOCK -> 0xFFE5;
            case SDLK_INSERT -> 0xFF63;
            case SDLK_HOME -> 0xFF50;
            case SDLK_LEFT -> 0xFF51;
            case SDLK_UP -> 0xFF52;
            case SDLK_RIGHT -> 0xFF53;
            case SDLK_DOWN -> 0xFF54;
            case SDLK_PAGEUP -> 0xFF55;
            case SDLK_PAGEDOWN -> 0xFF56;
            case SDLK_END -> 0xFF57;
            case SDLK_KP_0 -> 0xFFB0;
            case SDLK_KP_PERIOD -> 0xFFAE;
            case SDLK_KP_DIVIDE -> 0xFFAF;
            case SDLK_KP_MULTIPLY -> 0xFFAA;
            case SDLK_KP_MINUS -> 0xFFAD;
            case SDLK_KP_PLUS -> 0xFFAB;
            case SDLK_KP_ENTER -> 0xFF8D;
            case SDLK_LSHIFT -> 0xFFE1;
            case SDLK_RSHIFT -> 0xFFE2;
            case SDLK_LCTRL -> 0xFFE3;
            case SDLK_RCTRL -> 0xFFE4;
            case SDLK_LALT -> 0xFFE9;
            case SDLK_RALT -> 0xFFEA;
            case SDLK_LGUI -> 0xFFEB;
            case SDLK_RGUI -> 0xFFEC;
            default -> 0;
        };
    }

    /**
     * 将 SDL3 修饰键掩码与连发标记转换为 {@code fcitx::KeyState} 位掩码。
     */
    public static int toFcitxKeyState(final int sdlMods, final boolean repeat) {
        int state = 0;
        if ((sdlMods & SDL_KMOD_SHIFT) != 0) {
            state |= FCITX_STATE_SHIFT;
        }
        if ((sdlMods & SDL_KMOD_CAPS) != 0) {
            state |= FCITX_STATE_CAPS_LOCK;
        }
        if ((sdlMods & SDL_KMOD_CTRL) != 0) {
            state |= FCITX_STATE_CTRL;
        }
        if ((sdlMods & SDL_KMOD_ALT) != 0) {
            state |= FCITX_STATE_ALT;
        }
        if ((sdlMods & SDL_KMOD_NUM) != 0) {
            state |= FCITX_STATE_NUM_LOCK;
        }
        if ((sdlMods & SDL_KMOD_GUI) != 0) {
            state |= FCITX_STATE_SUPER;
        }
        if (repeat) {
            state |= FCITX_STATE_REPEAT;
        }
        return state;
    }

    private static int applyAsciiShift(final int ascii, final int sdlMods) {
        final boolean shift = (sdlMods & SDL_KMOD_SHIFT) != 0;
        final boolean caps = (sdlMods & SDL_KMOD_CAPS) != 0;
        if (ascii >= 'a' && ascii <= 'z') {
            return (shift ^ caps) ? (ascii - 'a' + 'A') : ascii;
        }
        if (!shift) {
            return ascii;
        }
        return switch (ascii) {
            case '1' -> '!';
            case '2' -> '@';
            case '3' -> '#';
            case '4' -> '$';
            case '5' -> '%';
            case '6' -> '^';
            case '7' -> '&';
            case '8' -> '*';
            case '9' -> '(';
            case '0' -> ')';
            case '-' -> '_';
            case '=' -> '+';
            case '[' -> '{';
            case ']' -> '}';
            case '\\' -> '|';
            case ';' -> ':';
            case '\'' -> '"';
            case ',' -> '<';
            case '.' -> '>';
            case '/' -> '?';
            case '`' -> '~';
            default -> ascii;
        };
    }

}

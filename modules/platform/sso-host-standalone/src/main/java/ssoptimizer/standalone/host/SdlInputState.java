package ssoptimizer.standalone.host;

import com.cleanroommc.lwjgly.spi.WindowBridge;
import github.kasuminova.ssoptimizer.util.window.ImeCandidateState;
import org.lwjgl.sdl.SDLKeycode;
import org.lwjgl.sdl.SDLScancode;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

final class SdlInputState {
    static final int MAX_KEY_EVENTS = 4096;
    static final int MAX_MOUSE_EVENTS = 4096;
    private static final int MAX_COMMITTED_TEXTS = 1024;
    private static final int MAX_FOCUS_CHANGES = 64;

    private final AtomicIntegerArray keyDown = new AtomicIntegerArray(SDLScancode.SDL_SCANCODE_COUNT);
    private final AtomicInteger mouseButtonMask = new AtomicInteger();

    private final Object keyEventsLock = new Object();
    private final ArrayDeque<WindowBridge.KeyEvent> keyEvents = new ArrayDeque<>(128);

    private final Object mouseEventsLock = new Object();
    private final ArrayDeque<WindowBridge.MouseEvent> mouseEvents = new ArrayDeque<>(256);

    private final Object mouseAccumLock = new Object();
    private float mouseDeltaX;
    private float mouseDeltaY;
    private float mouseWheel;

    private final Object committedTextsLock = new Object();
    private final ArrayDeque<String> committedTexts = new ArrayDeque<>(32);

    private final Object focusChangesLock = new Object();
    private final ArrayDeque<Boolean> focusChanges = new ArrayDeque<>(8);

    private volatile float mouseX;
    private volatile float mouseY;
    private volatile boolean mouseInside;
    private volatile boolean textInputEnabled;
    private volatile boolean externalImeActive;
    private volatile String preeditText = "";
    private volatile int preeditCursor;
    private volatile boolean composing;
    private volatile ImeCandidateState candidateState = ImeCandidateState.EMPTY;

    static float sanitizePixelDensity(float density) {
        return Float.isFinite(density) && density > 0.0f ? density : 1.0f;
    }

    static float toPhysical(float logical, float pixelDensity) {
        return logical * sanitizePixelDensity(pixelDensity);
    }

    static float toLogical(float physical, float pixelDensity) {
        return physical / sanitizePixelDensity(pixelDensity);
    }

    static int toLogicalFloor(int physical, float pixelDensity) {
        return (int) Math.floor(physical / sanitizePixelDensity(pixelDensity));
    }

    static int toLogicalSize(int physicalSize, float pixelDensity) {
        if (physicalSize <= 0) {
            return 0;
        }
        return Math.max(1, Math.round(physicalSize / sanitizePixelDensity(pixelDensity)));
    }

    static char resolveKeyCharacter(int keycode, int translatedKeycode, int sdlMods,
                                    boolean pressed, boolean textInputEnabled) {
        if (!pressed || textInputEnabled) {
            return '\0';
        }
        int nonTextMods = SDLKeycode.SDL_KMOD_CTRL | SDLKeycode.SDL_KMOD_ALT | SDLKeycode.SDL_KMOD_GUI;
        if ((sdlMods & nonTextMods) != 0) {
            return '\0';
        }
        int candidate = isPrintableAscii(translatedKeycode) ? translatedKeycode
                : (isPrintableAscii(keycode) ? keycode : -1);
        if (candidate < 0) {
            return '\0';
        }
        boolean shift = (sdlMods & SDLKeycode.SDL_KMOD_SHIFT) != 0;
        boolean caps = (sdlMods & SDLKeycode.SDL_KMOD_CAPS) != 0;
        if (candidate >= 'a' && candidate <= 'z') {
            return (shift ^ caps) ? (char) (candidate - 'a' + 'A') : (char) candidate;
        }
        if (candidate >= 'A' && candidate <= 'Z') {
            return (char) candidate;
        }
        if (shift && translatedKeycode == keycode) {
            return applyUsShift((char) candidate);
        }
        return (char) candidate;
    }

    private static boolean isPrintableAscii(int keycode) {
        return keycode >= 0x20 && keycode <= 0x7E;
    }

    private static char applyUsShift(char c) {
        return switch (c) {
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
            default -> c;
        };
    }

    void setTextInputEnabled(boolean enabled) {
        textInputEnabled = enabled;
        if (!enabled) {
            clearComposition();
        }
    }

    boolean isTextInputEnabled() {
        return textInputEnabled;
    }

    void setExternalImeActive(boolean active) {
        externalImeActive = active;
        if (active) {
            clearComposition();
        }
    }

    boolean isExternalImeActive() {
        return externalImeActive;
    }

    void clearComposition() {
        preeditText = "";
        preeditCursor = 0;
        composing = false;
        candidateState = ImeCandidateState.EMPTY;
    }

    void onTextEditing(String text, int cursor) {
        String normalized = text == null ? "" : text;
        preeditText = normalized;
        preeditCursor = Math.max(0, Math.min(cursor, normalized.length()));
        composing = !normalized.isEmpty();
        if (!composing) {
            candidateState = ImeCandidateState.EMPTY;
        } else {
            ImeCandidateState current = candidateState;
            candidateState = new ImeCandidateState(
                    normalized,
                    preeditCursor,
                    current.auxUp(),
                    current.auxDown(),
                    current.labels(),
                    current.candidates(),
                    current.selectedIndex(),
                    current.vertical(),
                    current.hasPrev(),
                    current.hasNext()
            );
        }
    }

    void onTextEditing(String text) {
        onTextEditing(text, text != null ? text.length() : 0);
    }

    void onTextEditingCandidates(List<String> candidates, int selectedIndex, boolean horizontal) {
        if (candidates == null || candidates.isEmpty()) {
            candidateState = ImeCandidateState.EMPTY;
            return;
        }
        candidateState = new ImeCandidateState(
                preeditText,
                preeditCursor,
                "",
                "",
                List.of(),
                candidates,
                selectedIndex,
                !horizontal,
                false,
                false
        );
    }

    void onTextInput(String text) {
        clearComposition();
        if (!textInputEnabled || externalImeActive || text == null || text.isEmpty()) {
            return;
        }
        synchronized (committedTextsLock) {
            if (committedTexts.size() >= MAX_COMMITTED_TEXTS) {
                committedTexts.pollFirst();
            }
            committedTexts.addLast(text);
        }
    }

    void onKeyConsumedByExternalIme(int scancode, boolean pressed) {
        if (!pressed && scancode >= 0 && scancode < keyDown.length()) {
            keyDown.set(scancode, 0);
        }
    }

    void onKeyEvent(int scancode, int keycode, int translatedKeycode, int sdlMods,
                    boolean pressed, boolean repeat, long timestampNs) {
        if (scancode >= 0 && scancode < keyDown.length()) {
            keyDown.set(scancode, pressed ? 1 : 0);
        }
        if (composing) {
            return;
        }
        boolean suppressSdlChar = textInputEnabled && !externalImeActive;
        char character = resolveKeyCharacter(keycode, translatedKeycode, sdlMods, pressed, suppressSdlChar);
        WindowBridge.KeyEvent event = new WindowBridge.KeyEvent(
                scancode,
                keycode,
                pressed,
                repeat,
                character,
                timestampNs,
                sdlMods & 0xFFFF
        );
        synchronized (keyEventsLock) {
            if (keyEvents.size() >= MAX_KEY_EVENTS) {
                keyEvents.pollFirst();
            }
            keyEvents.addLast(event);
        }
    }

    void onMouseMotion(float physX, float physY, float physDx, float physDy, long timestampNs) {
        mouseX = physX;
        mouseY = physY;
        mouseInside = true;
        synchronized (mouseAccumLock) {
            mouseDeltaX += physDx;
            mouseDeltaY += physDy;
        }
        synchronized (mouseEventsLock) {
            WindowBridge.MouseEvent tail = mouseEvents.peekLast();
            if (tail != null && tail.button() == 0 && tail.wheel() == 0.0f) {
                mouseEvents.pollLast();
                mouseEvents.addLast(new WindowBridge.MouseEvent(
                        0,
                        false,
                        physX,
                        physY,
                        tail.dx() + physDx,
                        tail.dy() + physDy,
                        0.0f,
                        timestampNs
                ));
                return;
            }
            if (mouseEvents.size() >= MAX_MOUSE_EVENTS) {
                mouseEvents.pollFirst();
            }
            mouseEvents.addLast(new WindowBridge.MouseEvent(
                    0,
                    false,
                    physX,
                    physY,
                    physDx,
                    physDy,
                    0.0f,
                    timestampNs
            ));
        }
    }

    void onMouseButton(int sdlButton, boolean pressed, float physX, float physY, long timestampNs) {
        mouseX = physX;
        mouseY = physY;
        mouseInside = true;
        if (sdlButton >= 1 && sdlButton <= 31) {
            int bit = 1 << (sdlButton - 1);
            if (pressed) {
                mouseButtonMask.getAndUpdate(mask -> mask | bit);
            } else {
                mouseButtonMask.getAndUpdate(mask -> mask & ~bit);
            }
        }
        synchronized (mouseEventsLock) {
            if (mouseEvents.size() >= MAX_MOUSE_EVENTS) {
                mouseEvents.pollFirst();
            }
            mouseEvents.addLast(new WindowBridge.MouseEvent(
                    sdlButton,
                    pressed,
                    physX,
                    physY,
                    0.0f,
                    0.0f,
                    0.0f,
                    timestampNs
            ));
        }
    }

    void onMouseWheel(float wheel, float physX, float physY, long timestampNs) {
        mouseX = physX;
        mouseY = physY;
        synchronized (mouseAccumLock) {
            mouseWheel += wheel;
        }
        synchronized (mouseEventsLock) {
            if (mouseEvents.size() >= MAX_MOUSE_EVENTS) {
                mouseEvents.pollFirst();
            }
            mouseEvents.addLast(new WindowBridge.MouseEvent(
                    0,
                    false,
                    physX,
                    physY,
                    0.0f,
                    0.0f,
                    wheel,
                    timestampNs
            ));
        }
    }

    void onFocusChanged(boolean focused) {
        if (!focused) {
            clearComposition();
            clearPressedStates();
        }
        synchronized (focusChangesLock) {
            if (focusChanges.size() >= MAX_FOCUS_CHANGES) {
                focusChanges.pollFirst();
            }
            focusChanges.addLast(Boolean.valueOf(focused));
        }
    }

    void setMousePosition(float physX, float physY) {
        mouseX = physX;
        mouseY = physY;
    }

    void setMouseInside(boolean inside) {
        mouseInside = inside;
    }

    boolean isMouseInside() {
        return mouseInside;
    }

    float mouseX() {
        return mouseX;
    }

    float mouseY() {
        return mouseY;
    }

    float takeMouseDeltaX() {
        synchronized (mouseAccumLock) {
            float dx = mouseDeltaX;
            mouseDeltaX = 0.0f;
            return dx;
        }
    }

    float takeMouseDeltaY() {
        synchronized (mouseAccumLock) {
            float dy = mouseDeltaY;
            mouseDeltaY = 0.0f;
            return dy;
        }
    }

    float takeMouseWheel() {
        synchronized (mouseAccumLock) {
            float wheel = mouseWheel;
            mouseWheel = 0.0f;
            return wheel;
        }
    }

    WindowBridge.KeyEvent nextKeyEvent() {
        synchronized (keyEventsLock) {
            return keyEvents.pollFirst();
        }
    }

    int queuedKeyEvents() {
        synchronized (keyEventsLock) {
            return keyEvents.size();
        }
    }

    boolean isKeyDown(int scancode) {
        return scancode >= 0 && scancode < keyDown.length() && keyDown.get(scancode) != 0;
    }

    WindowBridge.MouseEvent nextMouseEvent() {
        synchronized (mouseEventsLock) {
            return mouseEvents.pollFirst();
        }
    }

    int queuedMouseEvents() {
        synchronized (mouseEventsLock) {
            return mouseEvents.size();
        }
    }

    boolean isMouseButtonDown(int sdlButton) {
        if (sdlButton < 1 || sdlButton > 31) {
            return false;
        }
        return (mouseButtonMask.get() & (1 << (sdlButton - 1))) != 0;
    }

    String pollCommittedText() {
        synchronized (committedTextsLock) {
            return committedTexts.pollFirst();
        }
    }

    String currentPreeditText() {
        return preeditText;
    }

    boolean isComposing() {
        return composing;
    }

    ImeCandidateState currentCandidateState() {
        return candidateState;
    }

    Boolean pollWindowFocusChange() {
        synchronized (focusChangesLock) {
            return focusChanges.pollFirst();
        }
    }

    /**
     * 同进程销毁旧窗口并准备创建新窗口时重置全部输入状态，保留外部输入法激活标记。
     */
    void resetForNewWindow() {
        clearPressedStates();
        synchronized (keyEventsLock) {
            keyEvents.clear();
        }
        synchronized (mouseEventsLock) {
            mouseEvents.clear();
        }
        synchronized (mouseAccumLock) {
            mouseDeltaX = 0.0f;
            mouseDeltaY = 0.0f;
            mouseWheel = 0.0f;
        }
        synchronized (committedTextsLock) {
            committedTexts.clear();
        }
        synchronized (focusChangesLock) {
            focusChanges.clear();
        }
        mouseX = 0.0f;
        mouseY = 0.0f;
        mouseInside = false;
        textInputEnabled = false;
        clearComposition();
    }

    private void clearPressedStates() {
        for (int i = 0; i < keyDown.length(); i++) {
            keyDown.set(i, 0);
        }
        mouseButtonMask.set(0);
    }
}

package ssoptimizer.standalone.host;

import com.cleanroommc.lwjgly.spi.WindowBridge;
import github.kasuminova.ssoptimizer.util.window.ImeCandidateState;
import org.jspecify.annotations.Nullable;
import org.lwjgl.sdl.SDLKeycode;
import org.lwjgl.sdl.SDLScancode;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

final class SdlInputState {

    static final int         MAX_KEY_EVENTS      = 4096;
    static final int         MAX_MOUSE_EVENTS    = 4096;
    private static final int MAX_COMMITTED_TEXTS = 1024;
    private static final int MAX_FOCUS_CHANGES   = 64;
    private static final int NON_TEXT_MODS       = SDLKeycode.SDL_KMOD_CTRL | SDLKeycode.SDL_KMOD_ALT | SDLKeycode.SDL_KMOD_GUI;

    private static final int[] RECONCILED_MODIFIER_SCANCODES = {
            SDLScancode.SDL_SCANCODE_LALT,
            SDLScancode.SDL_SCANCODE_RALT,
            SDLScancode.SDL_SCANCODE_LCTRL,
            SDLScancode.SDL_SCANCODE_RCTRL,
            SDLScancode.SDL_SCANCODE_LSHIFT,
            SDLScancode.SDL_SCANCODE_RSHIFT
    };
    private static final int[] RECONCILED_MODIFIER_KEYCODES  = {
            SDLKeycode.SDLK_LALT,
            SDLKeycode.SDLK_RALT,
            SDLKeycode.SDLK_LCTRL,
            SDLKeycode.SDLK_RCTRL,
            SDLKeycode.SDLK_LSHIFT,
            SDLKeycode.SDLK_RSHIFT
    };

    private final AtomicIntegerArray keyDown         = new AtomicIntegerArray(SDLScancode.SDL_SCANCODE_COUNT);
    private final AtomicInteger      mouseButtonMask = new AtomicInteger();

    private final BoundedQueue<WindowBridge.KeyEvent>   keyEvents   = new BoundedQueue<>(128, MAX_KEY_EVENTS);
    private final BoundedQueue<WindowBridge.MouseEvent> mouseEvents = new BoundedQueue<>(256, MAX_MOUSE_EVENTS);

    private final BoundedQueue<String>  committedTexts = new BoundedQueue<>(32, MAX_COMMITTED_TEXTS);
    private final BoundedQueue<Boolean> focusChanges   = new BoundedQueue<>(8, MAX_FOCUS_CHANGES);

    private final Object stateLock = new Object();
    private float        mouseDeltaX;
    private float        mouseDeltaY;
    private float        mouseWheel;

    private volatile float   mouseX;
    private volatile float   mouseY;
    private volatile boolean mouseInside;

    private volatile boolean textInputEnabled;
    private volatile boolean externalImeActive;
    private volatile String  preeditText = "";
    private volatile int     preeditCursor;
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
        if ((sdlMods & NON_TEXT_MODS) != 0) {
            return '\0';
        }
        int candidate = isPrintableAscii(translatedKeycode)
                ? translatedKeycode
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

    static boolean isTextProducingKey(int scancode, int keycode, int translatedKeycode, int sdlMods) {
        if ((sdlMods & NON_TEXT_MODS) != 0) {
            return false;
        }
        if (isPrintableUnicodeKeycode(translatedKeycode) || isPrintableUnicodeKeycode(keycode)) {
            return true;
        }
        return isKeypadTextScancode(scancode, sdlMods);
    }

    private static boolean isPrintableUnicodeKeycode(int keycode) {
        return keycode >= 0x20
                && keycode != 0x7F
                && (keycode & (SDLKeycode.SDLK_SCANCODE_MASK | SDLKeycode.SDLK_EXTENDED_MASK)) == 0;
    }

    private static boolean isKeypadTextScancode(int scancode, int sdlMods) {
        return switch (scancode) {
            case SDLScancode.SDL_SCANCODE_KP_DIVIDE,
                 SDLScancode.SDL_SCANCODE_KP_MULTIPLY,
                 SDLScancode.SDL_SCANCODE_KP_MINUS,
                 SDLScancode.SDL_SCANCODE_KP_PLUS,
                 SDLScancode.SDL_SCANCODE_KP_EQUALS,
                 SDLScancode.SDL_SCANCODE_KP_00,
                 SDLScancode.SDL_SCANCODE_KP_000,
                 SDLScancode.SDL_SCANCODE_KP_COMMA,
                 SDLScancode.SDL_SCANCODE_KP_EQUALSAS400 ->
                true;
            case SDLScancode.SDL_SCANCODE_KP_1,
                 SDLScancode.SDL_SCANCODE_KP_2,
                 SDLScancode.SDL_SCANCODE_KP_3,
                 SDLScancode.SDL_SCANCODE_KP_4,
                 SDLScancode.SDL_SCANCODE_KP_5,
                 SDLScancode.SDL_SCANCODE_KP_6,
                 SDLScancode.SDL_SCANCODE_KP_7,
                 SDLScancode.SDL_SCANCODE_KP_8,
                 SDLScancode.SDL_SCANCODE_KP_9,
                 SDLScancode.SDL_SCANCODE_KP_0,
                 SDLScancode.SDL_SCANCODE_KP_PERIOD ->
                (sdlMods & SDLKeycode.SDL_KMOD_NUM) != 0;
            default -> false;
        };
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
        synchronized (stateLock) {
            textInputEnabled = enabled;
            if (!enabled) {
                clearCompositionLocked();
            }
        }
    }

    boolean isTextInputEnabled() {
        return textInputEnabled;
    }

    void setExternalImeActive(boolean active) {
        synchronized (stateLock) {
            externalImeActive = active;
            if (active) {
                clearCompositionLocked();
            }
        }
    }

    boolean isExternalImeActive() {
        return externalImeActive;
    }

    void clearComposition() {
        synchronized (stateLock) {
            clearCompositionLocked();
        }
    }

    private void clearCompositionLocked() {
        preeditText = "";
        preeditCursor = 0;
        composing = false;
        candidateState = ImeCandidateState.EMPTY;
    }

    static boolean isModifierScancode(int scancode) {
        return switch (scancode) {
            case SDLScancode.SDL_SCANCODE_LCTRL,
                 SDLScancode.SDL_SCANCODE_RCTRL,
                 SDLScancode.SDL_SCANCODE_LSHIFT,
                 SDLScancode.SDL_SCANCODE_RSHIFT,
                 SDLScancode.SDL_SCANCODE_LALT,
                 SDLScancode.SDL_SCANCODE_RALT,
                 SDLScancode.SDL_SCANCODE_LGUI,
                 SDLScancode.SDL_SCANCODE_RGUI ->
                true;
            default -> false;
        };
    }

    void onTextEditing(@Nullable String text, int cursor) {
        synchronized (stateLock) {
            if (!textInputEnabled || externalImeActive) {
                clearCompositionLocked();
                return;
            }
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
    }

    void onTextEditing(@Nullable String text) {
        onTextEditing(text, text != null ? text.length() : 0);
    }

    void onTextEditingCandidates(@Nullable List<String> candidates, int selectedIndex, boolean horizontal) {
        synchronized (stateLock) {
            if (!textInputEnabled || externalImeActive || candidates == null || candidates.isEmpty()) {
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
    }

    void onTextInput(@Nullable String text) {
        boolean accept;
        synchronized (stateLock) {
            clearCompositionLocked();
            accept = textInputEnabled && !externalImeActive && text != null && !text.isEmpty();
        }
        if (accept && text != null) {
            committedTexts.offer(text);
        }
    }

    void onKeyConsumedByExternalIme(int scancode, int keycode, int sdlMods, boolean pressed, long timestampNs) {
        if (pressed || scancode < 0 || scancode >= keyDown.length()) {
            return;
        }
        boolean wasPressed = keyDown.getAndSet(scancode, 0) != 0;
        if (wasPressed && isModifierScancode(scancode)) {
            keyEvents.offer(new WindowBridge.KeyEvent(
                    scancode,
                    keycode,
                    false,
                    false,
                    '\0',
                    timestampNs,
                    sdlMods & 0xFFFF
            ));
        }
    }

    void onKeyEvent(int scancode, int keycode, int translatedKeycode, int sdlMods,
                    boolean pressed, boolean repeat, long timestampNs) {
        boolean validScancode = scancode >= 0 && scancode < keyDown.length();
        boolean wasDown = validScancode && keyDown.get(scancode) != 0;
        boolean localTextInput = textInputEnabled && !externalImeActive;
        if (localTextInput && (composing || isTextProducingKey(scancode, keycode, translatedKeycode, sdlMods))) {
            if (pressed) {
                return;
            }
            if (wasDown) {
                keyDown.set(scancode, 0);
                keyEvents.offer(new WindowBridge.KeyEvent(
                        scancode,
                        keycode,
                        false,
                        false,
                        '\0',
                        timestampNs,
                        sdlMods & 0xFFFF
                ));
            }
            return;
        }
        if (validScancode) {
            keyDown.set(scancode, pressed ? 1 : 0);
        }
        char character = resolveKeyCharacter(keycode, translatedKeycode, sdlMods, pressed, localTextInput);
        keyEvents.offer(new WindowBridge.KeyEvent(
                scancode,
                keycode,
                pressed,
                repeat,
                character,
                timestampNs,
                sdlMods & 0xFFFF
        ));
    }

    void reconcileModifierStates(@Nullable ByteBuffer keyboardState, int sdlMods, long timestampNs) {
        if (keyboardState == null) {
            return;
        }
        int limit = keyboardState.limit();
        boolean externalCapturing = externalImeActive && textInputEnabled;
        boolean localComposing = composing && textInputEnabled && !externalImeActive;
        for (int i = 0; i < RECONCILED_MODIFIER_SCANCODES.length; i++) {
            int scancode = RECONCILED_MODIFIER_SCANCODES[i];
            if (scancode >= limit || scancode >= keyDown.length()) {
                continue;
            }
            boolean osPressed = keyboardState.get(scancode) != 0;
            boolean trackedPressed = keyDown.get(scancode) != 0;
            if (osPressed == trackedPressed) {
                continue;
            }
            if (osPressed && (externalCapturing || localComposing)) {
                continue;
            }
            keyDown.set(scancode, osPressed ? 1 : 0);
            keyEvents.offer(new WindowBridge.KeyEvent(
                    scancode,
                    RECONCILED_MODIFIER_KEYCODES[i],
                    osPressed,
                    false,
                    '\0',
                    timestampNs,
                    sdlMods & 0xFFFF
            ));
        }
    }

    void onMouseMotion(float physX, float physY, float physDx, float physDy, long timestampNs) {
        mouseX = physX;
        mouseY = physY;
        mouseInside = true;
        synchronized (stateLock) {
            mouseDeltaX += physDx;
            mouseDeltaY += physDy;
        }
        mouseEvents.offerOrCoalesceLast(
                tail -> tail.button() == 0 && tail.wheel() == 0.0f,
                tail -> new WindowBridge.MouseEvent(
                        0, false, physX, physY, tail.dx() + physDx, tail.dy() + physDy, 0.0f, timestampNs),
                new WindowBridge.MouseEvent(
                        0, false, physX, physY, physDx, physDy, 0.0f, timestampNs)
        );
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
        mouseEvents.offer(new WindowBridge.MouseEvent(
                sdlButton, pressed, physX, physY, 0.0f, 0.0f, 0.0f, timestampNs
        ));
    }

    void onMouseWheel(float wheel, float physX, float physY, long timestampNs) {
        mouseX = physX;
        mouseY = physY;
        synchronized (stateLock) {
            mouseWheel += wheel;
        }
        mouseEvents.offer(new WindowBridge.MouseEvent(
                0, false, physX, physY, 0.0f, 0.0f, wheel, timestampNs
        ));
    }

    void onFocusChanged(boolean focused) {
        if (!focused) {
            clearComposition();
            clearPressedStates();
        }
        focusChanges.offer(Boolean.valueOf(focused));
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
        synchronized (stateLock) {
            float dx = mouseDeltaX;
            mouseDeltaX = 0.0f;
            return dx;
        }
    }

    float takeMouseDeltaY() {
        synchronized (stateLock) {
            float dy = mouseDeltaY;
            mouseDeltaY = 0.0f;
            return dy;
        }
    }

    float takeMouseWheel() {
        synchronized (stateLock) {
            float wheel = mouseWheel;
            mouseWheel = 0.0f;
            return wheel;
        }
    }

    WindowBridge.KeyEvent nextKeyEvent() {
        return keyEvents.poll();
    }

    int queuedKeyEvents() {
        return keyEvents.size();
    }

    boolean isKeyDown(int scancode) {
        return scancode >= 0 && scancode < keyDown.length() && keyDown.get(scancode) != 0;
    }

    WindowBridge.MouseEvent nextMouseEvent() {
        return mouseEvents.poll();
    }

    int queuedMouseEvents() {
        return mouseEvents.size();
    }

    boolean isMouseButtonDown(int sdlButton) {
        if (sdlButton < 1 || sdlButton > 31) {
            return false;
        }
        return (mouseButtonMask.get() & (1 << (sdlButton - 1))) != 0;
    }

    String pollCommittedText() {
        return committedTexts.poll();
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
        return focusChanges.poll();
    }

    /**
     * 保留 externalImeActive，由外部输入法后端自行管理其生命周期。
     */
    void resetForNewWindow() {
        clearPressedStates();
        keyEvents.clear();
        mouseEvents.clear();
        committedTexts.clear();
        focusChanges.clear();
        mouseX = 0.0f;
        mouseY = 0.0f;
        mouseInside = false;
        synchronized (stateLock) {
            mouseDeltaX = 0.0f;
            mouseDeltaY = 0.0f;
            mouseWheel = 0.0f;
            textInputEnabled = false;
            clearCompositionLocked();
        }
    }

    private void clearPressedStates() {
        for (int i = 0; i < keyDown.length(); i++) {
            keyDown.set(i, 0);
        }
        mouseButtonMask.set(0);
    }

    private static final class BoundedQueue<T> {

        private final ArrayDeque<T> deque;
        private final int           maxSize;

        BoundedQueue(int initialCapacity, int maxSize) {
            this.deque = new ArrayDeque<>(initialCapacity);
            this.maxSize = maxSize;
        }

        synchronized void offer(T item) {
            if (deque.size() >= maxSize) {
                deque.pollFirst();
            }
            deque.addLast(item);
        }

        synchronized void offerOrCoalesceLast(Predicate<T> canCoalesce, UnaryOperator<T> merged, T item) {
            T tail = deque.peekLast();
            if (tail != null && canCoalesce.test(tail)) {
                deque.pollLast();
                deque.addLast(merged.apply(tail));
                return;
            }
            if (deque.size() >= maxSize) {
                deque.pollFirst();
            }
            deque.addLast(item);
        }

        synchronized T poll() {
            return deque.pollFirst();
        }

        synchronized int size() {
            return deque.size();
        }

        synchronized void clear() {
            deque.clear();
        }

    }

}

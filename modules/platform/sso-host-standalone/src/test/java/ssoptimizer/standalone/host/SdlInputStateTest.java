package ssoptimizer.standalone.host;

import com.cleanroommc.lwjgly.spi.WindowBridge;
import org.junit.jupiter.api.Test;
import org.lwjgl.sdl.SDLKeycode;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.sdl.SDLScancode;

import java.nio.ByteBuffer;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SdlInputStateTest {

    @Test
    void suppressesKeysDuringLocalImeCompositionAndReleasesPreCompositionKeys() {
        SdlInputState state = new SdlInputState();
        state.onKeyEvent(SDLScancode.SDL_SCANCODE_W, 'w', 'w', 0, true, false, 90L);
        assertTrue(state.isKeyDown(SDLScancode.SDL_SCANCODE_W));
        assertNotNull(state.nextKeyEvent());

        state.setTextInputEnabled(true);
        state.onTextEditing("zhong");
        assertTrue(state.isComposing());
        assertEquals("zhong", state.currentPreeditText());

        state.onKeyEvent(SDLScancode.SDL_SCANCODE_RETURN, SDLKeycode.SDLK_RETURN,
                SDLKeycode.SDLK_RETURN, 0, true, false, 100L);
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_RETURN));
        assertEquals(0, state.queuedKeyEvents());
        assertNull(state.nextKeyEvent());

        state.onKeyEvent(SDLScancode.SDL_SCANCODE_RETURN, SDLKeycode.SDLK_RETURN,
                SDLKeycode.SDLK_RETURN, 0, false, false, 110L);
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_RETURN));
        assertEquals(0, state.queuedKeyEvents());

        state.onKeyEvent(SDLScancode.SDL_SCANCODE_W, 'w', 'w', 0, false, false, 115L);
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_W));
        WindowBridge.KeyEvent releasedW = state.nextKeyEvent();
        assertNotNull(releasedW);
        assertEquals(SDLScancode.SDL_SCANCODE_W, releasedW.scancode());
        assertFalse(releasedW.pressed());
        assertEquals('\0', releasedW.character());

        state.onTextInput("中");
        assertFalse(state.isComposing());
        assertEquals("", state.currentPreeditText());
        assertEquals("中", state.pollCommittedText());
        assertNull(state.pollCommittedText());
        assertEquals(0, state.queuedKeyEvents());

        state.onKeyEvent(SDLScancode.SDL_SCANCODE_BACKSPACE, SDLKeycode.SDLK_BACKSPACE,
                SDLKeycode.SDLK_BACKSPACE, 0, true, false, 120L);
        WindowBridge.KeyEvent afterCommit = state.nextKeyEvent();
        assertNotNull(afterCommit);
        assertEquals(SDLScancode.SDL_SCANCODE_BACKSPACE, afterCommit.scancode());
        assertEquals('\0', afterCommit.character());
    }

    @Test
    void classifiesTextProducingKeysAndBlocksThemInLocalTextInputMode() {
        assertTrue(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_F, 'f', 'f', 0));
        assertTrue(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_F, 'f', 'F', SDLKeycode.SDL_KMOD_LSHIFT));
        assertTrue(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_3, '3', '3', 0));
        assertTrue(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_SPACE, ' ', ' ', 0));
        assertTrue(SdlInputState.isTextProducingKey(
                SDLScancode.SDL_SCANCODE_KP_5, SDLKeycode.SDLK_KP_5, SDLKeycode.SDLK_KP_5, SDLKeycode.SDL_KMOD_NUM));
        assertFalse(SdlInputState.isTextProducingKey(
                SDLScancode.SDL_SCANCODE_KP_5, SDLKeycode.SDLK_KP_5, SDLKeycode.SDLK_KP_5, 0));
        assertTrue(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_KP_PLUS, SDLKeycode.SDLK_KP_PLUS, SDLKeycode.SDLK_KP_PLUS, 0));

        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_V, 'v', 'v', SDLKeycode.SDL_KMOD_LCTRL));
        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_F, 'f', 'f', SDLKeycode.SDL_KMOD_LALT));
        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_F, 'f', 'f', SDLKeycode.SDL_KMOD_LGUI));
        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_RETURN, SDLKeycode.SDLK_RETURN, SDLKeycode.SDLK_RETURN, 0));
        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_KP_ENTER, SDLKeycode.SDLK_KP_ENTER, SDLKeycode.SDLK_KP_ENTER, 0));
        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_TAB, SDLKeycode.SDLK_TAB, SDLKeycode.SDLK_TAB, 0));
        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_ESCAPE, SDLKeycode.SDLK_ESCAPE, SDLKeycode.SDLK_ESCAPE, 0));
        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_BACKSPACE, SDLKeycode.SDLK_BACKSPACE, SDLKeycode.SDLK_BACKSPACE, 0));
        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_DELETE, SDLKeycode.SDLK_DELETE, SDLKeycode.SDLK_DELETE, 0));
        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_LEFT, SDLKeycode.SDLK_LEFT, SDLKeycode.SDLK_LEFT, 0));
        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_F1, SDLKeycode.SDLK_F1, SDLKeycode.SDLK_F1, 0));
        assertFalse(SdlInputState.isTextProducingKey(SDLScancode.SDL_SCANCODE_LSHIFT, SDLKeycode.SDLK_LSHIFT, SDLKeycode.SDLK_LSHIFT,
                SDLKeycode.SDL_KMOD_LSHIFT));

        SdlInputState state = new SdlInputState();
        state.onKeyEvent(SDLScancode.SDL_SCANCODE_W, 'w', 'w', 0, true, false, 1L);
        assertTrue(state.isKeyDown(SDLScancode.SDL_SCANCODE_W));
        assertNotNull(state.nextKeyEvent());

        state.setTextInputEnabled(true);

        state.onKeyEvent(SDLScancode.SDL_SCANCODE_F, 'f', 'f', 0, true, false, 10L);
        state.onKeyEvent(SDLScancode.SDL_SCANCODE_F, 'f', 'f', 0, false, false, 11L);
        state.onKeyEvent(SDLScancode.SDL_SCANCODE_3, '3', '3', 0, true, false, 12L);
        state.onKeyEvent(SDLScancode.SDL_SCANCODE_KP_5, SDLKeycode.SDLK_KP_5, SDLKeycode.SDLK_KP_5, SDLKeycode.SDL_KMOD_NUM, true, false, 13L);
        state.onTextInput("f");
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_F));
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_3));
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_KP_5));
        assertNull(state.nextKeyEvent());
        assertEquals("f", state.pollCommittedText());

        state.onKeyEvent(SDLScancode.SDL_SCANCODE_W, 'w', 'w', 0, false, false, 14L);
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_W));
        WindowBridge.KeyEvent wUp = state.nextKeyEvent();
        assertNotNull(wUp);
        assertEquals(SDLScancode.SDL_SCANCODE_W, wUp.scancode());
        assertFalse(wUp.pressed());
        assertEquals('\0', wUp.character());

        state.onKeyEvent(SDLScancode.SDL_SCANCODE_RETURN, SDLKeycode.SDLK_RETURN, SDLKeycode.SDLK_RETURN, 0, true, false, 15L);
        state.onKeyEvent(SDLScancode.SDL_SCANCODE_V, 'v', 'v', SDLKeycode.SDL_KMOD_LCTRL, true, false, 16L);
        assertTrue(state.isKeyDown(SDLScancode.SDL_SCANCODE_RETURN));
        assertTrue(state.isKeyDown(SDLScancode.SDL_SCANCODE_V));
        WindowBridge.KeyEvent enterDown = state.nextKeyEvent();
        WindowBridge.KeyEvent ctrlVDown = state.nextKeyEvent();
        assertNotNull(enterDown);
        assertEquals(SDLScancode.SDL_SCANCODE_RETURN, enterDown.scancode());
        assertNotNull(ctrlVDown);
        assertEquals(SDLScancode.SDL_SCANCODE_V, ctrlVDown.scancode());
        assertEquals('\0', ctrlVDown.character());

        state.onKeyEvent(SDLScancode.SDL_SCANCODE_V, 'v', 'v', 0, false, false, 17L);
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_V));
        WindowBridge.KeyEvent vUp = state.nextKeyEvent();
        assertNotNull(vUp);
        assertEquals(SDLScancode.SDL_SCANCODE_V, vUp.scancode());
        assertFalse(vUp.pressed());

        state.setExternalImeActive(true);
        state.onKeyEvent(SDLScancode.SDL_SCANCODE_A, 'a', 'a', 0, true, false, 18L);
        assertTrue(state.isKeyDown(SDLScancode.SDL_SCANCODE_A));
        WindowBridge.KeyEvent externalKey = state.nextKeyEvent();
        assertNotNull(externalKey);
        assertEquals(SDLScancode.SDL_SCANCODE_A, externalKey.scancode());
        assertEquals('a', externalKey.character());

        state.setExternalImeActive(false);
        state.setTextInputEnabled(false);
        state.onTextInput("ignored");
        assertNull(state.pollCommittedText());

        state.onKeyEvent(4, 'a', 'a', 0, true, false, 20L);
        state.onKeyEvent(4, 'a', 'A', SDLKeycode.SDL_KMOD_LSHIFT, true, false, 30L);
        state.onKeyEvent(4, 'a', 'a', SDLKeycode.SDL_KMOD_CAPS, true, false, 40L);
        state.onKeyEvent(4, 'a', 'a', SDLKeycode.SDL_KMOD_LSHIFT | SDLKeycode.SDL_KMOD_CAPS, true, false, 50L);
        state.onKeyEvent(30, '1', '1', SDLKeycode.SDL_KMOD_RSHIFT, true, false, 60L);
        state.onKeyEvent(30, '1', '!', SDLKeycode.SDL_KMOD_RSHIFT, true, false, 70L);
        state.onKeyEvent(4, 'a', 'a', SDLKeycode.SDL_KMOD_LCTRL, true, false, 80L);
        state.onKeyEvent(4, 'a', 'a', SDLKeycode.SDL_KMOD_LALT, true, false, 90L);
        state.onKeyEvent(4, 'a', 'a', SDLKeycode.SDL_KMOD_LGUI, true, false, 100L);
        state.onKeyEvent(4, 'a', 'a', 0, false, false, 110L);
        state.onKeyEvent(SDLScancode.SDL_SCANCODE_RETURN, SDLKeycode.SDLK_RETURN,
                SDLKeycode.SDLK_RETURN, 0, true, false, 120L);

        assertEquals('a', state.nextKeyEvent().character());
        assertEquals('A', state.nextKeyEvent().character());
        assertEquals('A', state.nextKeyEvent().character());
        assertEquals('a', state.nextKeyEvent().character());
        assertEquals('!', state.nextKeyEvent().character());
        assertEquals('!', state.nextKeyEvent().character());
        assertEquals('\0', state.nextKeyEvent().character());
        assertEquals('\0', state.nextKeyEvent().character());
        assertEquals('\0', state.nextKeyEvent().character());
        assertEquals('\0', state.nextKeyEvent().character());
        assertEquals('\0', state.nextKeyEvent().character());
        assertNull(state.nextKeyEvent());
    }

    @Test
    void convertsHidpiPhysicalAndLogicalCoordinatesSafelyAtBoundaries() {
        assertEquals(1.0f, SdlInputState.sanitizePixelDensity(0.0f));
        assertEquals(1.0f, SdlInputState.sanitizePixelDensity(-2.0f));
        assertEquals(1.0f, SdlInputState.sanitizePixelDensity(Float.NaN));
        assertEquals(1.0f, SdlInputState.sanitizePixelDensity(Float.POSITIVE_INFINITY));
        assertEquals(1.5f, SdlInputState.sanitizePixelDensity(1.5f));

        assertEquals(300.0f, SdlInputState.toPhysical(200.0f, 1.5f));
        assertEquals(200.0f, SdlInputState.toLogical(300.0f, 1.5f));
        assertEquals(100, SdlInputState.toLogicalFloor(201, 2.0f));
        assertEquals(-1, SdlInputState.toLogicalFloor(-1, 2.0f));
        assertEquals(0, SdlInputState.toLogicalSize(0, 2.0f));
        assertEquals(0, SdlInputState.toLogicalSize(-10, 2.0f));
        assertEquals(1, SdlInputState.toLogicalSize(1, 2.0f));
        assertEquals(960, SdlInputState.toLogicalSize(1920, 2.0f));
    }

    @Test
    void coalescesConsecutivePureMouseMotionWithoutMergingAcrossClicksOrWheel() {
        SdlInputState state = new SdlInputState();
        state.onMouseMotion(10.0f, 20.0f, 2.0f, 3.0f, 1L);
        state.onMouseMotion(15.0f, 26.0f, 5.0f, 6.0f, 2L);
        state.onMouseButton(SDLMouse.SDL_BUTTON_LEFT, true, 15.0f, 26.0f, 3L);
        state.onMouseMotion(20.0f, 30.0f, 5.0f, 4.0f, 4L);
        state.onMouseWheel(1.0f, 20.0f, 30.0f, 5L);

        assertEquals(4, state.queuedMouseEvents());
        assertTrue(state.isMouseButtonDown(SDLMouse.SDL_BUTTON_LEFT));

        WindowBridge.MouseEvent first = state.nextMouseEvent();
        assertEquals(0, first.button());
        assertEquals(15.0f, first.x());
        assertEquals(26.0f, first.y());
        assertEquals(7.0f, first.dx());
        assertEquals(9.0f, first.dy());

        WindowBridge.MouseEvent click = state.nextMouseEvent();
        assertEquals(SDLMouse.SDL_BUTTON_LEFT, click.button());
        assertTrue(click.pressed());

        WindowBridge.MouseEvent secondMotion = state.nextMouseEvent();
        assertEquals(5.0f, secondMotion.dx());
        assertEquals(4.0f, secondMotion.dy());

        WindowBridge.MouseEvent wheel = state.nextMouseEvent();
        assertEquals(1.0f, wheel.wheel());

        assertEquals(12.0f, state.takeMouseDeltaX());
        assertEquals(13.0f, state.takeMouseDeltaY());
        assertEquals(1.0f, state.takeMouseWheel());
        assertEquals(0.0f, state.takeMouseDeltaX());
    }

    @Test
    void validatesContextRequestsForRgb32BppAndUnsupportedFeatures() {
        WindowBridge.PixelFormatRequest bpp32NoAlpha = new WindowBridge.PixelFormatRequest(
                32, 0, 24, 0, 4, 0, 0, 0, 0, false, false, false, false
        );
        assertNull(SdlWindowBridge.validateContextRequest(
                new WindowBridge.ContextRequest(bpp32NoAlpha, null),
                8, 8, 8, 0, 24, 24, 8, 0
        ));

        WindowBridge.PixelFormatRequest bpp32WithAlpha = new WindowBridge.PixelFormatRequest(
                32, 8, 24, 8, 0, 0, 0, 0, 0, false, false, false, false
        );
        assertNull(SdlWindowBridge.validateContextRequest(
                new WindowBridge.ContextRequest(bpp32WithAlpha, null),
                8, 8, 8, 8, 32, 24, 8, 0
        ));
        assertNotNull(SdlWindowBridge.validateContextRequest(
                new WindowBridge.ContextRequest(bpp32WithAlpha, null),
                8, 8, 8, 0, 24, 24, 8, 0
        ));

        WindowBridge.PixelFormatRequest stereo = new WindowBridge.PixelFormatRequest(
                32, 0, 24, 0, 0, 0, 0, 0, 0, true, false, false, false
        );
        assertNotNull(SdlWindowBridge.validateContextRequest(
                new WindowBridge.ContextRequest(stereo, null),
                8, 8, 8, 8, 32, 24, 8, 0
        ));

        WindowBridge.PixelFormatRequest auxBuffers = new WindowBridge.PixelFormatRequest(
                32, 0, 24, 0, 0, 0, 1, 0, 0, false, false, false, false
        );
        assertNotNull(SdlWindowBridge.validateContextRequest(
                new WindowBridge.ContextRequest(auxBuffers, null),
                8, 8, 8, 8, 32, 24, 8, 0
        ));

        WindowBridge.PixelFormatRequest fpPacked = new WindowBridge.PixelFormatRequest(
                32, 0, 24, 0, 0, 0, 0, 0, 0, false, false, true, false
        );
        assertNotNull(SdlWindowBridge.validateContextRequest(
                new WindowBridge.ContextRequest(fpPacked, null),
                8, 8, 8, 8, 32, 24, 8, 0
        ));

        WindowBridge.ContextAttributesRequest nonZeroLayer = new WindowBridge.ContextAttributesRequest(
                3, 2, WindowBridge.ContextProfile.COMPATIBILITY, false, false, false, false,
                WindowBridge.ResetNotification.DEFAULT, WindowBridge.ReleaseBehavior.DEFAULT, 1
        );
        assertNotNull(SdlWindowBridge.validateContextRequest(
                new WindowBridge.ContextRequest(bpp32WithAlpha, nonZeroLayer),
                8, 8, 8, 8, 32, 24, 8, 0
        ));
    }

    @Test
    void resetsInputQueuesAndCompositionForNewWindowWhileKeepingExternalImeFlag() {
        SdlInputState state = new SdlInputState();
        state.setExternalImeActive(true);
        state.setTextInputEnabled(true);
        state.onKeyEvent(SDLScancode.SDL_SCANCODE_A, 'a', 'a', 0, true, false, 10L);
        state.onMouseMotion(100.0f, 200.0f, 12.0f, -8.0f, 20L);
        state.onMouseButton(SDLMouse.SDL_BUTTON_LEFT, true, 100.0f, 200.0f, 30L);
        state.onMouseWheel(2.0f, 100.0f, 200.0f, 40L);
        state.onFocusChanged(true);
        state.onTextEditing("ni");

        state.resetForNewWindow();

        assertTrue(state.isExternalImeActive());
        assertFalse(state.isTextInputEnabled());
        assertFalse(state.isComposing());
        assertEquals("", state.currentPreeditText());
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_A));
        assertFalse(state.isMouseButtonDown(SDLMouse.SDL_BUTTON_LEFT));
        assertFalse(state.isMouseInside());
        assertEquals(0, state.queuedKeyEvents());
        assertEquals(0, state.queuedMouseEvents());
        assertEquals(0.0f, state.mouseX());
        assertEquals(0.0f, state.mouseY());
        assertEquals(0.0f, state.takeMouseDeltaX());
        assertEquals(0.0f, state.takeMouseDeltaY());
        assertEquals(0.0f, state.takeMouseWheel());
        assertNull(state.pollCommittedText());
        assertNull(state.pollWindowFocusChange());
    }

    @Test
    void ignoresEditingEventsWhileTextInputDisabledAndReleasesModifiersDuringComposition() {
        SdlInputState state = new SdlInputState();
        state.onTextEditing("wo");
        state.onTextEditingCandidates(List.of("我", "握"), 0, true);
        assertFalse(state.isComposing());
        assertEquals("", state.currentPreeditText());
        assertFalse(state.currentCandidateState().isPanelVisible());

        state.onKeyEvent(SDLScancode.SDL_SCANCODE_LALT, SDLKeycode.SDLK_LALT,
                SDLKeycode.SDLK_LALT, SDLKeycode.SDL_KMOD_LALT, true, false, 10L);
        WindowBridge.KeyEvent altDown = state.nextKeyEvent();
        assertNotNull(altDown);
        assertEquals(SDLScancode.SDL_SCANCODE_LALT, altDown.scancode());
        assertTrue(altDown.pressed());

        state.setTextInputEnabled(true);
        state.onTextEditing("ni");
        assertTrue(state.isComposing());

        state.onKeyEvent(SDLScancode.SDL_SCANCODE_LALT, SDLKeycode.SDLK_LALT,
                SDLKeycode.SDLK_LALT, 0, false, false, 20L);
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_LALT));
        WindowBridge.KeyEvent altUp = state.nextKeyEvent();
        assertNotNull(altUp);
        assertEquals(SDLScancode.SDL_SCANCODE_LALT, altUp.scancode());
        assertFalse(altUp.pressed());
    }

    @Test
    void reconcilesModifierStatesAgainstOsKeyboardSnapshot() {
        SdlInputState state = new SdlInputState();
        ByteBuffer snapshot = ByteBuffer.allocate(SDLScancode.SDL_SCANCODE_COUNT);
        snapshot.put(SDLScancode.SDL_SCANCODE_LALT, (byte) 1);

        state.reconcileModifierStates(snapshot, SDLKeycode.SDL_KMOD_LALT, 100L);
        assertTrue(state.isKeyDown(SDLScancode.SDL_SCANCODE_LALT));
        WindowBridge.KeyEvent synthDown = state.nextKeyEvent();
        assertNotNull(synthDown);
        assertEquals(SDLScancode.SDL_SCANCODE_LALT, synthDown.scancode());
        assertTrue(synthDown.pressed());
        assertNull(state.nextKeyEvent());

        state.reconcileModifierStates(snapshot, SDLKeycode.SDL_KMOD_LALT, 110L);
        assertNull(state.nextKeyEvent());

        snapshot.put(SDLScancode.SDL_SCANCODE_LALT, (byte) 0);
        state.reconcileModifierStates(snapshot, 0, 120L);
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_LALT));
        WindowBridge.KeyEvent synthUp = state.nextKeyEvent();
        assertNotNull(synthUp);
        assertEquals(SDLScancode.SDL_SCANCODE_LALT, synthUp.scancode());
        assertFalse(synthUp.pressed());
        assertNull(state.nextKeyEvent());

        // 外部输入法接管文本输入时，不补发被其消费的修饰键按下事件，但若游戏侧已收到按下则放行释放事件。
        state.setExternalImeActive(true);
        state.setTextInputEnabled(true);
        snapshot.put(SDLScancode.SDL_SCANCODE_LSHIFT, (byte) 1);
        state.reconcileModifierStates(snapshot, SDLKeycode.SDL_KMOD_LSHIFT, 130L);
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_LSHIFT));
        assertNull(state.nextKeyEvent());

        state.onKeyEvent(SDLScancode.SDL_SCANCODE_LALT, SDLKeycode.SDLK_LALT,
                SDLKeycode.SDLK_LALT, SDLKeycode.SDL_KMOD_LALT, true, false, 140L);
        assertNotNull(state.nextKeyEvent());
        state.onKeyConsumedByExternalIme(SDLScancode.SDL_SCANCODE_LALT, SDLKeycode.SDLK_LALT, 0, false, 150L);
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_LALT));
        WindowBridge.KeyEvent releasedAfterExternal = state.nextKeyEvent();
        assertNotNull(releasedAfterExternal);
        assertEquals(SDLScancode.SDL_SCANCODE_LALT, releasedAfterExternal.scancode());
        assertFalse(releasedAfterExternal.pressed());

        state.setExternalImeActive(false);
        state.setTextInputEnabled(true);
        state.onTextEditing("ni");
        snapshot.put(SDLScancode.SDL_SCANCODE_RSHIFT, (byte) 1);
        state.reconcileModifierStates(snapshot, SDLKeycode.SDL_KMOD_RSHIFT, 160L);
        assertFalse(state.isKeyDown(SDLScancode.SDL_SCANCODE_RSHIFT));
        assertNull(state.nextKeyEvent());

        state.onTextInput("你");
        assertFalse(SdlInputState.isTextProducingKey(
                SDLScancode.SDL_SCANCODE_KP_4, SDLKeycode.SDLK_KP_4, SDLKeycode.SDLK_KP_4, 0));
        assertFalse(SdlInputState.isTextProducingKey(
                SDLScancode.SDL_SCANCODE_KP_PERIOD, SDLKeycode.SDLK_KP_PERIOD, SDLKeycode.SDLK_KP_PERIOD, 0));
        assertTrue(SdlInputState.isTextProducingKey(
                SDLScancode.SDL_SCANCODE_KP_4, SDLKeycode.SDLK_KP_4, SDLKeycode.SDLK_KP_4, SDLKeycode.SDL_KMOD_NUM));
        assertTrue(SdlInputState.isTextProducingKey(
                SDLScancode.SDL_SCANCODE_KP_PLUS, SDLKeycode.SDLK_KP_PLUS, SDLKeycode.SDLK_KP_PLUS, 0));
    }

}

package github.kasuminova.ssoptimizer.common.ime.fcitx5;

import github.kasuminova.ssoptimizer.util.window.ImeCandidateState;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SdlToX11KeySymTest {

    @Test
    void asciiLettersRespectShiftAndCapsLockXor() {
        assertEquals('a', SdlToX11KeySym.toKeySym('a', 0));
        assertEquals('A', SdlToX11KeySym.toKeySym('a', SdlToX11KeySym.SDL_KMOD_SHIFT));
        assertEquals('A', SdlToX11KeySym.toKeySym('a', SdlToX11KeySym.SDL_KMOD_CAPS));
        assertEquals('a', SdlToX11KeySym.toKeySym('a', SdlToX11KeySym.SDL_KMOD_SHIFT | SdlToX11KeySym.SDL_KMOD_CAPS));
    }

    @Test
    void asciiPunctuationRespectsUsShift() {
        assertEquals('1', SdlToX11KeySym.toKeySym('1', 0));
        assertEquals('!', SdlToX11KeySym.toKeySym('1', SdlToX11KeySym.SDL_KMOD_SHIFT));
        assertEquals('=', SdlToX11KeySym.toKeySym('=', 0));
        assertEquals('+', SdlToX11KeySym.toKeySym('=', SdlToX11KeySym.SDL_KMOD_SHIFT));
        assertEquals('[', SdlToX11KeySym.toKeySym('[', 0));
        assertEquals('{', SdlToX11KeySym.toKeySym('[', SdlToX11KeySym.SDL_KMOD_SHIFT));
    }

    @Test
    void controlNavigationAndModifierKeySymsMapAccurately() {
        assertEquals(0xFF0D, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_RETURN, 0));
        assertEquals(0xFF08, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_BACKSPACE, 0));
        assertEquals(0xFF1B, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_ESCAPE, 0));
        assertEquals(0xFF09, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_TAB, 0));
        assertEquals(0xFE20, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_TAB, SdlToX11KeySym.SDL_KMOD_SHIFT));
        assertEquals(0xFF51, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_LEFT, 0));
        assertEquals(0xFF55, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_PAGEUP, 0));
        assertEquals(0xFF56, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_PAGEDOWN, 0));
        assertEquals(0xFFE1, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_LSHIFT, 0));
        assertEquals(0xFFE3, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_LCTRL, 0));
        assertEquals(0xFFBE, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_F1, 0));
        assertEquals(0xFFC9, SdlToX11KeySym.toKeySym(SdlToX11KeySym.SDLK_F12, 0));
    }

    @Test
    void fcitxKeyStateCombinesModifierBitsAndRepeatFlag() {
        final int mods = SdlToX11KeySym.SDL_KMOD_CTRL | SdlToX11KeySym.SDL_KMOD_SHIFT | SdlToX11KeySym.SDL_KMOD_NUM;
        final int state = SdlToX11KeySym.toFcitxKeyState(mods, true);
        assertEquals(
                SdlToX11KeySym.FCITX_STATE_CTRL
                        | SdlToX11KeySym.FCITX_STATE_SHIFT
                        | SdlToX11KeySym.FCITX_STATE_NUM_LOCK
                        | SdlToX11KeySym.FCITX_STATE_REPEAT,
                state
        );
    }

    @Test
    void decodeSnapshotParsesFlatJniProtocol() {
        final String[] payload = {
                "shijie", "6", "雾", "", "1", "0", "0", "1",
                "1 ", "视界", "2 ", "世界", "3 ", "时节"
        };
        final ImeCandidateState state = Fcitx5SnapshotCodec.decode(payload);
        assertEquals("shijie", state.preedit());
        assertEquals(6, state.preeditCursor());
        assertEquals("雾", state.auxUp());
        assertEquals(List.of("1 ", "2 ", "3 "), state.labels());
        assertEquals(List.of("视界", "世界", "时节"), state.candidates());
        assertEquals(1, state.selectedIndex());
        assertFalse(state.vertical());
        assertFalse(state.hasPrev());
        assertTrue(state.hasNext());
        assertEquals("1", state.labelAt(0));
        assertEquals("2", state.labelAt(1));
    }

}

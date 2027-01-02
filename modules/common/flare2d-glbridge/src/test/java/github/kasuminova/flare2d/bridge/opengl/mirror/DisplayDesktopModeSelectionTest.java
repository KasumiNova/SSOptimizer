package github.kasuminova.flare2d.bridge.opengl.mirror;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.DisplayMode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class DisplayDesktopModeSelectionTest {

    @Test
    void selectsModeMatchingTargetRefreshRate() {
        DisplayMode desktop = new DisplayMode(1920, 1080);
        DisplayMode mode60 = createMode(1920, 1080, 32, 60);
        DisplayMode mode144 = createMode(1920, 1080, 32, 144);
        DisplayMode otherRes = createMode(2560, 1440, 32, 60);

        DisplayMode selected60 = Display.selectMatchingDesktopMode(
                desktop, new DisplayMode[] {otherRes, mode144, mode60}, 59.94);
        assertSame(mode60, selected60);

        DisplayMode selected144 = Display.selectMatchingDesktopMode(
                desktop, new DisplayMode[] {otherRes, mode60, mode144}, 144.0);
        assertSame(mode144, selected144);
    }

    @Test
    void prefersHighestFrequencyAndBppWhenTargetRefreshUnknown() {
        DisplayMode desktop = new DisplayMode(1920, 1080);
        DisplayMode mode60 = createMode(1920, 1080, 24, 60);
        DisplayMode mode120Low = createMode(1920, 1080, 24, 120);
        DisplayMode mode120High = createMode(1920, 1080, 32, 120);

        DisplayMode selected = Display.selectMatchingDesktopMode(
                desktop, new DisplayMode[] {mode60, mode120Low, mode120High}, 0.0);
        assertNotNull(selected);
        assertSame(mode120High, selected);
        assertEquals(120, selected.getFrequency());
        assertEquals(32, selected.getBitsPerPixel());
    }

    @Test
    void returnsOriginalDesktopModeWhenAlreadyPopulatedOrNoMatch() {
        DisplayMode alreadyGood = createMode(1920, 1080, 32, 75);
        assertSame(alreadyGood, Display.selectMatchingDesktopMode(
                alreadyGood, new DisplayMode[] {createMode(1920, 1080, 32, 60)}, 60.0));

        DisplayMode desktop = new DisplayMode(1920, 1080);
        assertSame(desktop, Display.selectMatchingDesktopMode(
                desktop, new DisplayMode[] {createMode(1280, 720, 32, 60)}, 60.0));
    }

    private static DisplayMode createMode(int w, int h, int bpp, int freq) {
        return org.lwjgl.opengl.DisplayModeTestHelper.create(w, h, bpp, freq);
    }

}

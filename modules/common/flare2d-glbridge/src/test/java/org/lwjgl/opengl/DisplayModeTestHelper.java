package org.lwjgl.opengl;

public final class DisplayModeTestHelper {

    private DisplayModeTestHelper() {
    }

    public static DisplayMode create(final int width, final int height, final int bpp, final int freq) {
        return new DisplayMode(width, height, bpp, freq);
    }

}

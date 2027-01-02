package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.ExperimentalFlareApi;

/**
 * 不可变的颜色通道写入掩码。
 */
@ExperimentalFlareApi
public record ColorMask(boolean red, boolean green, boolean blue, boolean alpha) {

    public static final ColorMask ALL = new ColorMask(true, true, true, true);
    public static final ColorMask RGB_ONLY = new ColorMask(true, true, true, false);
    public static final ColorMask ALPHA_ONLY = new ColorMask(false, false, false, true);
    public static final ColorMask NONE = new ColorMask(false, false, false, false);

    public static ColorMask of(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        if (red && green && blue && alpha) {
            return ALL;
        }
        if (red && green && blue) {
            return RGB_ONLY;
        }
        if (!red && !green && !blue && alpha) {
            return ALPHA_ONLY;
        }
        if (!red && !green && !blue) {
            return NONE;
        }
        return new ColorMask(red, green, blue, alpha);
    }

}

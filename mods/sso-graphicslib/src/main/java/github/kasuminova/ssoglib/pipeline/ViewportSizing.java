package github.kasuminova.ssoglib.pipeline;

public record ViewportSizing(
        int rttWidth,
        int rttHeight,
        double texCXRatio,
        double texCYRatio,
        float squareTrans
) {

    private static final int NPOT_ALIGNMENT = 16;
    private static final int MIN_POT = 1024;
    private static final int MAX_POT = 32768;

    public static ViewportSizing compute(int displayWidth, int displayHeight,
                                         float pixelScaleFactor, boolean npotSupported) {
        if (displayWidth <= 0 || displayHeight <= 0) {
            throw new IllegalArgumentException("display 尺寸必须为正数: " + displayWidth + "x" + displayHeight);
        }
        float safeScale = (Float.isFinite(pixelScaleFactor) && pixelScaleFactor > 1.0f)
                ? pixelScaleFactor
                : 1.0f;
        int effectiveWidth = Math.max(displayWidth, Math.round(displayWidth * safeScale));
        int effectiveHeight = Math.max(displayHeight, Math.round(displayHeight * safeScale));

        int rttW;
        int rttH;
        if (npotSupported) {
            rttW = alignUp(effectiveWidth, NPOT_ALIGNMENT);
            rttH = alignUp(effectiveHeight, NPOT_ALIGNMENT);
        } else {
            rttW = nextPowerOfTwoClamped(effectiveWidth);
            rttH = nextPowerOfTwoClamped(effectiveHeight);
        }

        double cx = (rttW - effectiveWidth) / (double) rttW;
        double cy = (rttH - effectiveHeight) / (double) rttH;
        float square = rttW / (float) rttH;
        return new ViewportSizing(rttW, rttH, cx, cy, square);
    }

    static int alignUp(int value, int alignment) {
        int mask = alignment - 1;
        return (value + mask) & ~mask;
    }

    static int nextPowerOfTwoClamped(int value) {
        int size = MIN_POT;
        while (size < value && size < MAX_POT) {
            size <<= 1;
        }
        return size;
    }

}

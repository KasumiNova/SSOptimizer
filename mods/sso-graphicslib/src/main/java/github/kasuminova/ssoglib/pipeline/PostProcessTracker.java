package github.kasuminova.ssoglib.pipeline;

public final class PostProcessTracker {

    private static final float EPSILON = 1e-6f;

    private final ChannelState pre  = new ChannelState();
    private final ChannelState post = new ChannelState();

    public boolean isIdentity(boolean isPost) {
        return channel(isPost).isIdentity();
    }

    public void resetDefaults(int colorBlindnessMode) {
        pre.resetToIdentity();
        post.resetToIdentity();
        if (colorBlindnessMode >= 1 && colorBlindnessMode <= 7) {
            post.colorBlindnessActive = true;
        }
    }

    public void setHueShift(boolean isPost, float degrees) {
        channel(isPost).hueShift = degrees;
    }

    public void setSaturation(boolean isPost, float amount) {
        channel(isPost).saturation = amount;
    }

    public void setLightness(boolean isPost, float amount) {
        channel(isPost).lightness = amount;
    }

    public void setContrast(boolean isPost, float amount) {
        channel(isPost).contrast = amount;
    }

    public void setNoise(boolean isPost, float amount) {
        channel(isPost).noise = amount;
    }

    public void setScanLines(boolean isPost, float amount) {
        channel(isPost).scanlines = amount;
    }

    public void setExpDarkness(boolean isPost, boolean value) {
        channel(isPost).expDarkness = value;
    }

    public void setExpDesaturation(boolean isPost, boolean value) {
        channel(isPost).expDesaturation = value;
    }

    public void setColorHsl(boolean isPost, int bandIndex, float hue, float saturation, float lightness) {
        channel(isPost).setBand(bandIndex, hue, saturation, lightness);
    }

    private ChannelState channel(boolean isPost) {
        return isPost ? post : pre;
    }

    public static final int BAND_RED     = 0;
    public static final int BAND_YELLOW  = 1;
    public static final int BAND_GREEN   = 2;
    public static final int BAND_TEAL    = 3;
    public static final int BAND_BLUE    = 4;
    public static final int BAND_MAGENTA = 5;

    private static final class ChannelState {

        boolean       colorBlindnessActive;
        float         hueShift;
        float         saturation = 1.0f;
        float         lightness  = 1.0f;
        float         contrast   = 1.0f;
        float         noise;
        float         scanlines;
        boolean       expDarkness;
        boolean       expDesaturation;
        final float[] bandHue    = new float[6];
        final float[] bandSat    = {1f, 1f, 1f, 1f, 1f, 1f};
        final float[] bandLight  = {1f, 1f, 1f, 1f, 1f, 1f};

        void resetToIdentity() {
            colorBlindnessActive = false;
            hueShift = 0.0f;
            saturation = 1.0f;
            lightness = 1.0f;
            contrast = 1.0f;
            noise = 0.0f;
            scanlines = 0.0f;
            expDarkness = false;
            expDesaturation = false;
            for (int i = 0; i < 6; i++) {
                bandHue[i] = 0.0f;
                bandSat[i] = 1.0f;
                bandLight[i] = 1.0f;
            }
        }

        void setBand(int index, float hue, float sat, float light) {
            if (index < 0 || index >= 6) {
                throw new IllegalArgumentException("无效色域索引: " + index);
            }
            bandHue[index] = hue;
            bandSat[index] = sat;
            bandLight[index] = light;
        }

        boolean isIdentity() {
            if (colorBlindnessActive) {
                return false;
            }
            if (Math.abs(hueShift) > EPSILON
                    || Math.abs(saturation - 1.0f) > EPSILON
                    || Math.abs(lightness - 1.0f) > EPSILON
                    || Math.abs(contrast - 1.0f) > EPSILON
                    || Math.abs(noise) > EPSILON
                    || Math.abs(scanlines) > EPSILON) {
                return false;
            }
            for (int i = 0; i < 6; i++) {
                if (Math.abs(bandHue[i]) > EPSILON
                        || Math.abs(bandSat[i] - 1.0f) > EPSILON
                        || Math.abs(bandLight[i] - 1.0f) > EPSILON) {
                    return false;
                }
            }
            return true;
        }

    }

}

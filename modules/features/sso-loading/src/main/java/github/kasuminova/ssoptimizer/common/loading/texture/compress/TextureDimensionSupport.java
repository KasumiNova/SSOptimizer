package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.ssoptimizer.common.render.internal.RenderThreadExecutorImpl;
import github.kasuminova.ssoptimizer.util.math.MathBits;
import org.apache.log4j.Logger;

public final class TextureDimensionSupport {
    private static final Logger LOGGER = Logger.getLogger(TextureDimensionSupport.class);

    private static final int UNKNOWN  = 0;
    private static final int ENABLED  = 1;
    private static final int DISABLED = 2;

    private static volatile int cachedSupport = UNKNOWN;

    private TextureDimensionSupport() {
    }

    public static int textureDimension(final int value) {
        if (value <= 0) {
            return 0;
        }
        if (useNpotTextures()) {
            return value;
        }
        return MathBits.nextPowerOfTwo(Math.max(2, value));
    }

    static boolean useNpotTextures() {
        final int cached = cachedSupport;
        if (cached != UNKNOWN) {
            return cached == ENABLED;
        }

        try {
            final GlCapabilitiesProfile caps = RenderThreadExecutorImpl.shared().invokeAndWait(
                    () -> GlBackend.lwjgl3().probeCapabilities());
            if (caps == GlCapabilitiesProfile.UNKNOWN) {
                return false;
            }
            final boolean supported = caps.npotTexture();
            cachedSupport = supported ? ENABLED : DISABLED;
            return supported;
        } catch (Throwable e) {
            LOGGER.debug("[SSOptimizer] 当前线程无 OpenGL 上下文，NPOT 纹理探测暂按不支持处理: " + e.getMessage());
            return false;
        }
    }

    public static void resetCachedSupport() {
        cachedSupport = UNKNOWN;
    }
}

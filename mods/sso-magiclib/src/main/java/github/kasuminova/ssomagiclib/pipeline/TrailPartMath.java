package github.kasuminova.ssomagiclib.pipeline;

import java.awt.Color;
import java.util.concurrent.ThreadLocalRandom;

public final class TrailPartMath {
    public static final float DEG_TO_RAD = (float) (Math.PI / 180.0);
    private static final float PI_F = (float) Math.PI;
    private static final int COLOR_CACHE_SIZE = 2048;
    private static final int COLOR_CACHE_MASK = COLOR_CACHE_SIZE - 1;
    private static final ThreadLocal<Color[]> THREAD_COLOR_CACHE =
            ThreadLocal.withInitial(() -> new Color[COLOR_CACHE_SIZE]);

    private TrailPartMath() {
    }

    public static float smooth(float value) {
        if (value <= 0.0f) {
            return 0.0f;
        }
        if (value >= 1.0f) {
            return 1.0f;
        }
        return 0.5f - (float) Math.cos(value * PI_F) * 0.5f;
    }

    public static float sizePulseOffset(float lifeRatio, float pulseCount, float pulseWidth) {
        if (pulseWidth == 0.0f || pulseCount == 0.0f) {
            return 0.0f;
        }
        float pulse = lifeRatio * pulseCount;
        if (!Float.isFinite(pulse)) {
            return 0.0f;
        }
        if (pulse > 1.0f) {
            pulse -= (float) Math.floor(pulse);
            if (pulse == 0.0f) {
                pulse = 1.0f;
            }
        }
        if (pulse > 0.5f) {
            pulse = 1.0f - pulse;
        }
        return smooth(pulse * 2.0f) * pulseWidth;
    }

    public static float interpolateOpacity(float spentLifetime,
                                           float inDuration,
                                           float mainDuration,
                                           float outDuration,
                                           float mainOpacity) {
        if (spentLifetime < inDuration) {
            return mainOpacity * spentLifetime / inDuration;
        }
        float fadeOutStart = inDuration + mainDuration;
        if (spentLifetime > fadeOutStart) {
            return mainOpacity * (1.0f - (spentLifetime - fadeOutStart) / outDuration);
        }
        return mainOpacity;
    }

    public static int interpolateRgb(int startRgb, int endRgb, float lifeRatio) {
        int s = startRgb & 0xFFFFFF;
        int e = endRgb & 0xFFFFFF;
        if (s == e) {
            return s;
        }
        float inv = 1.0f - lifeRatio;
        int r = clampByte((int) (((s >>> 16) & 0xFF) * inv + ((e >>> 16) & 0xFF) * lifeRatio));
        int g = clampByte((int) (((s >>> 8) & 0xFF) * inv + ((e >>> 8) & 0xFF) * lifeRatio));
        int b = clampByte((int) ((s & 0xFF) * inv + (e & 0xFF) * lifeRatio));
        return (r << 16) | (g << 8) | b;
    }

    public static int packRgba(int rgb24, int alpha) {
        int r = (rgb24 >>> 16) & 0xFF;
        int g = (rgb24 >>> 8) & 0xFF;
        int b = rgb24 & 0xFF;
        int a = alpha & 0xFF;
        return r | (g << 8) | (b << 16) | (a << 24);
    }

    public static float endpointOpacityFactor(int index, int size) {
        if (index < 2) {
            return index * 0.5f;
        }
        if (index > size - 3) {
            return ((size - 1) - index) * 0.5f;
        }
        return 1.0f;
    }

    public static boolean isPointNearViewport(float x, float y, float radius,
                                              float llx, float lly, float vpMaxX, float vpMaxY) {
        return x + radius >= llx && x - radius <= vpMaxX
                && y + radius >= lly && y - radius <= vpMaxY;
    }

    public static boolean intersectsViewport(float minX, float minY, float maxX, float maxY, float pad,
                                             float llx, float lly, float vpMaxX, float vpMaxY) {
        return maxX + pad >= llx && minX - pad <= vpMaxX
                && maxY + pad >= lly && minY - pad <= vpMaxY;
    }

    public static Color cachedColor(int rgb24) {
        int key = rgb24 & 0xFFFFFF;
        Color[] table = THREAD_COLOR_CACHE.get();
        int slot = (key * 0x9E3779B9) >>> 21 & COLOR_CACHE_MASK;
        Color cached = table[slot];
        if (cached != null && (cached.getRGB() & 0xFFFFFF) == key) {
            return cached;
        }
        Color created = new Color(key);
        table[slot] = created;
        return created;
    }

    public static float nextSignedUnitFloat() {
        return ThreadLocalRandom.current().nextFloat() * 2.0f - 1.0f;
    }

    public static double nextUnitDouble() {
        return ThreadLocalRandom.current().nextDouble();
    }

    private static int clampByte(int value) {
        if (value <= 0) {
            return 0;
        }
        return Math.min(value, 255);
    }
}

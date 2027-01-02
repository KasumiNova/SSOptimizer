package github.kasuminova.ssoptimizer.common.render.decal;

import java.awt.Color;

public final class DecalMath {

    public static final float PI         = (float) Math.PI;
    public static final float TWO_PI     = (float) (Math.PI * 2.0);
    public static final float INV_TWO_PI = (float) (1.0 / (Math.PI * 2.0));
    public static final float INV_255    = 1.0f / 255.0f;

    public static final float DAMAGE_REGION_DECAY_PER_SEC = 1000.0f;
    public static final float DAMAGE_REGION_FULL_DECAY_DT = 255.0f / DAMAGE_REGION_DECAY_PER_SEC;
    public static final float BRIGHTNESS_DECAY_PER_SEC    = 20.0f;

    private static final double LN_FAIL_PROB = Math.log(0.97);
    private static final float  SIN_B        = 4.0f / PI;
    private static final float  SIN_C        = -4.0f / (PI * PI);
    private static final float  SIN_P        = 0.225f;
    private static final float  INV_24_BIT   = 1.0f / 16_777_216.0f;
    private static final float  INV_23_BIT   = 1.0f / 8_388_608.0f;

    private static final Color[] GLOW_COLOR_LUT = new Color[256];
    private static final int[]   GLOW_RGBA_LUT  = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            final int g = (int) (i * 0.65f);
            final int b = (int) (i * 0.25f);
            GLOW_COLOR_LUT[i] = new Color(255, g, b, i);
            GLOW_RGBA_LUT[i] = (255 << 24) | (g << 16) | (b << 8) | i;
        }
    }

    private DecalMath() {
    }

    public static int glowLevel(final float value) {
        if (value <= 0.0f) {
            return 0;
        }
        if (value >= 255.0f) {
            return 255;
        }
        return (int) value;
    }

    public static Color glowColor(final int level) {
        final int clamped = level <= 0 ? 0 : Math.min(level, 255);
        return GLOW_COLOR_LUT[clamped];
    }

    public static Color glowColor(final float value) {
        return GLOW_COLOR_LUT[glowLevel(value)];
    }

    public static int glowRgba(final int level) {
        final int clamped = level <= 0 ? 0 : Math.min(level, 255);
        return GLOW_RGBA_LUT[clamped];
    }

    /**
     * 与原版 BatchQuad 写入颜色缓冲的逻辑一致：RGB 与 Alpha 同步乘以 quadAlpha。
     */
    public static int packPremultRgba(final Color color, final float quadAlpha) {
        final float clampedAlpha = quadAlpha <= 0.0f ? 0.0f : Math.min(quadAlpha, 1.0f);
        if (color == null) {
            final int v = (int) (255.0f * clampedAlpha) & 0xFF;
            return (v << 24) | (v << 16) | (v << 8) | v;
        }
        final int r = clampByte((int) (color.getRed() * clampedAlpha));
        final int g = clampByte((int) (color.getGreen() * clampedAlpha));
        final int b = clampByte((int) (color.getBlue() * clampedAlpha));
        final int a = clampByte((int) (color.getAlpha() * clampedAlpha));
        return (r << 24) | (g << 16) | (b << 8) | a;
    }

    public static int packGlowRgba(final int glowLevel, final float quadAlpha) {
        if (quadAlpha == 1.0f) {
            return glowRgba(glowLevel);
        }
        return packPremultRgba(glowColor(glowLevel), quadAlpha);
    }

    public static float wrapTwoPi(final float angle) {
        // [0, TWO_PI) 快速路径：原归约算法在该区间内 cycles 恒为 0、wrapped 与 angle 逐位相同
        // （已对全部 1,086,918,619 个可表示 float 穷举验证）；加 0.0f 仅用于把 -0.0f 规整为原算法的 +0.0f。
        if (angle >= 0.0f && angle < TWO_PI) {
            return angle + 0.0f;
        }
        return wrapTwoPiReduced(angle);
    }

    /**
     * 原归约算法（保留为独立方法，供测试逐位对照；仅由 {@link #wrapTwoPi} 在快速路径未命中时调用）。
     */
    static float wrapTwoPiReduced(final float angle) {
        if (!Float.isFinite(angle)) {
            return 0.0f;
        }
        final float cycles = (float) Math.floor(angle * INV_TWO_PI);
        float wrapped = angle - cycles * TWO_PI;
        if (wrapped >= TWO_PI || wrapped < 0.0f) {
            wrapped = 0.0f;
        }
        return wrapped;
    }

    public static float fastSin(final float radians) {
        float x = wrapTwoPi(radians);
        if (x > PI) {
            x -= TWO_PI;
        }
        final float y = SIN_B * x + SIN_C * x * Math.abs(x);
        return SIN_P * (y * Math.abs(y) - y) + y;
    }

    public static int xorshift32(int state) {
        if (state == 0) {
            state = 0x9E3779B9;
        }
        state ^= (state << 13);
        state ^= (state >>> 17);
        state ^= (state << 5);
        return state;
    }

    public static int initialSeed(final Object owner) {
        int seed = System.identityHashCode(owner) ^ 0x9E3779B9;
        seed = xorshift32(seed);
        return seed == 0 ? 0x6D2B79F5 : seed;
    }

    /**
     * 将 xorshift32 输出映射到开区间 (0, 1]，用于几何分布对数抽样避免 ln(0)。
     */
    public static float positiveUnitFloat(final int rngState) {
        return ((rngState & 0x7FFFFF) + 1) * INV_23_BIT;
    }

    public static float unitFloat(final int rngState) {
        return (rngState & 0xFFFFFF) * INV_24_BIT;
    }

    public static float damageRegionThreshold(final float factor) {
        return 0.325f * factor + 0.175f;
    }

    /**
     * 按原版每 threshold 秒 3% 独立触发概率的等价几何分布采样下一次触发间隔。
     * k = max(1, ceil(ln(u) / ln(0.97)))，返回 k * threshold。
     */
    public static float sampleGeometricCooldown(final int rngState, final float threshold) {
        final float u = positiveUnitFloat(rngState);
        final int trials = Math.max(1, (int) Math.ceil(Math.log(u) / LN_FAIL_PROB));
        return trials * threshold;
    }

    /**
     * 静止快路径判定：factor 与上次阈值对应的 factor 逐位一致、冷却尚未到期且 dt 为正时，
     * 本帧无需重算阈值/重缩放冷却，只需扣减冷却并衰减残余 intensity。
     */
    public static boolean canFastAdvanceDamageRegion(final float factor, final float lastFactor, final float cooldown, final float dt) {
        return dt > 0.0f && cooldown > dt && factor == lastFactor;
    }

    /**
     * 与 DamageRegion.advance 衰减分支逐位一致的 intensity 衰减；非正值保持原值。
     */
    public static float decayDamageRegionIntensity(final float intensity, final float dt) {
        if (intensity > 0.0f) {
            final float next = intensity - DAMAGE_REGION_DECAY_PER_SEC * dt;
            return next > 0.0f ? next : 0.0f;
        }
        return intensity;
    }

    public static float advanceOffscreenBrightness(final float brightness, final float fadeRate, final float totalDt) {
        if (brightness <= 0.0f || totalDt <= 0.0f) {
            return Math.max(0.0f, brightness);
        }
        final float next = brightness - totalDt * BRIGHTNESS_DECAY_PER_SEC * fadeRate;
        return next > 0.0f ? next : 0.0f;
    }

    public static float advanceOffscreenIntensity(final float intensity, final float totalDt) {
        if (intensity <= 0.0f || totalDt >= DAMAGE_REGION_FULL_DECAY_DT) {
            return 0.0f;
        }
        final float next = intensity - DAMAGE_REGION_DECAY_PER_SEC * totalDt;
        return next > 0.0f ? next : 0.0f;
    }

    private static int clampByte(final int value) {
        if (value <= 0) {
            return 0;
        }
        return Math.min(value, 255);
    }

}

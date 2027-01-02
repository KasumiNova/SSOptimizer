package github.kasuminova.ssoptimizer.common.render.entity;

/**
 * 与 {@link java.util.Random} 48 位线性同余公式完全等价的栈上无分配伪随机数器，
 * 供工作线程只读消费 {@code JitterRenderer.seed}，消除共享 {@code Random} 写竞争。
 */
public final class JitterPrng {

    private static final long  MULTIPLIER = 0x5DEECE66DL;
    private static final long  ADDEND     = 0xBL;
    private static final long  MASK       = (1L << 48) - 1L;
    private static final float INV_24     = 1.0f / (float) (1 << 24);

    private long state;

    public JitterPrng(final long seed) {
        this.state = initialScramble(seed);
    }

    public static long initialScramble(final long seed) {
        return (seed ^ MULTIPLIER) & MASK;
    }

    public void setSeed(final long seed) {
        this.state = initialScramble(seed);
    }

    public float nextFloat() {
        this.state = (this.state * MULTIPLIER + ADDEND) & MASK;
        return ((int) (this.state >>> 24)) * INV_24;
    }

    /**
     * 按 {@code JitterRenderer.render(Sprite, float, float, float, float, int)} 的精确公式生成单次偏移并写入 {@code out[0..1]}。
     */
    public void nextJitterOffset(final float minRange,
                                 final float maxRange,
                                 final boolean circular,
                                 final boolean hasDirection,
                                 final float dirX,
                                 final float dirY,
                                 final float jitterLength,
                                 final float[] out) {
        float dirOffX = 0.0f;
        float dirOffY = 0.0f;
        float scale = 1.0f;
        if (hasDirection) {
            final float t = nextFloat();
            final float len = t * t * jitterLength;
            dirOffX = dirX * len;
            dirOffY = dirY * len;
            scale = 0.1f + t * 0.9f;
        }
        float ox;
        float oy;
        if (circular) {
            final float dist = minRange + (maxRange - minRange) * nextFloat();
            final double angle = Math.toRadians(nextFloat() * 360.0f);
            ox = (float) Math.cos(angle) * dist;
            oy = (float) Math.sin(angle) * dist;
        } else if (minRange <= 0.0f) {
            ox = nextFloat() * maxRange - maxRange * 0.5f;
            oy = nextFloat() * maxRange - maxRange * 0.5f;
        } else {
            final float span = maxRange - minRange;
            ox = nextFloat() * span + minRange;
            oy = nextFloat() * span + minRange;
            if (ox < minRange) {
                ox = minRange;
            }
            if (oy < minRange) {
                oy = minRange;
            }
            ox *= Math.signum(nextFloat() - 0.5f);
            oy *= Math.signum(nextFloat() - 0.5f);
        }
        out[0] = ox * scale + dirOffX;
        out[1] = oy * scale + dirOffY;
    }

    /**
     * 按 {@code Ship.renderJitterUnder} 与 {@code Ship.render} 模块/护盾抖动循环的内联公式生成偏移。
     */
    public void nextShipJitterOffset(final float minRange, final float maxRange, final float[] out) {
        if (minRange <= 0.0f) {
            out[0] = nextFloat() * maxRange - maxRange * 0.5f;
            out[1] = nextFloat() * maxRange - maxRange * 0.5f;
            return;
        }
        final float span = maxRange - minRange;
        float ox = nextFloat() * span + minRange;
        float oy = nextFloat() * span + minRange;
        if (ox < minRange) {
            ox = minRange;
        }
        if (oy < minRange) {
            oy = minRange;
        }
        ox *= Math.signum(nextFloat() - 0.5f);
        oy *= Math.signum(nextFloat() - 0.5f);
        out[0] = ox;
        out[1] = oy;
    }

}

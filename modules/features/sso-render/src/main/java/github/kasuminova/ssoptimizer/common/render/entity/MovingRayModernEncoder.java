package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.graphics.Sprite;
import com.fs.starfarer.api.loading.ProjectileSpawnType;
import com.fs.starfarer.renderers.ProjectileRenderer;
import com.fs.starfarer.renderers.ShineRenderer;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShineRendererAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.SpriteUvAccessor;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;

/**
 * {@code MovingRay.render} 在 {@code BALLISTIC_AS_BEAM} 分支上的纯只读几何与颜色展开。
 */
public final class MovingRayModernEncoder {

    private MovingRayModernEncoder() {
    }

    /**
     * 仅 {@code BALLISTIC_AS_BEAM} 走 {@code ProjectileRenderer.render}；{@code BEAM} 需由原版光束路径处理。
     */
    public static boolean isSupportedSpawnType(final @Nullable ProjectileSpawnType spawnType) {
        return spawnType == ProjectileSpawnType.BALLISTIC_AS_BEAM;
    }

    /**
     * 与原版 {@code fringeColor.getAlpha() > 0 || coreColor.getAlpha() > 0} 等价。
     */
    public static boolean hasVisibleColor(final @Nullable Color fringeColor, final @Nullable Color coreColor) {
        return fringeColor != null && coreColor != null
                && (fringeColor.getAlpha() > 0 || coreColor.getAlpha() > 0);
    }

    /**
     * 原版亮度：{@code getBrightness()} 基础上，当射线长度小于 maxPulseLength 时按比例衰减。
     */
    public static float computeBrightness(final float baseBrightness,
                                          final float pulseLength,
                                          final float maxPulseLength) {
        float brightness = baseBrightness;
        if (pulseLength < maxPulseLength) {
            brightness *= pulseLength / maxPulseLength;
        }
        return brightness;
    }

    /**
     * 用原版 {@code Utils.getDistance} 相同的 float 算术求 from/to 距离。
     */
    public static float distance(final Vector2f from, final Vector2f to) {
        final float dx = from.x - to.x;
        final float dy = from.y - to.y;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    /**
     * 主线程/工作线程均只读地预检全部贴图就绪（含 ShineRenderer 辉光精灵），避免先写后回退。
     */
    public static boolean areTexturesReady(final @Nullable ShineRenderer shine,
                                           final ProjectileRenderer.@Nullable ProjectileAnimator animator,
                                           final long readyTexGen) {
        if (shine != null) {
            final Sprite glow = ((ShineRendererAccessor) shine).ssoptimizer$getGlowSprite();
            if (glow != null && (((SpriteUvAccessor) glow).ssoptimizer$isTexClamp()
                    || ModernSpriteGeometry.peekSpriteTextureId(glow, readyTexGen) < 0)) {
                return false;
            }
        }
        return BallisticProjectileEncoder.areTexturesReady(animator, readyTexGen);
    }

    /**
     * 编码顺序与原版一致：先在 {@code to} 输出辉光，再由共享弹道编码器输出 body/trail。
     */
    public static ModernRenderOutcome encode(final CommandEncoder encoder,
                                             final ProjectileRenderer.@Nullable ProjectileAnimator animator,
                                             final @Nullable Vector2f velocity,
                                             final @Nullable Color fringeColor,
                                             final @Nullable Color coreColor,
                                             final @Nullable Vector2f from,
                                             final @Nullable Vector2f to,
                                             final float width,
                                             final float coreWidthMult,
                                             final float baseBrightness,
                                             final float maxPulseLength,
                                             final @Nullable ShineRenderer shine,
                                             final long readyTexGen) {
        if (animator == null || fringeColor == null || coreColor == null
                || from == null || to == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        if (!hasVisibleColor(fringeColor, coreColor)) {
            return ModernRenderOutcome.SKIPPED;
        }
        if (!areTexturesReady(shine, animator, readyTexGen)) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final float pulseLength = distance(from, to);
        final float brightness = computeBrightness(baseBrightness, pulseLength, maxPulseLength);
        boolean encodedAny = false;
        if (shine != null) {
            final ModernRenderOutcome shineOut = ModernSpriteGeometry.emitShine(
                    encoder, shine, readyTexGen, to.x, to.y, brightness, false);
            if (shineOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny = shineOut == ModernRenderOutcome.ENCODED;
        }
        final ModernRenderOutcome bodyOut = BallisticProjectileEncoder.encode(
                encoder, animator, velocity, fringeColor, coreColor,
                to, from, width, coreWidthMult, brightness, readyTexGen);
        if (bodyOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        return (encodedAny || bodyOut == ModernRenderOutcome.ENCODED)
                ? ModernRenderOutcome.ENCODED
                : ModernRenderOutcome.SKIPPED;
    }

}

package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;

/**
 * 不可变的混合模式描述，包含开关、RGB 与 Alpha 独立因子以及混合方程。
 */
@ExperimentalFlareApi
public record BlendMode(
        boolean enabled,
        int srcRgb,
        int dstRgb,
        int srcAlpha,
        int dstAlpha,
        int equationRgb,
        int equationAlpha
) {

    /**
     * 表示现代域不修改当前混合方程，沿用兼容域已设置的混合方程。
     * {@code equationRgb} 与 {@code equationAlpha} 必须成对使用该常量，禁止仅单侧设为该值。
     */
    public static final int INHERIT_EQUATION = 0;

    public BlendMode {
        if ((equationRgb == INHERIT_EQUATION) != (equationAlpha == INHERIT_EQUATION)) {
            throw new IllegalArgumentException(
                    "equationRgb 与 equationAlpha 必须同时为 INHERIT_EQUATION 或同时为有效混合方程: "
                            + "equationRgb=" + equationRgb + ", equationAlpha=" + equationAlpha
            );
        }
    }

    /**
     * 关闭混合。
     */
    public static final BlendMode DISABLED = new BlendMode(
            false,
            GL11.GL_ONE,
            GL11.GL_ZERO,
            GL11.GL_ONE,
            GL11.GL_ZERO,
            GL14.GL_FUNC_ADD,
            GL14.GL_FUNC_ADD
    );

    /**
     * 标准透明度混合（{@code SRC_ALPHA / ONE_MINUS_SRC_ALPHA}）。
     */
    public static final BlendMode ALPHA = new BlendMode(
            true,
            GL11.GL_SRC_ALPHA,
            GL11.GL_ONE_MINUS_SRC_ALPHA,
            GL11.GL_SRC_ALPHA,
            GL11.GL_ONE_MINUS_SRC_ALPHA,
            GL14.GL_FUNC_ADD,
            GL14.GL_FUNC_ADD
    );

    /**
     * 预乘透明度混合（{@code ONE / ONE_MINUS_SRC_ALPHA}）。
     */
    public static final BlendMode PREMULTIPLIED_ALPHA = new BlendMode(
            true,
            GL11.GL_ONE,
            GL11.GL_ONE_MINUS_SRC_ALPHA,
            GL11.GL_ONE,
            GL11.GL_ONE_MINUS_SRC_ALPHA,
            GL14.GL_FUNC_ADD,
            GL14.GL_FUNC_ADD
    );

    /**
     * 加法混合（{@code SRC_ALPHA / ONE}）。
     */
    public static final BlendMode ADDITIVE = new BlendMode(
            true,
            GL11.GL_SRC_ALPHA,
            GL11.GL_ONE,
            GL11.GL_SRC_ALPHA,
            GL11.GL_ONE,
            GL14.GL_FUNC_ADD,
            GL14.GL_FUNC_ADD
    );

    /**
     * 构造使用 {@code GL_FUNC_ADD} 且 RGB 与 Alpha 共享因子的开启态混合模式。
     */
    public static BlendMode of(final int srcFactor, final int dstFactor) {
        return new BlendMode(true, srcFactor, dstFactor, srcFactor, dstFactor, GL14.GL_FUNC_ADD, GL14.GL_FUNC_ADD);
    }

    /**
     * 构造使用类型安全混合因子与加法方程的开启态混合模式。
     */
    public static BlendMode of(final BlendFactor srcFactor, final BlendFactor dstFactor) {
        return of(srcFactor.glFactor(), dstFactor.glFactor());
    }

    /**
     * 构造使用类型安全混合因子与混合方程的开启态混合模式。
     */
    public static BlendMode of(final BlendFactor srcFactor,
                               final BlendFactor dstFactor,
                               final BlendEquation equation) {
        final int eq = equation.glEquation();
        return new BlendMode(true, srcFactor.glFactor(), dstFactor.glFactor(),
                srcFactor.glFactor(), dstFactor.glFactor(), eq, eq);
    }

    /**
     * 构造使用 {@code GL_FUNC_ADD} 且 RGB 与 Alpha 分离因子的开启态混合模式。
     */
    public static BlendMode ofSeparate(final int srcRgb, final int dstRgb, final int srcAlpha, final int dstAlpha) {
        return new BlendMode(true, srcRgb, dstRgb, srcAlpha, dstAlpha, GL14.GL_FUNC_ADD, GL14.GL_FUNC_ADD);
    }

    /**
     * 构造使用类型安全分离混合因子与加法方程的开启态混合模式。
     */
    public static BlendMode ofSeparate(final BlendFactor srcRgb,
                                       final BlendFactor dstRgb,
                                       final BlendFactor srcAlpha,
                                       final BlendFactor dstAlpha) {
        return ofSeparate(srcRgb.glFactor(), dstRgb.glFactor(), srcAlpha.glFactor(), dstAlpha.glFactor());
    }

    /**
     * 构造继承当前混合方程且 RGB 与 Alpha 共享因子的开启态混合模式。
     */
    public static BlendMode ofInheritingEquation(final int srcFactor, final int dstFactor) {
        return new BlendMode(true, srcFactor, dstFactor, srcFactor, dstFactor, INHERIT_EQUATION, INHERIT_EQUATION);
    }

    /**
     * 构造继承当前混合方程的类型安全混合模式。
     */
    public static BlendMode ofInheritingEquation(final BlendFactor srcFactor, final BlendFactor dstFactor) {
        return ofInheritingEquation(srcFactor.glFactor(), dstFactor.glFactor());
    }

    /**
     * 反向减法 + 加法因子（用于星云/负片粒子）。
     */
    public static final BlendMode REVERSE_SUBTRACT_ADDITIVE = of(BlendFactor.SRC_ALPHA, BlendFactor.ONE, BlendEquation.REVERSE_SUBTRACT);

    /**
     * 反向减法 + 标准透明度因子。
     */
    public static final BlendMode REVERSE_SUBTRACT_ALPHA = of(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA, BlendEquation.REVERSE_SUBTRACT);

    /**
     * 继承混合方程的加法混合。
     */
    public static final BlendMode ADDITIVE_INHERIT_EQUATION = ofInheritingEquation(BlendFactor.SRC_ALPHA, BlendFactor.ONE);

    /**
     * 继承混合方程的标准透明度混合。
     */
    public static final BlendMode ALPHA_INHERIT_EQUATION = ofInheritingEquation(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA);

}

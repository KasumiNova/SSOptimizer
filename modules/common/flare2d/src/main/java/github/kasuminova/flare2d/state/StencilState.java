package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.ExperimentalFlareApi;

import java.util.Objects;

/**
 * 不可变的完整声明式模板测试状态，支持沿用兼容域、强制关闭、仅开启或完整指定模板函数/操作/写掩码。
 */
@ExperimentalFlareApi
public record StencilState(
        StencilMode mode,
        boolean overrideParameters,
        CompareFunc func,
        int ref,
        int readMask,
        int writeMask,
        StencilOp stencilFail,
        StencilOp depthFail,
        StencilOp depthPass
) {

    /**
     * 沿用兼容域当前的模板开关与参数。
     */
    public static final StencilState INHERIT = new StencilState(
            StencilMode.INHERIT, false, CompareFunc.ALWAYS, 0, 0xFF, 0xFF,
            StencilOp.KEEP, StencilOp.KEEP, StencilOp.KEEP
    );

    /**
     * 强制关闭模板测试，退出后还原兼容域。
     */
    public static final StencilState DISABLED = new StencilState(
            StencilMode.DISABLED, false, CompareFunc.ALWAYS, 0, 0xFF, 0xFF,
            StencilOp.KEEP, StencilOp.KEEP, StencilOp.KEEP
    );

    /**
     * 强制开启模板测试并沿用兼容域既有模板参数。
     */
    public static final StencilState ENABLED_INHERIT_PARAMS = new StencilState(
            StencilMode.ENABLED, false, CompareFunc.ALWAYS, 0, 0xFF, 0xFF,
            StencilOp.KEEP, StencilOp.KEEP, StencilOp.KEEP
    );

    public StencilState {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(func, "func");
        Objects.requireNonNull(stencilFail, "stencilFail");
        Objects.requireNonNull(depthFail, "depthFail");
        Objects.requireNonNull(depthPass, "depthPass");
    }

    public static StencilState fromMode(final StencilMode mode) {
        return switch (Objects.requireNonNull(mode, "mode")) {
            case INHERIT -> INHERIT;
            case DISABLED -> DISABLED;
            case ENABLED -> ENABLED_INHERIT_PARAMS;
        };
    }

    /**
     * 构造开启模板测试并显式覆盖比较函数、掩码与模板操作的完整状态。
     */
    public static StencilState enabled(final CompareFunc func,
                                       final int ref,
                                       final int readMask,
                                       final int writeMask,
                                       final StencilOp stencilFail,
                                       final StencilOp depthFail,
                                       final StencilOp depthPass) {
        return new StencilState(
                StencilMode.ENABLED, true, func, ref, readMask, writeMask, stencilFail, depthFail, depthPass
        );
    }

    /**
     * 构造开启模板测试且使用默认全位写掩码 {@code 0xFF} 的状态。
     */
    public static StencilState enabled(final CompareFunc func,
                                       final int ref,
                                       final int readMask,
                                       final StencilOp op) {
        return enabled(func, ref, readMask, 0xFF, op, op, op);
    }

}

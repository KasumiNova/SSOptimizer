package github.kasuminova.ssoptimizer.common.render.shield;

import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.ssoptimizer.common.render.entity.ModernRenderOutcome;
import org.jspecify.annotations.Nullable;

import java.awt.Color;

/**
 * 护盾无副作用世界空间编码接口，供并行舰船渲染与护盾抖动直接复用。
 */
public interface ShieldModernState {

    /**
     * 在给定世界坐标偏移下将护盾几何写入 {@code encoder}，不修改护盾颜色或混合状态。
     */
    ModernRenderOutcome ssoptimizer$encodeWorldSpace(float amount,
                                                     float shipWorldX,
                                                     float shipWorldY,
                                                     @Nullable Color innerColorOverride,
                                                     @Nullable Color ringColorOverride,
                                                     boolean forceAdditive,
                                                     long readyTexGen,
                                                     CommandEncoder encoder);

}

package github.kasuminova.ssoptimizer.common.render.entity;

import github.kasuminova.flare2d.command.CommandEncoder;

/**
 * 等离子弹在自定义世界位置与透明度下的无副作用编码接口，供 {@code PlasmaWeapon} 充能预览直接复用。
 */
public interface PlasmaShotModernState {

    ModernRenderOutcome ssoptimizer$encodeAt(float worldX,
                                             float worldY,
                                             float alphaMult,
                                             long readyTexGen,
                                             CommandEncoder encoder);

}

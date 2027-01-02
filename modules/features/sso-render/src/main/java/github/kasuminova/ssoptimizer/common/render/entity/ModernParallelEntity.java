package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatViewport;
import github.kasuminova.flare2d.command.CommandEncoder;

/**
 * 战斗实体现代并行渲染接口。实现类不得修改原版 {@code render} 方法语义，
 * 并必须保证 {@link #ssoptimizer$encodeModern} 为严格只读操作。
 */
public interface ModernParallelEntity {

    /**
     * 返回当前实体属于重任务、轻微块还是空跳过。
     */
    ModernEntityKind ssoptimizer$modernEntityKind();

    /**
     * 主线程资格判定：返回当前图层与视口下能否走现代并行路径。
     * 不得分配临时对象或触发 GL 录制。
     */
    boolean ssoptimizer$canRenderModernParallel(CombatEngineLayers layer, CombatViewport viewport);

    /**
     * 仅在开启 JFR 诊断事件且 {@link #ssoptimizer$canRenderModernParallel} 返回 {@code false} 时调用，
     * 返回可读的回退原因标识。正常未开启诊断时不会触发。
     */
    default String ssoptimizer$parallelFallbackReason(final CombatEngineLayers layer, final CombatViewport viewport) {
        return getClass().getSimpleName() + ":ineligible";
    }

    /**
     * 主线程可见性与图集预重映射完成后的只读纹理就绪检查。
     * 返回 {@code false} 时直接将单个实体路由到安全串行段，避免进入工作线程后中断并作废整组轻量微块。
     */
    default boolean ssoptimizer$areTexturesReady(final long readyTexGen) {
        return true;
    }

    /**
     * 仅在开启 JFR 诊断事件且 {@link #ssoptimizer$areTexturesReady(long)} 返回 {@code false} 时调用。
     */
    default String ssoptimizer$textureFallbackReason(final long readyTexGen) {
        return getClass().getSimpleName() + ":texUnready";
    }

    /**
     * 主线程视锥裁剪与极轻量状态同步（例如更新 {@code Ship.visible}）。
     * 返回 {@code false} 表示本帧不可见，可直接跳过编码。
     */
    boolean ssoptimizer$prepareMainThreadVisibility(CombatEngineLayers layer, CombatViewport viewport);

    /**
     * 工作线程纯只读编码：将当前实体在指定图层上的全部几何写入世界空间 {@code encoder}。
     * 严禁修改任何游戏对象字段、严禁调用 {@code Sprite.set*} 或触发纹理上传。
     */
    ModernRenderOutcome ssoptimizer$encodeModern(CombatEngineLayers layer,
                                                 CombatViewport viewport,
                                                 long readyTexGen,
                                                 CommandEncoder encoder);

}

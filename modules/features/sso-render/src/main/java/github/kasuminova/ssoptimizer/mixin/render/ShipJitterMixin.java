package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.util.GLListManager;
import com.fs.graphics.util.GLListManager.GLListToken;
import github.kasuminova.ssoptimizer.common.render.parallel.ShipJitterReplay;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * 将 {@code Ship} 中 4 处局部 jitter 显示列表重定向至线程私有的 {@link ShipJitterReplay}，
 * 解除对静态非线程安全 {@link GLListManager} 的依赖并消除每帧 Display List 编译开销。
 */
@Mixin(targets = GameClassNames.SHIP_DOTTED)
public abstract class ShipJitterMixin {
    @Redirect(
            method = {
                    "renderJitterUnder(Lcom/fs/starfarer/combat/CombatViewport;)V",
                    "render(Lcom/fs/starfarer/api/combat/CombatEngineLayers;Lcom/fs/starfarer/combat/CombatViewport;Z)V"
            },
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/graphics/util/GLListManager;callList(Lcom/fs/graphics/util/GLListManager$GLListToken;)Z"
            ),
            remap = false
    )
    private boolean ssoptimizer$callJitterList(final GLListToken token) {
        return ShipJitterReplay.callList(token);
    }

    @Redirect(
            method = {
                    "renderJitterUnder(Lcom/fs/starfarer/combat/CombatViewport;)V",
                    "render(Lcom/fs/starfarer/api/combat/CombatEngineLayers;Lcom/fs/starfarer/combat/CombatViewport;Z)V"
            },
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/graphics/util/GLListManager;beginList()Lcom/fs/graphics/util/GLListManager$GLListToken;"
            ),
            remap = false
    )
    private GLListToken ssoptimizer$beginJitterList() {
        return ShipJitterReplay.beginList();
    }

    @Redirect(
            method = {
                    "renderJitterUnder(Lcom/fs/starfarer/combat/CombatViewport;)V",
                    "render(Lcom/fs/starfarer/api/combat/CombatEngineLayers;Lcom/fs/starfarer/combat/CombatViewport;Z)V"
            },
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/graphics/util/GLListManager;endList()V"
            ),
            remap = false
    )
    private void ssoptimizer$endJitterList() {
        ShipJitterReplay.endList();
    }
}

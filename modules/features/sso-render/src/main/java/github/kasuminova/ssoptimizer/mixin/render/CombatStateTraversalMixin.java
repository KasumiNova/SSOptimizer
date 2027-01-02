package github.kasuminova.ssoptimizer.mixin.render;

import github.kasuminova.ssoptimizer.common.render.CombatStateTraversalHook;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * RenderThreadRedirectTransformer 先于 Mixin 把 traverse 内的 GL11.glFinish 改写为 bridge 调用，
 * 因此本 Mixin 直接以 bridge 的 GL11 为重定向目标。
 */
@Mixin(targets = GameClassNames.COMBAT_STATE_DOTTED)
public abstract class CombatStateTraversalMixin {

    @Redirect(
            method = "traverse()Ljava/lang/String;",
            at = @At(value = "INVOKE", target = "Lgithub/kasuminova/flare2d/bridge/opengl/mirror/GL11;glFinish()V"),
            remap = false
    )
    private void ssoptimizer$callFinishIfEnabled() {
        CombatStateTraversalHook.callFinishIfEnabled();
    }

}

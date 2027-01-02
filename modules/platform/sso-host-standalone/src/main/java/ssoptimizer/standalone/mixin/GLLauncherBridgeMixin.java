package ssoptimizer.standalone.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * {@link GLLauncherMixin} 的渲染线程分离变体，目标调用已被 RenderThreadRedirectTransformer 重定向到 bridge.opengl.Display。
 */
@Mixin(targets = "com.fs.starfarer.launcher.opengl.GLLauncher", remap = false)
public abstract class GLLauncherBridgeMixin {

    @Redirect(
            method = "prepare()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lgithub/kasuminova/flare2d/bridge/opengl/mirror/Display;update(Z)V"
            )
    )
    private void ssoptimizer$skipIncompletePreparePresent(boolean processMessages) {
        // 加载完成后由 BaseGameState.traverse() 正式首帧呈递。
    }

}

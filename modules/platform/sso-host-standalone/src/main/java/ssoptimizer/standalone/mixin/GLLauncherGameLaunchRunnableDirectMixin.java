package ssoptimizer.standalone.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ssoptimizer.standalone.host.StandaloneStage;

/**
 * 未开启渲染线程分离时，在 Display.destroy() 后销毁启动器对应的 SDL 窗口；
 * 渲染线程分离模式下已由 bridge.opengl.Display.destroy() 在渲染线程内完成销毁。
 */
@Mixin(targets = "com.fs.starfarer.launcher.opengl.GLLauncher$GameLaunchRunnable", remap = false)
public abstract class GLLauncherGameLaunchRunnableDirectMixin {

    @Inject(
            method = "run()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/opengl/Display;destroy()V",
                    shift = At.Shift.AFTER
            )
    )
    private void ssoptimizer$destroyLauncherWindow(CallbackInfo ci) {
        StandaloneStage.destroyWindowIfPresent();
    }

}

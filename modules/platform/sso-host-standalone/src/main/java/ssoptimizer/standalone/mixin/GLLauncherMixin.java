package ssoptimizer.standalone.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * GLLauncher.prepare() 在加载背景与构建按钮 UI 前会调用两次 Display.update(true) 呈递半成品占位画面
 * （首次调用时 panel 为空，仅绘制青蓝纯色块），在 Wayland 下会导致窗口提前显示并闪现异常首帧。
 * 跳过加载期的中途呈递，待 prepare() 全部贴图与控件就绪后于正式首帧一次性显示。
 */
@Mixin(targets = "com.fs.starfarer.launcher.opengl.GLLauncher", remap = false)
public abstract class GLLauncherMixin {

    @Redirect(
            method = "prepare()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/opengl/Display;update(Z)V"
            )
    )
    private void ssoptimizer$skipIncompletePreparePresent(boolean processMessages) {
        // 加载完成后由 BaseGameState.traverse() 正式首帧呈递。
    }

}

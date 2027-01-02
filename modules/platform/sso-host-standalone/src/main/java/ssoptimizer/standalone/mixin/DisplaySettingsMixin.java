package ssoptimizer.standalone.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ssoptimizer.standalone.host.StandaloneStage;

/**
 * 两阶段独立启动与直接启动路径会跳过 GLLauncher / StarfarerLauncherUI，导致游戏进程中的
 * DisplaySettings 桌面宽高比字段保持 0，全屏模式下 TitleScreenState 与 CombatState 会算出
 * 宽度为 0、worldXtoScreenX 为 Infinity 的战斗视口。读取该字段时若尚未初始化则按桌面模式补全。
 */
@SuppressWarnings("UnicodeInCode")
@Mixin(targets = "com.fs.starfarer.settings.DisplaySettings", remap = false)
public abstract class DisplaySettingsMixin {

    @Shadow
    private float screenWidthPixels;

    @Shadow
    private float screenHeightPixels;

    @Shadow
    private float Ò00000;

    @Inject(method = "class()F", at = @At("HEAD"))
    private void ssoptimizer$ensureDesktopAspectRatio(CallbackInfoReturnable<Float> cir) {
        if (!Float.isFinite(this.Ò00000) || this.Ò00000 <= 0.0f) {
            this.Ò00000 = StandaloneStage.resolveDesktopAspectRatio(
                    this.screenWidthPixels,
                    this.screenHeightPixels);
        }
    }

}

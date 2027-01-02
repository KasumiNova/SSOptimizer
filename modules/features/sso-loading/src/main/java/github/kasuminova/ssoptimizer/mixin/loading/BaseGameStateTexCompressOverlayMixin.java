package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionOverlayRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 在每帧状态主渲染完成之后于全屏顶层叠加绘制 BC 纹理压缩进度条。
 */
@Mixin(targets = "com.fs.starfarer.BaseGameState", remap = false)
public abstract class BaseGameStateTexCompressOverlayMixin {

    @Shadow(remap = false)
    public abstract boolean isLauncherMode();

    @Inject(
            method = "traverse()Ljava/lang/String;",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/BaseGameState;render(F)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void ssoptimizer$renderTexCompressOverlay(final CallbackInfoReturnable<String> cir) {
        if (!isLauncherMode()) {
            TextureCompressionOverlayRenderer.renderOverlay();
        }
    }

}

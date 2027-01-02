package github.kasuminova.ssoptimizer.mixin.ime;

import github.kasuminova.ssoptimizer.common.ime.core.TextFieldImeHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 在每帧状态主渲染完成之后于全屏顶层叠加绘制 Starsector 风格的输入法候选框，避免被输入框父级 Scissor 裁切。
 */
@Mixin(targets = "com.fs.starfarer.BaseGameState", remap = false)
public abstract class BaseGameStateImeOverlayMixin {

    @Inject(
            method = "traverse()Ljava/lang/String;",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/BaseGameState;render(F)V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void ssoptimizer$renderImeCandidatePanel(final CallbackInfoReturnable<String> cir) {
        TextFieldImeHooks.renderCandidatePanelOverlay();
    }

}

package github.kasuminova.ssoptimizer.mixin.ime;

import github.kasuminova.ssoptimizer.common.ime.core.TextFieldImeHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@code CombatState} 独立实现了主循环与 UI 渲染，不走 {@code BaseGameState.traverse()}；
 * 在战斗主循环渲染完全部 HUD/弹窗之后、轮询输入事件之前叠加绘制 Starsector 风格输入法候选框。
 */
@Mixin(targets = "com.fs.starfarer.combat.CombatState", remap = false)
public abstract class CombatStateImeOverlayMixin {

    @Inject(
            method = "traverse()Ljava/lang/String;",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/util/InputState;getEvents()Lcom/fs/starfarer/util/InputEventList;",
                    shift = At.Shift.BEFORE
            ),
            remap = false
    )
    private void ssoptimizer$renderImeCandidatePanelInCombat(final CallbackInfoReturnable<String> cir) {
        TextFieldImeHooks.renderCandidatePanelOverlay();
    }

}

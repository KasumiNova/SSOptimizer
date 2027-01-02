package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.CombatHudStatus.StatusListManager;
import com.fs.starfarer.CombatRadarHud.CombatMessagePanel;
import com.fs.starfarer.settings.StarfarerSettings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(value = CombatMessagePanel.class, remap = false)
public abstract class CombatMessagePanelCullMixin {

    @Shadow
    private List<?> messages;

    @Inject(method = "render(FFF)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$skipEmptyOrTransparentPanel(final float x,
                                                         final float y,
                                                         final float alphaMult,
                                                         final CallbackInfo ci) {
        if (alphaMult <= 0.001f || this.messages == null || this.messages.isEmpty()) {
            ci.cancel();
        }
    }

    @Redirect(
            method = "render(FFF)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/CombatHudStatus/StatusListManager;setPositionsBottomAligned(FFF)V"
            ),
            remap = false
    )
    private void ssoptimizer$cullOffscreenOrTransparentMessage(final StatusListManager manager,
                                                               final float x,
                                                               final float y,
                                                               final float alpha) {
        if (alpha <= 0.001f) {
            return;
        }
        final float lineH = Math.max(manager.getLineHeight(), 1.0f);
        final float margin = lineH * 4.0f;
        // 屏幕左下角为 (0, 0)，消息从顶部向下排布，y 为该消息上边界。
        if (y < -margin) {
            return;
        }
        final float totalH = lineH * Math.max(1, manager.getRowCount());
        if (y - totalH > StarfarerSettings.getScreenHeight() + margin) {
            return;
        }
        manager.setPositionsBottomAligned(x, y, alpha);
    }

}

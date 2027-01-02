package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.ui.Panel;
import com.fs.starfarer.ui.UIComponent;
import github.kasuminova.ssoptimizer.common.render.ui.UiScissorClip;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = Panel.class, remap = false)
public abstract class PanelRenderCullMixin {

    @Redirect(
            method = "renderImpl(F)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/ui/UIComponent;render(F)V"
            ),
            remap = false
    )
    private void ssoptimizer$renderChildIfVisible(final UIComponent child, final float alphaMult) {
        if (UiScissorClip.shouldSkipPanelChild(child)) {
            UiScissorClip.notifySkippedChild(child);
            return;
        }
        child.render(alphaMult);
    }

}

package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.renderers.ShipTargetReticle;
import com.fs.starfarer.ui.Panel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ShipTargetReticle.class, remap = false)
public abstract class ShipTargetReticleSecondaryMixin {

    @Shadow
    private Panel targetInfoPanel;

    @Shadow
    private Panel identityPanel;

    @Shadow
    private Panel rangeSpeedPanel;

    @Shadow
    private boolean secondary;

    @Shadow
    protected abstract void updateRangeSpeedPanel();

    @Shadow
    protected abstract void updateTargetPanel();

    @Unique
    private boolean ssoptimizer$skippedSecondaryPanels;

    @Redirect(
            method = "advance(F)V",
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/ui/Panel;advance(F)V"),
            remap = false
    )
    private void ssoptimizer$skipHiddenSecondaryPanels(final Panel panel, final float dt) {
        if (this.secondary && (panel == this.targetInfoPanel
                || panel == this.identityPanel
                || panel == this.rangeSpeedPanel)) {
            this.ssoptimizer$skippedSecondaryPanels = true;
            return;
        }
        panel.advance(dt);
    }

    @Redirect(
            method = "advance(F)V",
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/renderers/ShipTargetReticle;updateTargetPanel()V"),
            remap = false
    )
    private void ssoptimizer$skipSecondaryTargetPanelUpdate(final ShipTargetReticle self) {
        if (this.secondary) {
            this.ssoptimizer$skippedSecondaryPanels = true;
            return;
        }
        this.ssoptimizer$skippedSecondaryPanels = false;
        this.updateTargetPanel();
    }

    @Inject(method = "setSecondary(Z)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$syncPanelsOnPrimarySwitch(final boolean value, final CallbackInfo ci) {
        if (!this.secondary && this.ssoptimizer$skippedSecondaryPanels) {
            this.ssoptimizer$skippedSecondaryPanels = false;
            if (this.targetInfoPanel != null) {
                this.targetInfoPanel.advance(0.0f);
            }
            if (this.identityPanel != null) {
                this.identityPanel.advance(0.0f);
            }
            if (this.rangeSpeedPanel != null) {
                this.rangeSpeedPanel.advance(0.0f);
            }
            this.updateRangeSpeedPanel();
            this.updateTargetPanel();
        }
    }

}

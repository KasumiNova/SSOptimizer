package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.title.SettingsDialog;
import com.fs.starfarer.title.SettingsTab;
import com.fs.starfarer.ui.Button;
import com.fs.starfarer.ui.Dialog;
import com.fs.starfarer.ui.TabsPanel;
import github.kasuminova.ssoptimizer.common.ui.settings.SettingsDialogState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;

@Mixin(value = SettingsDialog.class, remap = false)
public abstract class SettingsDialogMixin extends Dialog {

    @Shadow(remap = false)
    private ArrayList<SettingsTab> settingsPanels;

    @Shadow(remap = false)
    private TabsPanel tabsPanel;

    @Shadow(remap = false)
    private Button defaultsButton;

    @Unique
    private @Nullable SettingsDialogState ssoptimizer$state;

    @Unique
    private SettingsDialogState ssoptimizer$state() {
        SettingsDialogState state = this.ssoptimizer$state;
        if (state == null) {
            state = new SettingsDialogState();
            this.ssoptimizer$state = state;
        }
        return state;
    }

    @Inject(method = "<init>(Lcom/fs/starfarer/ui/Panel;Lcom/fs/starfarer/ui/Dialog$DismissListener;)V", at = @At("TAIL"), remap = false)
    private void ssoptimizer$setupApplyButton(final CallbackInfo ci) {
        ssoptimizer$state().setupApplyButton((SettingsDialog) (Object) this, this.tabsPanel, this.defaultsButton);
    }

    @Inject(method = "setupSettingsTab()V", at = @At("TAIL"), remap = false)
    private void ssoptimizer$setupOptimizerTab(final CallbackInfo ci) {
        ssoptimizer$state().setupOptimizerTab((SettingsDialog) (Object) this, this.settingsPanels, this.tabsPanel);
    }

    @Inject(method = "actionPerformed(Ljava/lang/Object;Ljava/lang/Object;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$handleApplyButton(final Object event,
                                               final Object source,
                                               final CallbackInfo ci) {
        final SettingsDialogState state = this.ssoptimizer$state;
        if (state != null && state.handleApplyButton((SettingsDialog) (Object) this, this.settingsPanels, source)) {
            ci.cancel();
        }
    }

    @Override
    protected void advanceImpl(final float amount) {
        super.advanceImpl(amount);
        final SettingsDialogState state = this.ssoptimizer$state;
        if (state != null) {
            state.syncApplyButtonEnabled((SettingsDialog) (Object) this);
        }
    }

    @Inject(
            method = "dialogDismissed(Lcom/fs/starfarer/ui/Dialog;I)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/title/ControlsSettingsPanel;syncWithCurrentControls()V",
                    shift = At.Shift.AFTER
            ),
            remap = false
    )
    private void ssoptimizer$resetOptimizerDefaults(final Dialog dialog,
                                                    final int buttonIndex,
                                                    final CallbackInfo ci) {
        ssoptimizer$state().commitAllSsoTabs((SettingsDialog) (Object) this, true);
    }

    @Inject(method = "dismiss(I)V", at = @At("TAIL"), remap = false)
    private void ssoptimizer$clearFontPreviewOnDismiss(final int buttonIndex, final CallbackInfo ci) {
        final SettingsDialogState state = this.ssoptimizer$state;
        if (state != null) {
            state.onDialogClosed();
        }
    }

}

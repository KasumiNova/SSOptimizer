package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.title.ControlsConfig;
import com.fs.starfarer.title.SettingsDialog;
import com.fs.starfarer.title.SettingsTab;
import com.fs.starfarer.ui.Dialog;
import com.fs.starfarer.ui.TabsPanel;
import github.kasuminova.ssoptimizer.common.ui.settings.SSOptimizerSettingsPanel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;

@Mixin(value = SettingsDialog.class, remap = false)
public abstract class SettingsDialogMixin {
    @Shadow(remap = false)
    private ArrayList<SettingsTab> settingsPanels;

    @Shadow(remap = false)
    private TabsPanel tabsPanel;

    @Unique
    private SSOptimizerSettingsPanel ssoptimizer$settingsPanel;

    @Inject(method = "setupSettingsTab()V", at = @At("TAIL"), remap = false)
    private void ssoptimizer$setupOptimizerTab(final CallbackInfo ci) {
        if (this.ssoptimizer$settingsPanel != null) {
            this.settingsPanels.remove(this.ssoptimizer$settingsPanel);
        }
        this.ssoptimizer$settingsPanel = new SSOptimizerSettingsPanel((SettingsDialog) (Object) this);
        this.settingsPanels.add(this.ssoptimizer$settingsPanel);
        this.tabsPanel.setContentsForTab("SSOptimizer", this.ssoptimizer$settingsPanel);
        final TabsPanel.TabData tab = this.tabsPanel.getTab("SSOptimizer");
        if (tab != null && tab.tabButton != null) {
            tab.tabButton.setShortcut(ControlsConfig.ControlAction.SUBTAB_3);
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
        if (this.ssoptimizer$settingsPanel != null) {
            this.ssoptimizer$settingsPanel.resetDefaultsAndSave();
        }
    }
}

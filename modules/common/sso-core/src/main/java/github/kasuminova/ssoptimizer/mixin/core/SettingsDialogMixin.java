package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.CutStyle;
import com.fs.starfarer.api.ui.Fonts;
import com.fs.starfarer.title.ControlsConfig;
import com.fs.starfarer.title.SettingsDialog;
import com.fs.starfarer.title.SettingsTab;
import com.fs.starfarer.ui.Button;
import com.fs.starfarer.ui.Dialog;
import com.fs.starfarer.ui.TabsPanel;
import com.fs.starfarer.ui.UIElementFactory;
import github.kasuminova.ssoptimizer.common.ui.settings.SSOptimizerSettingsPanel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;

@Mixin(value = SettingsDialog.class, remap = false)
public abstract class SettingsDialogMixin extends Dialog {
    @Unique
    private static final float SSOPTIMIZER_FOOTER_BUTTON_WIDTH = 175.0f;

    @Unique
    private static final float SSOPTIMIZER_FOOTER_BUTTON_HEIGHT = 25.0f;

    @Unique
    private static final float SSOPTIMIZER_FOOTER_BUTTON_GAP = 2.0f;

    @Unique
    private static final float SSOPTIMIZER_FOOTER_RIGHT_INSET = 5.0f;

    @Shadow(remap = false)
    private ArrayList<SettingsTab> settingsPanels;

    @Shadow(remap = false)
    private TabsPanel tabsPanel;

    @Shadow(remap = false)
    private Button defaultsButton;

    @Unique
    private SSOptimizerSettingsPanel ssoptimizer$settingsPanel;

    @Unique
    private Button ssoptimizer$applyButton;

    @Unique
    private Boolean ssoptimizer$lastApplyEnabled;

    @Inject(method = "<init>(Lcom/fs/starfarer/ui/Panel;Lcom/fs/starfarer/ui/Dialog$DismissListener;)V", at = @At("TAIL"), remap = false)
    private void ssoptimizer$setupApplyButton(final CallbackInfo ci) {
        final SettingsDialog self = (SettingsDialog) (Object) this;
        this.ssoptimizer$applyButton = UIElementFactory.createCutStyleButton(
                "应用",
                Fonts.ORBITRON_24AA,
                Alignment.MID,
                CutStyle.BOTTOM,
                self
        );
        // 底部按钮顺序：默认值 | 应用 | 保存 | 取消；应用位于原版保存按钮左侧 2px 处
        final float applyXOffset = -(SSOPTIMIZER_FOOTER_RIGHT_INSET
                + SSOPTIMIZER_FOOTER_BUTTON_WIDTH * 2.0f
                + SSOPTIMIZER_FOOTER_BUTTON_GAP * 2.0f);
        this.ssoptimizer$applyButton.setSize(SSOPTIMIZER_FOOTER_BUTTON_WIDTH, SSOPTIMIZER_FOOTER_BUTTON_HEIGHT)
                .belowRight(this.tabsPanel, 0.0f)
                .setXAlignOffset(applyXOffset);
        if (this.defaultsButton != null) {
            this.defaultsButton.getPosition().leftOfMid(this.ssoptimizer$applyButton, SSOPTIMIZER_FOOTER_BUTTON_GAP);
        }
        this.ssoptimizer$applyButton.setEnabled(false);
        this.ssoptimizer$lastApplyEnabled = Boolean.FALSE;
        self.add(this.ssoptimizer$applyButton);
    }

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

    @Inject(method = "actionPerformed(Ljava/lang/Object;Ljava/lang/Object;)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$handleApplyButton(final Object event,
                                               final Object source,
                                               final CallbackInfo ci) {
        if (source == null || source != this.ssoptimizer$applyButton) {
            return;
        }
        final SettingsDialog self = (SettingsDialog) (Object) this;
        if (!self.changesPending()) {
            self.setMessage("当前没有未应用的更改");
            ci.cancel();
            return;
        }
        final boolean ssoHadChanges = this.ssoptimizer$settingsPanel != null
                && this.ssoptimizer$settingsPanel.changesPending();
        for (final SettingsTab tab : this.settingsPanels) {
            tab.commitChanges();
        }
        if (!ssoHadChanges) {
            self.setMessage("设置已应用");
        }
        final boolean pendingAfterCommit = self.changesPending();
        this.ssoptimizer$applyButton.setEnabled(pendingAfterCommit);
        this.ssoptimizer$lastApplyEnabled = pendingAfterCommit;
        ci.cancel();
    }

    @Override
    protected void advanceImpl(final float amount) {
        super.advanceImpl(amount);
        if (this.ssoptimizer$applyButton != null) {
            final boolean pending = ((SettingsDialog) (Object) this).changesPending();
            if (this.ssoptimizer$lastApplyEnabled == null || this.ssoptimizer$lastApplyEnabled != pending) {
                this.ssoptimizer$applyButton.setEnabled(pending);
                this.ssoptimizer$lastApplyEnabled = pending;
            }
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

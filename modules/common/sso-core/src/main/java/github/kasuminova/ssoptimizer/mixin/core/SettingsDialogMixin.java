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
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.ui.settings.FontSettingsPanel;
import github.kasuminova.ssoptimizer.common.ui.settings.SSOptimizerSettingsPanel;
import org.apache.log4j.Logger;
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
    private static final Logger SSOPTIMIZER_LOGGER = Logger.getLogger(SettingsDialogMixin.class);

    @Unique
    private static final String SSOPTIMIZER_FONT_TAB_NAME = "字体设置";

    @Unique
    private SSOptimizerSettingsPanel ssoptimizer$settingsPanel;

    @Unique
    private FontSettingsPanel ssoptimizer$fontSettingsPanel;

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
        if (this.ssoptimizer$fontSettingsPanel != null) {
            this.settingsPanels.remove(this.ssoptimizer$fontSettingsPanel);
        }
        final SettingsDialog self = (SettingsDialog) (Object) this;
        final Runnable commitCoordinator = () -> this.ssoptimizer$commitAllSsoTabs(false);
        this.ssoptimizer$settingsPanel = new SSOptimizerSettingsPanel(
                self,
                () -> this.tabsPanel.setCurrentTab(SSOPTIMIZER_FONT_TAB_NAME),
                commitCoordinator
        );
        this.settingsPanels.add(this.ssoptimizer$settingsPanel);
        this.tabsPanel.setContentsForTab("SSOptimizer", this.ssoptimizer$settingsPanel);
        final TabsPanel.TabData tab = this.tabsPanel.getTab("SSOptimizer");
        if (tab != null && tab.tabButton != null) {
            tab.tabButton.setShortcut(ControlsConfig.ControlAction.SUBTAB_3);
        }

        this.ssoptimizer$fontSettingsPanel = new FontSettingsPanel(self, commitCoordinator);
        this.settingsPanels.add(this.ssoptimizer$fontSettingsPanel);
        this.tabsPanel.setContentsForTab(SSOPTIMIZER_FONT_TAB_NAME, this.ssoptimizer$fontSettingsPanel);
        final TabsPanel.TabData fontTab = this.tabsPanel.getTab(SSOPTIMIZER_FONT_TAB_NAME);
        if (fontTab != null && fontTab.tabButton != null) {
            fontTab.tabButton.setShortcut(ControlsConfig.ControlAction.SUBTAB_4);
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
        final boolean ssoHadChanges = (this.ssoptimizer$settingsPanel != null
                && this.ssoptimizer$settingsPanel.changesPending())
                || (this.ssoptimizer$fontSettingsPanel != null
                && this.ssoptimizer$fontSettingsPanel.changesPending());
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
        this.ssoptimizer$commitAllSsoTabs(true);
    }

    @Unique
    private void ssoptimizer$commitAllSsoTabs(final boolean isReset) {
        final SettingsDialog self = (SettingsDialog) (Object) this;
        if (isReset) {
            if (this.ssoptimizer$settingsPanel != null) {
                this.ssoptimizer$settingsPanel.resetDefaultsToDraft();
            }
            if (this.ssoptimizer$fontSettingsPanel != null) {
                this.ssoptimizer$fontSettingsPanel.resetDraftToDefaults();
            }
        }

        final boolean mainConfigChanged = isReset
                || (this.ssoptimizer$settingsPanel != null && this.ssoptimizer$settingsPanel.hasNonFontConfigChanges());
        final boolean fontConfigChanged = isReset
                || (this.ssoptimizer$fontSettingsPanel != null && this.ssoptimizer$fontSettingsPanel.changesPending());
        final boolean ssoModsChanged = this.ssoptimizer$settingsPanel != null
                && this.ssoptimizer$settingsPanel.hasPendingSsoModChanges();
        if (!mainConfigChanged && !fontConfigChanged && !ssoModsChanged) {
            return;
        }

        boolean restartRequired = ssoModsChanged;
        boolean anyApplied = false;

        if (mainConfigChanged || fontConfigChanged) {
            SsoConfigData merged = SsoConfig.current();
            if (mainConfigChanged && this.ssoptimizer$settingsPanel != null) {
                merged = this.ssoptimizer$settingsPanel.mergeDraftInto(merged);
            }
            if (fontConfigChanged && this.ssoptimizer$fontSettingsPanel != null) {
                merged = this.ssoptimizer$fontSettingsPanel.mergeDraftInto(merged);
            }
            final SsoConfig.SaveResult result = SsoConfig.saveAndApply(merged);
            if (!result.success()) {
                SSOPTIMIZER_LOGGER.warn("[SSOptimizer] " + (isReset ? "重置默认配置并保存" : "保存配置")
                        + "失败: " + result.errorMessage());
                self.setMessage((isReset ? "SSOptimizer 默认设置保存失败: " : "SSOptimizer 设置保存失败: ")
                        + result.errorMessage());
                return;
            }
            if (this.ssoptimizer$settingsPanel != null) {
                this.ssoptimizer$settingsPanel.syncSavedBaseline();
            }
            if (this.ssoptimizer$fontSettingsPanel != null) {
                this.ssoptimizer$fontSettingsPanel.syncSavedBaseline();
            }
            restartRequired = restartRequired || result.restartRequired();
            anyApplied = !result.changedOptions().isEmpty();
        }

        if (ssoModsChanged && this.ssoptimizer$settingsPanel != null) {
            final String modError = this.ssoptimizer$settingsPanel.commitSsoModChanges(isReset);
            if (modError != null) {
                self.setMessage(modError);
                return;
            }
            anyApplied = true;
        }

        if (isReset) {
            self.setMessage(restartRequired
                    ? "SSOptimizer 与字体设置已重置为默认值，部分选项将在重启游戏后生效"
                    : "SSOptimizer 与字体设置已重置为默认值");
        } else if (restartRequired) {
            self.setMessage("SSOptimizer 设置已保存，部分选项将在重启游戏后生效");
        } else if (anyApplied) {
            self.setMessage("SSOptimizer 设置已保存并即时生效");
        }
    }

    @Inject(method = "dismiss(I)V", at = @At("TAIL"), remap = false)
    private void ssoptimizer$clearFontPreviewOnDismiss(final int buttonIndex, final CallbackInfo ci) {
        if (this.ssoptimizer$fontSettingsPanel != null) {
            this.ssoptimizer$fontSettingsPanel.onDialogClosed();
        }
    }
}

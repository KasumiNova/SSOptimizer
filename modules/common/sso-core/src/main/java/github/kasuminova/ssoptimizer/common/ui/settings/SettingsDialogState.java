package github.kasuminova.ssoptimizer.common.ui.settings;

import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.CutStyle;
import com.fs.starfarer.api.ui.Fonts;
import com.fs.starfarer.title.ControlsConfig;
import com.fs.starfarer.title.SettingsDialog;
import com.fs.starfarer.title.SettingsTab;
import com.fs.starfarer.ui.Button;
import com.fs.starfarer.ui.TabsPanel;
import com.fs.starfarer.ui.UIElementFactory;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;

public final class SettingsDialogState {

    private static final Logger LOGGER = Logger.getLogger(SettingsDialogState.class);

    private static final String FONT_TAB_NAME = "字体设置";

    private static final float FOOTER_BUTTON_WIDTH  = 175.0f;
    private static final float FOOTER_BUTTON_HEIGHT = 25.0f;
    private static final float FOOTER_BUTTON_GAP    = 2.0f;
    private static final float FOOTER_RIGHT_INSET   = 5.0f;

    private @Nullable SSOptimizerSettingsPanel settingsPanel;
    private @Nullable FontSettingsPanel        fontSettingsPanel;

    private @Nullable Button  applyButton;
    private @Nullable Boolean lastApplyEnabled;

    public void setupApplyButton(final SettingsDialog dialog,
                                 final TabsPanel tabsPanel,
                                 final @Nullable Button defaultsButton) {
        this.applyButton = UIElementFactory.createCutStyleButton(
                "应用",
                Fonts.ORBITRON_24AA,
                Alignment.MID,
                CutStyle.BOTTOM,
                dialog
        );
        // 底部按钮顺序：默认值 | 应用 | 保存 | 取消；应用位于原版保存按钮左侧 2px 处
        final float applyXOffset = -(FOOTER_RIGHT_INSET
                + FOOTER_BUTTON_WIDTH * 2.0f
                + FOOTER_BUTTON_GAP * 2.0f);
        this.applyButton.setSize(FOOTER_BUTTON_WIDTH, FOOTER_BUTTON_HEIGHT)
                .belowRight(tabsPanel, 0.0f)
                .setXAlignOffset(applyXOffset);
        if (defaultsButton != null) {
            defaultsButton.getPosition().leftOfMid(this.applyButton, FOOTER_BUTTON_GAP);
        }
        this.applyButton.setEnabled(false);
        this.lastApplyEnabled = Boolean.FALSE;
        dialog.add(this.applyButton);
    }

    public void setupOptimizerTab(final SettingsDialog dialog,
                                  final ArrayList<SettingsTab> settingsPanels,
                                  final TabsPanel tabsPanel) {
        if (this.settingsPanel != null) {
            settingsPanels.remove(this.settingsPanel);
        }
        if (this.fontSettingsPanel != null) {
            settingsPanels.remove(this.fontSettingsPanel);
        }
        final Runnable commitCoordinator = () -> commitAllSsoTabs(dialog, false);
        this.settingsPanel = new SSOptimizerSettingsPanel(
                dialog,
                () -> tabsPanel.setCurrentTab(FONT_TAB_NAME),
                commitCoordinator
        );
        settingsPanels.add(this.settingsPanel);
        tabsPanel.setContentsForTab("SSOptimizer", this.settingsPanel);
        final TabsPanel.TabData tab = tabsPanel.getTab("SSOptimizer");
        if (tab != null && tab.tabButton != null) {
            tab.tabButton.setShortcut(ControlsConfig.ControlAction.SUBTAB_3);
        }

        this.fontSettingsPanel = new FontSettingsPanel(dialog, commitCoordinator);
        settingsPanels.add(this.fontSettingsPanel);
        tabsPanel.setContentsForTab(FONT_TAB_NAME, this.fontSettingsPanel);
        final TabsPanel.TabData fontTab = tabsPanel.getTab(FONT_TAB_NAME);
        if (fontTab != null && fontTab.tabButton != null) {
            fontTab.tabButton.setShortcut(ControlsConfig.ControlAction.SUBTAB_4);
        }
    }

    public boolean handleApplyButton(final SettingsDialog dialog,
                                     final ArrayList<SettingsTab> settingsPanels,
                                     final @Nullable Object source) {
        final Button apply = this.applyButton;
        if (source == null || apply == null || source != apply) {
            return false;
        }
        if (!dialog.changesPending()) {
            dialog.setMessage("当前没有未应用的更改");
            return true;
        }
        final boolean ssoHadChanges = (this.settingsPanel != null
                && this.settingsPanel.changesPending())
                || (this.fontSettingsPanel != null
                        && this.fontSettingsPanel.changesPending());
        for (final SettingsTab tab : settingsPanels) {
            tab.commitChanges();
        }
        if (!ssoHadChanges) {
            dialog.setMessage("设置已应用");
        }
        final boolean pendingAfterCommit = dialog.changesPending();
        apply.setEnabled(pendingAfterCommit);
        this.lastApplyEnabled = pendingAfterCommit;
        return true;
    }

    public void syncApplyButtonEnabled(final SettingsDialog dialog) {
        if (this.applyButton != null) {
            final boolean pending = dialog.changesPending();
            if (this.lastApplyEnabled == null || this.lastApplyEnabled != pending) {
                this.applyButton.setEnabled(pending);
                this.lastApplyEnabled = pending;
            }
        }
    }

    public void commitAllSsoTabs(final SettingsDialog dialog, final boolean isReset) {
        if (isReset) {
            if (this.settingsPanel != null) {
                this.settingsPanel.resetDefaultsToDraft();
            }
            if (this.fontSettingsPanel != null) {
                this.fontSettingsPanel.resetDraftToDefaults();
            }
        }

        final boolean mainConfigChanged = isReset
                || (this.settingsPanel != null && this.settingsPanel.hasNonFontConfigChanges());
        final boolean fontConfigChanged = isReset
                || (this.fontSettingsPanel != null && this.fontSettingsPanel.changesPending());
        final boolean ssoModsChanged = this.settingsPanel != null
                && this.settingsPanel.hasPendingSsoModChanges();
        if (!mainConfigChanged && !fontConfigChanged && !ssoModsChanged) {
            return;
        }

        boolean restartRequired = ssoModsChanged;
        boolean anyApplied = false;

        if (mainConfigChanged || fontConfigChanged) {
            SsoConfigData merged = SsoConfig.current();
            if (mainConfigChanged && this.settingsPanel != null) {
                merged = this.settingsPanel.mergeDraftInto(merged);
            }
            if (fontConfigChanged && this.fontSettingsPanel != null) {
                merged = this.fontSettingsPanel.mergeDraftInto(merged);
            }
            final SsoConfig.SaveResult result = SsoConfig.saveAndApply(merged);
            if (!result.success()) {
                LOGGER.warn("[SSOptimizer] " + (isReset ? "重置默认配置并保存" : "保存配置")
                        + "失败: " + result.errorMessage());
                dialog.setMessage((isReset ? "SSOptimizer 默认设置保存失败: " : "SSOptimizer 设置保存失败: ")
                        + result.errorMessage());
                return;
            }
            if (this.settingsPanel != null) {
                this.settingsPanel.syncSavedBaseline();
            }
            if (this.fontSettingsPanel != null) {
                this.fontSettingsPanel.syncSavedBaseline();
            }
            restartRequired = restartRequired || result.restartRequired();
            anyApplied = !result.changedOptions().isEmpty();
        }

        if (ssoModsChanged && this.settingsPanel != null) {
            final String modError = this.settingsPanel.commitSsoModChanges(isReset);
            if (modError != null) {
                dialog.setMessage(modError);
                return;
            }
            anyApplied = true;
        }

        if (isReset) {
            dialog.setMessage(restartRequired
                    ? "SSOptimizer 与字体设置已重置为默认值，部分选项将在重启游戏后生效"
                    : "SSOptimizer 与字体设置已重置为默认值");
        } else if (restartRequired) {
            dialog.setMessage("SSOptimizer 设置已保存，部分选项将在重启游戏后生效");
        } else if (anyApplied) {
            dialog.setMessage("SSOptimizer 设置已保存并即时生效");
        }
    }

    public void onDialogClosed() {
        if (this.fontSettingsPanel != null) {
            this.fontSettingsPanel.onDialogClosed();
        }
    }

}

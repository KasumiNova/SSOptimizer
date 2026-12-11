package github.kasuminova.ssoptimizer.common.ui.settings;

import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.starfarer.UISettingsColors;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.campaign.ui.ProgressBar;
import com.fs.starfarer.renderers.ShapeRenderer;
import com.fs.starfarer.title.SettingsDialog;
import com.fs.starfarer.title.SettingsTab;
import com.fs.starfarer.ui.ActionListener;
import com.fs.starfarer.ui.Button;
import com.fs.starfarer.ui.LabelImpl;
import com.fs.starfarer.ui.Panel;
import com.fs.starfarer.ui.PositionImpl;
import com.fs.starfarer.ui.ScrollPanelImpl;
import com.fs.starfarer.ui.ToggleButton;
import com.fs.starfarer.ui.UIComponent;
import com.fs.starfarer.ui.UIElementFactory;
import github.kasuminova.ssoptimizer.common.config.ConfigCategory;
import github.kasuminova.ssoptimizer.common.config.ConfigEffect;
import github.kasuminova.ssoptimizer.common.config.ConfigOption;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.apache.log4j.Logger;

import java.awt.Color;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 嵌入原版设置对话框的 SSOptimizer 配置标签页。
 * 仅在游戏 UI 主线程创建与交互，保存时委托 {@link SsoConfig#saveAndApply(SsoConfigData)}。
 */
public final class SSOptimizerSettingsPanel extends Panel implements SettingsTab, ActionListener {
    private static final Logger LOGGER = Logger.getLogger(SSOptimizerSettingsPanel.class);

    private static final String CATEGORY_FONT = "graphics/fonts/orbitron20aa.fnt";
    private static final String TITLE_FONT = "graphics/fonts/insignia15LTaa.fnt";
    private static final String DESC_FONT = "graphics/fonts/insignia12.fnt";
    private static final String BUTTON_FONT = "graphics/fonts/orbitron12condensed.fnt";

    private static final float ROW_WIDTH = 990.0f;
    private static final float HEADER_HEIGHT = 24.0f;
    private static final float CATEGORY_HEIGHT = 28.0f;
    private static final float ROW_HEIGHT = 48.0f;
    private static final float ROW_GAP = 4.0f;
    private static final float CATEGORY_TOP_GAP = 12.0f;
    private static final float BOTTOM_PADDING = 16.0f;

    private static final float TOGGLE_WIDTH = 104.0f;
    private static final float ENUM_BUTTON_WIDTH = 140.0f;
    private static final float CONTROL_HEIGHT = 24.0f;
    private static final float SLIDER_WIDTH = 170.0f;
    private static final float SLIDER_HEIGHT = 20.0f;
    private static final float SLIDER_VALUE_WIDTH = 72.0f;
    private static final float RIGHT_MARGIN = 14.0f;
    private static final float LEFT_MARGIN = 12.0f;
    private static final float TEXT_COLUMN_WIDTH = 690.0f;

    private static final Color LOCKED_TAG_COLOR = new Color(255, 165, 90);

    private final SettingsDialog settingsDialog;
    private final List<OptionControl> controls = new ArrayList<>();
    private final Map<Button, OptionControl> buttonToControl = new IdentityHashMap<>();
    private final List<OptionControl> sliderControls = new ArrayList<>();

    private ScrollPanelImpl scrollPanel;
    private float contentHeight;
    private SsoConfigData baseline;
    private SsoConfigData draft;

    public SSOptimizerSettingsPanel(final SettingsDialog settingsDialog) {
        this.settingsDialog = settingsDialog;
        this.baseline = SsoConfig.current();
        this.draft = this.baseline;
        buildLayout();
    }

    private void buildLayout() {
        clearChildren();
        controls.clear();
        buttonToControl.clear();
        sliderControls.clear();

        scrollPanel = new ScrollPanelImpl();
        scrollPanel.setShowScrollbars(true);
        scrollPanel.setUseMWheel(true);
        contentHeight = 0.0f;

        UIComponent previous = null;

        final LabelImpl headerHint = createHeaderHint();
        scrollPanel.add(headerHint).inTMid(6.0f);
        contentHeight += HEADER_HEIGHT + 6.0f;
        previous = headerHint;

        for (final ConfigCategory category : ConfigCategory.values()) {
            final List<ConfigOption> options = SsoConfigSchema.optionsInCategory(category);
            if (options.isEmpty()) {
                continue;
            }

            final LabelImpl categoryLabel = createCategoryLabel(category.displayName());
            scrollPanel.add(categoryLabel).belowLeft(previous, CATEGORY_TOP_GAP);
            contentHeight += CATEGORY_HEIGHT + CATEGORY_TOP_GAP;
            previous = categoryLabel;

            boolean shaded = false;
            for (final ConfigOption option : options) {
                shaded = !shaded;
                final OptionRow row = createOptionRow(option, shaded);
                scrollPanel.add(row).belowLeft(previous, ROW_GAP);
                contentHeight += ROW_HEIGHT + ROW_GAP;
                previous = row;
            }
        }

        contentHeight += BOTTOM_PADDING;
        add(scrollPanel).inTL(0.0f, 0.0f);

        syncControlsFromDraft();
        sizeChanged(getPosition().getWidth(), getPosition().getHeight());
        pack();
    }

    private LabelImpl createHeaderHint() {
        final String hintText = "配置文件: " + SsoConfig.configFile()
                + "  |  标有 [需重启] 的选项将在下次启动游戏时生效，标有 [启动参数锁定] 的选项由 JVM 参数覆盖";
        final LabelImpl label = new LabelImpl(hintText, DESC_FONT);
        label.setColor(UISettingsColors.textGrayColor);
        label.setAlignment(Alignment.LMID);
        label.setSize(ROW_WIDTH, HEADER_HEIGHT);
        label.getRenderer().setBorderEnabled(true);
        return label;
    }

    private LabelImpl createCategoryLabel(final String title) {
        final LabelImpl label = new LabelImpl(title, CATEGORY_FONT);
        label.setColor(UISettingsColors.buttonText);
        label.setAlignment(Alignment.LMID);
        label.setSize(ROW_WIDTH, CATEGORY_HEIGHT);
        label.getRenderer().setBorderEnabled(true);
        return label;
    }

    private OptionRow createOptionRow(final ConfigOption option, final boolean showBg) {
        final boolean locked = SsoConfig.isOverriddenBySystemProperty(option);
        final OptionRow row = new OptionRow(ROW_WIDTH, ROW_HEIGHT, showBg);

        final LabelImpl titleLabel = createTitleLabel(option, locked);
        row.add(titleLabel).inTL(LEFT_MARGIN, 5.0f);

        final LabelImpl descLabel = new LabelImpl(option.description(), DESC_FONT);
        descLabel.setColor(UISettingsColors.textGrayColor);
        descLabel.setAlignment(Alignment.LMID);
        descLabel.setSize(TEXT_COLUMN_WIDTH, 18.0f);
        descLabel.getRenderer().setBorderEnabled(true);
        row.add(descLabel).inTL(LEFT_MARGIN, 25.0f);

        switch (option.type()) {
            case BOOLEAN -> {
                final boolean value = draft.getBoolean(option);
                final Button toggle = UIElementFactory.createToggleButton(
                        booleanLabel(value), BUTTON_FONT, ToggleButton.Size.SMALL, this);
                toggle.setChecked(value);
                toggle.setEnabled(!locked);
                row.add(toggle).setSize(TOGGLE_WIDTH, CONTROL_HEIGHT).inRMid(RIGHT_MARGIN);

                final OptionControl control = OptionControl.forButton(option, locked, toggle);
                controls.add(control);
                buttonToControl.put(toggle, control);
            }
            case ENUM -> {
                final String value = draft.getString(option);
                final Button button = UIElementFactory.createTextButton(value, BUTTON_FONT, this);
                button.setEnabled(!locked);
                row.add(button).setSize(ENUM_BUTTON_WIDTH, CONTROL_HEIGHT).inRMid(RIGHT_MARGIN);

                final OptionControl control = OptionControl.forButton(option, locked, button);
                controls.add(control);
                buttonToControl.put(button, control);
            }
            case INT -> {
                final int value = draft.getInt(option);
                final LabelImpl valueLabel = new LabelImpl(formatIntValue(option, value), TITLE_FONT);
                valueLabel.setColor(locked ? UISettingsColors.textGrayColor : UISettingsColors.buttonText);
                valueLabel.setAlignment(Alignment.RMID);
                valueLabel.setSize(SLIDER_VALUE_WIDTH, CONTROL_HEIGHT);
                valueLabel.getRenderer().setBorderEnabled(true);
                row.add(valueLabel).inRMid(RIGHT_MARGIN);

                final ProgressBar bar = new ProgressBar("", option.minValue(), option.maxValue());
                bar.setBarColor(UISettingsColors.progressBarStandardColor);
                bar.setRangeMin(option.minValue());
                bar.setRangeMax(option.maxValue());
                bar.setRoundBarValue(true);
                bar.setRoundingIncrement(option.step());
                bar.setShowNoText(true);
                bar.setUserAdjustable(!locked);
                bar.setShowAdjustableIndicator(!locked);
                bar.setProgress(value);
                bar.forceSync();
                row.add(bar).setSize(SLIDER_WIDTH, SLIDER_HEIGHT).leftOfMid(valueLabel, 8.0f);

                final OptionControl control = OptionControl.forSlider(option, locked, bar, valueLabel);
                controls.add(control);
                sliderControls.add(control);
            }
        }
        return row;
    }

    private LabelImpl createTitleLabel(final ConfigOption option, final boolean locked) {
        final StringBuilder text = new StringBuilder(option.title());
        final List<String> highlights = new ArrayList<>(2);
        final List<Color> colors = new ArrayList<>(2);
        if (option.effect() == ConfigEffect.RESTART_REQUIRED) {
            text.append("  [需重启]");
            highlights.add("[需重启]");
            colors.add(UISettingsColors.yellowTextColor);
        }
        if (locked) {
            text.append("  [启动参数锁定]");
            highlights.add("[启动参数锁定]");
            colors.add(LOCKED_TAG_COLOR);
        }
        final LabelImpl label = new LabelImpl(text.toString(), TITLE_FONT);
        label.setColor(locked ? UISettingsColors.textGrayColor : UISettingsColors.standardTextColor);
        label.setAlignment(Alignment.LMID);
        label.setSize(TEXT_COLUMN_WIDTH, 20.0f);
        label.getRenderer().setBorderEnabled(true);
        if (!highlights.isEmpty()) {
            label.setHighlight(highlights.toArray(String[]::new));
            label.setHighlightColors(colors.toArray(Color[]::new));
        }
        return label;
    }

    @Override
    public void sizeChanged(final float width, final float height) {
        super.sizeChanged(width, height);
        final PositionImpl pos = getPosition();
        final float currentWidth = pos.getWidth();
        final float currentHeight = pos.getHeight();
        if (scrollPanel != null) {
            scrollPanel.setSize(currentWidth, currentHeight);
            scrollPanel.setContentSize(currentWidth, contentHeight);
        }
    }

    @Override
    protected void advanceImpl(final float amount) {
        super.advanceImpl(amount);
        for (final OptionControl control : sliderControls) {
            if (control.locked) {
                continue;
            }
            final int snapped = snapIntValue(control.option, control.slider.getProgress());
            if (snapped != draft.getInt(control.option)) {
                draft = draft.with(control.option, snapped);
                control.valueLabel.setText(formatIntValue(control.option, snapped));
            }
        }
    }

    @Override
    public void actionPerformed(final Object event, final Object source) {
        if (!(source instanceof Button button)) {
            return;
        }
        final OptionControl control = buttonToControl.get(button);
        if (control == null || control.locked) {
            return;
        }
        final ConfigOption option = control.option;
        switch (option.type()) {
            case BOOLEAN -> {
                final boolean next = button.isChecked();
                draft = draft.with(option, next);
                updateToggleButtonText(button, booleanLabel(next));
            }
            case ENUM -> {
                final List<String> candidates = option.enumValues();
                final String current = draft.getString(option);
                final int index = candidates.indexOf(current);
                final String next = candidates.get((index + 1) % candidates.size());
                draft = draft.with(option, next);
                button.setText(next);
            }
            case INT -> {
                // 整数选项由滑条在 advanceImpl 中同步
            }
        }
    }

    @Override
    public boolean changesPending() {
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            if (SsoConfig.isOverriddenBySystemProperty(option)) {
                continue;
            }
            if (!Objects.equals(draft.getValue(option), baseline.getValue(option))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void commitChanges() {
        if (!changesPending()) {
            return;
        }
        final SsoConfig.SaveResult result = SsoConfig.saveAndApply(draft);
        if (!result.success()) {
            LOGGER.warn("[SSOptimizer] 保存配置失败: " + result.errorMessage());
            showMessage("SSOptimizer 设置保存失败: " + result.errorMessage());
            return;
        }
        baseline = SsoConfig.current();
        draft = baseline;
        syncControlsFromDraft();
        if (result.restartRequired()) {
            showMessage("SSOptimizer 设置已保存，部分选项将在重启游戏后生效");
        } else if (!result.changedOptions().isEmpty()) {
            showMessage("SSOptimizer 设置已保存并即时生效");
        }
    }

    @Override
    public void rollbackChanges() {
        draft = baseline;
        syncControlsFromDraft();
    }

    /** 将所有未被启动参数锁定的选项草稿重置为默认值并刷新界面控件。 */
    public void resetDefaultsToDraft() {
        SsoConfigData reset = draft;
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            if (!SsoConfig.isOverriddenBySystemProperty(option)) {
                reset = reset.with(option, option.defaultValue());
            }
        }
        draft = reset;
        syncControlsFromDraft();
    }

    /** 响应原版「确认重置全部默认设置」：重置未锁定项为默认值并立即保存。 */
    public void resetDefaultsAndSave() {
        resetDefaultsToDraft();
        final SsoConfig.SaveResult result = SsoConfig.saveAndApply(draft);
        if (!result.success()) {
            LOGGER.warn("[SSOptimizer] 重置默认配置并保存失败: " + result.errorMessage());
            showMessage("SSOptimizer 默认设置保存失败: " + result.errorMessage());
            return;
        }
        baseline = SsoConfig.current();
        draft = baseline;
        syncControlsFromDraft();
        if (result.restartRequired()) {
            showMessage("SSOptimizer 设置已重置为默认值，部分选项将在重启游戏后生效");
        } else {
            showMessage("SSOptimizer 设置已重置为默认值");
        }
    }

    private void syncControlsFromDraft() {
        for (final OptionControl control : controls) {
            final ConfigOption option = control.option;
            switch (option.type()) {
                case BOOLEAN -> {
                    final boolean value = draft.getBoolean(option);
                    control.button.setChecked(value);
                    updateToggleButtonText(control.button, booleanLabel(value));
                }
                case ENUM -> control.button.setText(draft.getString(option));
                case INT -> {
                    final int value = draft.getInt(option);
                    control.slider.setProgress(value);
                    control.slider.forceSync();
                    control.valueLabel.setText(formatIntValue(option, value));
                }
            }
        }
    }

    private void showMessage(final String message) {
        if (settingsDialog != null) {
            settingsDialog.setMessage(message);
        }
    }

    private static void updateToggleButtonText(final Button button, final String text) {
        final ToggleButton renderer = button.getRendererCheckbox();
        if (renderer != null) {
            final BitmapFontRenderer textRenderer = renderer.getTextRenderer();
            if (textRenderer != null) {
                textRenderer.setText(text);
            }
        }
    }

    private static String booleanLabel(final boolean enabled) {
        return enabled ? "开启" : "关闭";
    }

    static int snapIntValue(final ConfigOption option, final float rawProgress) {
        final int min = option.minValue();
        final int max = option.maxValue();
        final int step = option.step();
        if (!Float.isFinite(rawProgress) || rawProgress <= min) {
            return min;
        }
        if (rawProgress >= max) {
            return max;
        }
        final int steps = Math.round((rawProgress - min) / step);
        final int snapped = min + steps * step;
        return Math.max(min, Math.min(max, snapped));
    }

    static String formatIntValue(final ConfigOption option, final int value) {
        if (option == SsoConfigSchema.RUNTIME_WORKER_THREADS) {
            return value <= 0 ? "自动" : value + " 线程";
        }
        if (option == SsoConfigSchema.SAVE_PROGRESS_FPS) {
            return value <= 0 ? "自动" : value + " FPS";
        }
        if (option == SsoConfigSchema.LOADING_SPEC_PREFETCH_MB) {
            return value <= 0 ? "关闭" : value + " MB";
        }
        return Integer.toString(value);
    }

    private static final class OptionControl {
        final ConfigOption option;
        final boolean locked;
        final Button button;
        final ProgressBar slider;
        final LabelImpl valueLabel;

        private OptionControl(final ConfigOption option,
                              final boolean locked,
                              final Button button,
                              final ProgressBar slider,
                              final LabelImpl valueLabel) {
            this.option = option;
            this.locked = locked;
            this.button = button;
            this.slider = slider;
            this.valueLabel = valueLabel;
        }

        static OptionControl forButton(final ConfigOption option, final boolean locked, final Button button) {
            return new OptionControl(option, locked, button, null, null);
        }

        static OptionControl forSlider(final ConfigOption option,
                                       final boolean locked,
                                       final ProgressBar slider,
                                       final LabelImpl valueLabel) {
            return new OptionControl(option, locked, null, slider, valueLabel);
        }
    }

    private static final class OptionRow extends Panel {
        private final boolean showBg;

        OptionRow(final float width, final float height, final boolean showBg) {
            this.showBg = showBg;
            setSize(width, height);
        }

        @Override
        protected void renderImpl(final float alphaMult) {
            if (showBg) {
                ShapeRenderer.drawRectOnWidget(getPosition(), UISettingsColors.standardGridColor, alphaMult * 0.45f);
            }
            super.renderImpl(alphaMult);
        }
    }
}

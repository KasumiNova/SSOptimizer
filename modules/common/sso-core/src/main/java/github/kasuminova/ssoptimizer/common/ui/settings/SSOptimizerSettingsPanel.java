package github.kasuminova.ssoptimizer.common.ui.settings;

import com.fs.graphics.font.BitmapFontRenderer;
import com.fs.starfarer.UISettingsColors;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.Fonts;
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
import github.kasuminova.ssoptimizer.common.profiler.ProfilerRecorder;
import github.kasuminova.ssoptimizer.common.profiler.SsoProfiler;
import org.apache.log4j.Logger;

import java.awt.Color;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 嵌入原版设置对话框的 SSOptimizer 配置标签页。
 * 仅在游戏 UI 主线程创建与交互，保存时委托 {@link SsoConfig#saveAndApply(SsoConfigData)}。
 */
public final class SSOptimizerSettingsPanel extends Panel implements SettingsTab, ActionListener {
    private static final Logger LOGGER = Logger.getLogger(SSOptimizerSettingsPanel.class);

    private static final String CATEGORY_FONT = Fonts.ORBITRON_20AA;
    private static final String BUTTON_FONT = Fonts.ORBITRON_12;

    private static final float ROW_WIDTH = 990.0f;
    private static final float HEADER_HEIGHT = 24.0f;
    private static final float CATEGORY_HEIGHT = 28.0f;
    private static final float ROW_HEIGHT = 48.0f;
    private static final float PROFILER_CONTROL_ROW_HEIGHT = 54.0f;
    private static final float ADVANCED_TOGGLE_ROW_HEIGHT = 52.0f;
    private static final float ROW_GAP = 4.0f;
    private static final float CATEGORY_TOP_GAP = 12.0f;
    private static final float ADVANCED_SECTION_TOP_GAP = 18.0f;
    private static final float BOTTOM_PADDING = 16.0f;

    private static final float TOGGLE_WIDTH = 104.0f;
    private static final float ENUM_BUTTON_WIDTH = 140.0f;
    private static final float PROFILER_BUTTON_WIDTH = 156.0f;
    private static final float ADVANCED_BUTTON_WIDTH = 156.0f;
    private static final float CONTROL_HEIGHT = 24.0f;
    private static final float PROFILER_BUTTON_HEIGHT = 26.0f;
    private static final float PROFILER_REFRESH_INTERVAL_SECONDS = 0.25f;
    private static final float SLIDER_WIDTH = 170.0f;
    private static final float SLIDER_HEIGHT = 20.0f;
    private static final float SLIDER_VALUE_WIDTH = 72.0f;
    private static final float RIGHT_MARGIN = 14.0f;
    private static final float LEFT_MARGIN = 12.0f;
    private static final float TEXT_COLUMN_WIDTH = 690.0f;
    private static final float PROFILER_TEXT_COLUMN_WIDTH = 790.0f;

    private final SettingsDialog settingsDialog;
    private final List<OptionControl> controls = new ArrayList<>();
    private final Map<Button, OptionControl> buttonToControl = new IdentityHashMap<>();
    private final List<OptionControl> sliderControls = new ArrayList<>();

    private ScrollPanelImpl scrollPanel;
    private LabelImpl profilerStatusLabel;
    private LabelImpl profilerDetailLabel;
    private Button profilerActionButton;
    private LabelImpl advancedSummaryLabel;
    private Button advancedToggleButton;
    private boolean advancedExpanded;
    private float profilerRefreshAccumulator;
    private String lastProfilerStatusText;
    private String lastProfilerDetailText;
    private String lastProfilerButtonText;
    private Boolean lastProfilerButtonEnabled;
    private Boolean lastProfilerStatusHighlight;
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
        final float preservedYOffset = scrollPanel != null ? scrollPanel.getYOffset() : 0.0f;

        clearChildren();
        controls.clear();
        buttonToControl.clear();
        sliderControls.clear();
        profilerStatusLabel = null;
        profilerDetailLabel = null;
        profilerActionButton = null;
        advancedSummaryLabel = null;
        advancedToggleButton = null;
        profilerRefreshAccumulator = 0.0f;
        lastProfilerStatusText = null;
        lastProfilerDetailText = null;
        lastProfilerButtonText = null;
        lastProfilerButtonEnabled = null;
        lastProfilerStatusHighlight = null;

        scrollPanel = new ScrollPanelImpl();
        scrollPanel.setShowScrollbars(true);
        scrollPanel.setUseMWheel(true);
        contentHeight = 0.0f;

        final LabelImpl headerHint = createHeaderHint();
        scrollPanel.add(headerHint).inTMid(6.0f);
        contentHeight += HEADER_HEIGHT + 6.0f;
        UIComponent previous = headerHint;

        for (final ConfigCategory category : ConfigCategory.values()) {
            final List<ConfigOption> options = SsoConfigSchema.standardOptionsInCategory(category);
            if (options.isEmpty() && category != ConfigCategory.PROFILER) {
                continue;
            }

            final LabelImpl categoryLabel = createCategoryLabel(category.displayName());
            scrollPanel.add(categoryLabel).belowLeft(previous, CATEGORY_TOP_GAP);
            contentHeight += CATEGORY_HEIGHT + CATEGORY_TOP_GAP;
            previous = categoryLabel;

            boolean shaded = false;
            if (category == ConfigCategory.PROFILER) {
                shaded = true;
                final OptionRow controlRow = createProfilerControlRow();
                scrollPanel.add(controlRow).belowLeft(previous, ROW_GAP);
                contentHeight += PROFILER_CONTROL_ROW_HEIGHT + ROW_GAP;
                previous = controlRow;
            }

            for (final ConfigOption option : options) {
                shaded = !shaded;
                final OptionRow row = createOptionRow(option, shaded);
                scrollPanel.add(row).belowLeft(previous, ROW_GAP);
                contentHeight += ROW_HEIGHT + ROW_GAP;
                previous = row;
            }
        }

        if (SsoConfigSchema.advancedOptionCount() > 0) {
            final OptionRow advancedToggleRow = createAdvancedToggleRow();
            scrollPanel.add(advancedToggleRow).belowLeft(previous, ADVANCED_SECTION_TOP_GAP);
            contentHeight += ADVANCED_TOGGLE_ROW_HEIGHT + ADVANCED_SECTION_TOP_GAP;
            previous = advancedToggleRow;

            if (advancedExpanded) {
                for (final ConfigCategory category : ConfigCategory.values()) {
                    final List<ConfigOption> advancedOptions = SsoConfigSchema.advancedOptionsInCategory(category);
                    if (advancedOptions.isEmpty()) {
                        continue;
                    }
                    final String sectionTitle = category == ConfigCategory.DIAGNOSTICS
                            ? category.displayName()
                            : "高级 · " + category.displayName();
                    final LabelImpl categoryLabel = createCategoryLabel(sectionTitle);
                    scrollPanel.add(categoryLabel).belowLeft(previous, CATEGORY_TOP_GAP);
                    contentHeight += CATEGORY_HEIGHT + CATEGORY_TOP_GAP;
                    previous = categoryLabel;

                    boolean shaded = false;
                    for (final ConfigOption option : advancedOptions) {
                        shaded = !shaded;
                        final OptionRow row = createOptionRow(option, shaded);
                        scrollPanel.add(row).belowLeft(previous, ROW_GAP);
                        contentHeight += ROW_HEIGHT + ROW_GAP;
                        previous = row;
                    }
                }
            }
        }

        contentHeight += BOTTOM_PADDING;
        add(scrollPanel).inTL(0.0f, 0.0f);

        syncControlsFromDraft();
        refreshAdvancedSummary();
        refreshProfilerControlRow();
        sizeChanged(getPosition().getWidth(), getPosition().getHeight());
        pack();
        if (preservedYOffset != 0.0f) {
            final float maxOffset = Math.max(0.0f, contentHeight - getPosition().getHeight());
            scrollPanel.setYOffset(Math.max(0.0f, Math.min(preservedYOffset, maxOffset)));
            scrollPanel.clampOffset();
        }
    }

    private LabelImpl createHeaderHint() {
        final String hintText = "配置文件: " + SsoConfig.configFile()
                + "  |  标有 [需重启] 的选项将在下次启动游戏时生效";
        final LabelImpl label = new LabelImpl(hintText, Fonts.DEFAULT_SMALL);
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

    private OptionRow createAdvancedToggleRow() {
        final OptionRow row = new OptionRow(ROW_WIDTH, ADVANCED_TOGGLE_ROW_HEIGHT, true);

        final String heading = advancedExpanded ? "[-] 高级设置" : "[+] 高级设置";
        final LabelImpl titleLabel = new LabelImpl(heading, CATEGORY_FONT);
        titleLabel.setColor(UISettingsColors.buttonText);
        titleLabel.setAlignment(Alignment.LMID);
        titleLabel.setSize(PROFILER_TEXT_COLUMN_WIDTH, 22.0f);
        titleLabel.getRenderer().setBorderEnabled(true);
        row.add(titleLabel).inTL(LEFT_MARGIN, 5.0f);

        advancedSummaryLabel = new LabelImpl("", Fonts.DEFAULT_SMALL);
        advancedSummaryLabel.setColor(UISettingsColors.textGrayColor);
        advancedSummaryLabel.setAlignment(Alignment.LMID);
        advancedSummaryLabel.setSize(PROFILER_TEXT_COLUMN_WIDTH, 18.0f);
        advancedSummaryLabel.getRenderer().setBorderEnabled(true);
        row.add(advancedSummaryLabel).inTL(LEFT_MARGIN, 29.0f);

        final String buttonText = advancedExpanded ? "收起高级设置" : "展开高级设置";
        advancedToggleButton = UIElementFactory.createTextButton(buttonText, BUTTON_FONT, this);
        row.add(advancedToggleButton).setSize(ADVANCED_BUTTON_WIDTH, PROFILER_BUTTON_HEIGHT).inRMid(RIGHT_MARGIN);
        return row;
    }

    private void refreshAdvancedSummary() {
        if (advancedSummaryLabel == null) {
            return;
        }
        final int totalAdvanced = SsoConfigSchema.advancedOptionCount();
        final int modifiedCount = countModifiedAdvancedOptions(draft);
        advancedSummaryLabel.setText(formatAdvancedSummary(advancedExpanded, totalAdvanced, modifiedCount));
    }

    static int countModifiedAdvancedOptions(final SsoConfigData data) {
        int modified = 0;
        for (final ConfigOption option : SsoConfigSchema.advancedOptions()) {
            if (!Objects.equals(data.getValue(option), option.defaultValue())) {
                modified++;
            }
        }
        return modified;
    }

    static String formatAdvancedSummary(final boolean expanded, final int totalAdvanced, final int modifiedCount) {
        final String base = expanded
                ? "已展开 " + totalAdvanced + " 项技术微调与诊断选项，建议仅在排查问题或精细调优时修改"
                : "已折叠 " + totalAdvanced + " 项技术微调与诊断选项（默认仅显示常规设置）";
        if (modifiedCount > 0) {
            return base + "  |  " + modifiedCount + " 项已偏离默认值";
        }
        return base;
    }

    private OptionRow createProfilerControlRow() {
        final OptionRow row = new OptionRow(ROW_WIDTH, PROFILER_CONTROL_ROW_HEIGHT, true);

        profilerStatusLabel = new LabelImpl("", Fonts.DEFAULT_SMALL);
        profilerStatusLabel.setColor(UISettingsColors.standardTextColor);
        profilerStatusLabel.setAlignment(Alignment.LMID);
        profilerStatusLabel.setSize(PROFILER_TEXT_COLUMN_WIDTH, 20.0f);
        profilerStatusLabel.getRenderer().setBorderEnabled(true);
        row.add(profilerStatusLabel).inTL(LEFT_MARGIN, 6.0f);

        profilerDetailLabel = new LabelImpl("", Fonts.DEFAULT_SMALL);
        profilerDetailLabel.setColor(UISettingsColors.textGrayColor);
        profilerDetailLabel.setAlignment(Alignment.LMID);
        profilerDetailLabel.setSize(PROFILER_TEXT_COLUMN_WIDTH, 18.0f);
        profilerDetailLabel.getRenderer().setBorderEnabled(true);
        row.add(profilerDetailLabel).inTL(LEFT_MARGIN, 28.0f);

        profilerActionButton = UIElementFactory.createTextButton("开始录制", BUTTON_FONT, this);
        row.add(profilerActionButton).setSize(PROFILER_BUTTON_WIDTH, PROFILER_BUTTON_HEIGHT).inRMid(RIGHT_MARGIN);
        return row;
    }

    private void refreshProfilerControlRow() {
        if (profilerStatusLabel == null || profilerDetailLabel == null || profilerActionButton == null) {
            return;
        }
        final ProfilerRecorder.Snapshot snapshot = SsoProfiler.snapshot();
        final String statusText;
        final String detailText;
        final String buttonText;
        final boolean buttonEnabled;
        final boolean highlightStatus;

        if (!snapshot.available()) {
            statusText = "性能分析不可用: " + snapshot.unavailableReason();
            detailText = "输出目录: " + snapshot.outputDirectory();
            buttonText = "当前不可用";
            buttonEnabled = false;
            highlightStatus = true;
        } else if (snapshot.isRecording()) {
            final ProfilerRecorder.ActiveSession session = snapshot.activeSession();
            final String backendSuffix = formatBackendTag(snapshot.backendName());
            statusText = "正在录制 [" + formatElapsedDuration(snapshot.activeElapsedMillis()) + "]" + backendSuffix
                    + "  |  " + session.origin().displayName() + " · " + session.phase().displayName()
                    + "  |  " + session.event().configValue() + " / " + session.intervalMs() + " ms / "
                    + session.format().configValue();
            detailText = "目标文件: " + formatSingleFileName(session.primaryFile());
            buttonText = "停止并导出";
            buttonEnabled = true;
            highlightStatus = true;
        } else {
            final String backendSuffix = formatBackendTag(snapshot.backendName());
            statusText = "性能分析就绪" + backendSuffix + "  |  当前阶段: " + snapshot.currentPhase().displayName();
            detailText = formatIdleDetail(snapshot);
            buttonText = "开始录制";
            buttonEnabled = true;
            highlightStatus = false;
        }

        if (!Objects.equals(statusText, lastProfilerStatusText)) {
            profilerStatusLabel.setText(statusText);
            lastProfilerStatusText = statusText;
        }
        if (!Objects.equals(highlightStatus, lastProfilerStatusHighlight)) {
            profilerStatusLabel.setColor(highlightStatus
                    ? UISettingsColors.yellowTextColor
                    : UISettingsColors.standardTextColor);
            lastProfilerStatusHighlight = highlightStatus;
        }
        if (!Objects.equals(detailText, lastProfilerDetailText)) {
            profilerDetailLabel.setText(detailText);
            lastProfilerDetailText = detailText;
        }
        if (!Objects.equals(buttonText, lastProfilerButtonText)) {
            profilerActionButton.setText(buttonText);
            lastProfilerButtonText = buttonText;
        }
        if (!Objects.equals(buttonEnabled, lastProfilerButtonEnabled)) {
            profilerActionButton.setEnabled(buttonEnabled);
            lastProfilerButtonEnabled = buttonEnabled;
        }
    }

    private OptionRow createOptionRow(final ConfigOption option, final boolean showBg) {
        final OptionRow row = new OptionRow(ROW_WIDTH, ROW_HEIGHT, showBg);

        final LabelImpl titleLabel = createTitleLabel(option);
        row.add(titleLabel).inTL(LEFT_MARGIN, 5.0f);

        final LabelImpl descLabel = new LabelImpl(option.description(), Fonts.DEFAULT_SMALL);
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
                row.add(toggle).setSize(TOGGLE_WIDTH, CONTROL_HEIGHT).inRMid(RIGHT_MARGIN);

                final OptionControl control = OptionControl.forButton(option, toggle);
                controls.add(control);
                buttonToControl.put(toggle, control);
            }
            case ENUM -> {
                final String value = draft.getString(option);
                final Button button = UIElementFactory.createTextButton(value, BUTTON_FONT, this);
                row.add(button).setSize(ENUM_BUTTON_WIDTH, CONTROL_HEIGHT).inRMid(RIGHT_MARGIN);

                final OptionControl control = OptionControl.forButton(option, button);
                controls.add(control);
                buttonToControl.put(button, control);
            }
            case INT -> {
                final int value = draft.getInt(option);
                final LabelImpl valueLabel = new LabelImpl(formatIntValue(option, value), Fonts.DEFAULT_SMALL);
                valueLabel.setColor(UISettingsColors.buttonText);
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
                bar.setUserAdjustable(true);
                bar.setShowAdjustableIndicator(true);
                bar.setProgress(value);
                bar.forceSync();
                row.add(bar).setSize(SLIDER_WIDTH, SLIDER_HEIGHT).leftOfMid(valueLabel, 8.0f);

                final OptionControl control = OptionControl.forSlider(option, bar, valueLabel);
                controls.add(control);
                sliderControls.add(control);
            }
        }
        return row;
    }

    private LabelImpl createTitleLabel(final ConfigOption option) {
        final boolean restartRequired = option.effect() == ConfigEffect.RESTART_REQUIRED;
        final String text = restartRequired ? option.title() + "  [需重启]" : option.title();
        final LabelImpl label = new LabelImpl(text, Fonts.DEFAULT_SMALL);
        label.setColor(UISettingsColors.standardTextColor);
        label.setAlignment(Alignment.LMID);
        label.setSize(TEXT_COLUMN_WIDTH, 20.0f);
        label.getRenderer().setBorderEnabled(true);
        if (restartRequired) {
            label.setHighlight(new String[]{"[需重启]"});
            label.setHighlightColors(new Color[]{UISettingsColors.yellowTextColor});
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
            final int snapped = snapIntValue(control.option, control.slider.getProgress());
            if (snapped != draft.getInt(control.option)) {
                draft = draft.with(control.option, snapped);
                control.valueLabel.setText(formatIntValue(control.option, snapped));
                if (control.option.advanced()) {
                    refreshAdvancedSummary();
                }
            }
        }
        if (profilerActionButton != null) {
            profilerRefreshAccumulator += Math.max(0.0f, amount);
            if (profilerRefreshAccumulator >= PROFILER_REFRESH_INTERVAL_SECONDS) {
                profilerRefreshAccumulator = 0.0f;
                refreshProfilerControlRow();
            }
        }
    }

    @Override
    public void actionPerformed(final Object event, final Object source) {
        if (!(source instanceof Button button)) {
            return;
        }
        if (button == advancedToggleButton) {
            advancedExpanded = !advancedExpanded;
            buildLayout();
            return;
        }
        if (button == profilerActionButton) {
            final ProfilerRecorder.Snapshot snapshot = SsoProfiler.snapshot();
            final ProfilerRecorder.ActionResult result = snapshot.isRecording()
                    ? SsoProfiler.stopAndExport()
                    : SsoProfiler.startManual();
            showMessage(result.message());
            profilerRefreshAccumulator = 0.0f;
            refreshProfilerControlRow();
            return;
        }
        final OptionControl control = buttonToControl.get(button);
        if (control == null) {
            return;
        }
        final ConfigOption option = control.option;
        switch (option.type()) {
            case BOOLEAN -> {
                final boolean next = button.isChecked();
                draft = draft.with(option, next);
                updateToggleButtonText(button, booleanLabel(next));
                if (option.advanced()) {
                    refreshAdvancedSummary();
                }
            }
            case ENUM -> {
                final List<String> candidates = option.enumValues();
                final String current = draft.getString(option);
                final int index = candidates.indexOf(current);
                final String next = candidates.get((index + 1) % candidates.size());
                draft = draft.with(option, next);
                button.setText(next);
                if (option.advanced()) {
                    refreshAdvancedSummary();
                }
            }
            case INT -> {
                // 整数选项由滑条在 advanceImpl 中同步
            }
        }
    }

    @Override
    public boolean changesPending() {
        return !draft.equals(baseline);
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

    /** 将所有选项草稿重置为默认值并刷新界面控件。 */
    public void resetDefaultsToDraft() {
        draft = SsoConfig.defaults();
        syncControlsFromDraft();
    }

    /** 响应原版「确认重置全部默认设置」：重置全部选项为默认值并立即保存。 */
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
        refreshAdvancedSummary();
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
        if (option == SsoConfigSchema.RENDER_CONTRAIL_MAX_POINTS) {
            return value + " 点";
        }
        if (option == SsoConfigSchema.CAMPAIGN_MARKET_ADVANCE_INTERVAL) {
            return value <= 1 ? "每帧" : "每 " + value + " 帧";
        }
        if (option == SsoConfigSchema.RUNTIME_WORKER_THREADS) {
            return value <= 0 ? "自动" : value + " 线程";
        }
        if (option == SsoConfigSchema.SAVE_PROGRESS_FPS) {
            return value <= 0 ? "自动" : value + " FPS";
        }
        if (option == SsoConfigSchema.LOADING_SPEC_PREFETCH_MB) {
            return value <= 0 ? "关闭" : value + " MB";
        }
        if (option == SsoConfigSchema.PROFILER_INTERVAL_MS) {
            return value + " ms";
        }
        return Integer.toString(value);
    }

    static String formatElapsedDuration(final long elapsedMillis) {
        final long totalSeconds = Math.max(0L, elapsedMillis / 1_000L);
        final long hours = totalSeconds / 3_600L;
        final long minutes = (totalSeconds % 3_600L) / 60L;
        final long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return String.format("%02d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format("%02d:%02d", minutes, seconds);
    }

    private static String formatIdleDetail(final ProfilerRecorder.Snapshot snapshot) {
        final ProfilerRecorder.LastExport lastExport = snapshot.lastExport();
        if (lastExport == null) {
            return "输出目录: " + snapshot.outputDirectory();
        }
        if (lastExport.isSuccess()) {
            return "最近导出: " + formatExportedNames(lastExport.exportedFiles())
                    + " (耗时 " + formatElapsedDuration(lastExport.durationMillis()) + ")";
        }
        return lastExport.errorMessage();
    }

    private static String formatExportedNames(final List<Path> files) {
        return files.stream()
                .map(SSOptimizerSettingsPanel::formatSingleFileName)
                .collect(Collectors.joining(", "));
    }

    private static String formatBackendTag(final String backendName) {
        return backendName != null && !backendName.isBlank() ? " (" + backendName + ")" : "";
    }

    private static String formatSingleFileName(final Path path) {
        final Path fileName = path.getFileName();
        return fileName != null ? fileName.toString() : path.toString();
    }

    private static final class OptionControl {
        final ConfigOption option;
        final Button button;
        final ProgressBar slider;
        final LabelImpl valueLabel;

        private OptionControl(final ConfigOption option,
                              final Button button,
                              final ProgressBar slider,
                              final LabelImpl valueLabel) {
            this.option = option;
            this.button = button;
            this.slider = slider;
            this.valueLabel = valueLabel;
        }

        static OptionControl forButton(final ConfigOption option, final Button button) {
            return new OptionControl(option, button, null, null);
        }

        static OptionControl forSlider(final ConfigOption option,
                                       final ProgressBar slider,
                                       final LabelImpl valueLabel) {
            return new OptionControl(option, null, slider, valueLabel);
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

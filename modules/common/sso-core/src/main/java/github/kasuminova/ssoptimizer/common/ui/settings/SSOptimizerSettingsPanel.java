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
import github.kasuminova.ssoptimizer.api.mod.SsoModCatalogQuery;
import github.kasuminova.ssoptimizer.api.mod.SsoModRecord;
import github.kasuminova.ssoptimizer.api.mod.SsoModState;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.config.ConfigCategory;
import github.kasuminova.ssoptimizer.common.config.ConfigEffect;
import github.kasuminova.ssoptimizer.common.config.ConfigOption;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.profiler.ProfilerRecorder;
import github.kasuminova.ssoptimizer.common.profiler.SsoProfiler;
import github.kasuminova.ssoptimizer.common.runtime.FontLibrary;
import github.kasuminova.ssoptimizer.util.mod.SsoModDisabledStore;
import org.apache.log4j.Logger;

import java.awt.Color;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
    private static final float MIN_ROW_HEIGHT = 48.0f;
    private static final float ROW_TOP_PADDING = 7.0f;
    private static final float ROW_BOTTOM_PADDING = 7.0f;
    private static final float TITLE_DESC_GAP = 4.0f;
    private static final float PROFILER_CONTROL_ROW_HEIGHT = 56.0f;
    private static final float ADVANCED_TOGGLE_ROW_HEIGHT = 54.0f;
    private static final float ROW_GAP = 4.0f;
    private static final float CATEGORY_TOP_GAP = 12.0f;
    private static final float ADVANCED_SECTION_TOP_GAP = 18.0f;
    private static final float BOTTOM_PADDING = 16.0f;

    private static final float TOGGLE_WIDTH = 104.0f;
    private static final float ENUM_BUTTON_WIDTH = 140.0f;
    private static final float STRING_BUTTON_WIDTH = 228.0f;
    private static final float PROFILER_BUTTON_WIDTH = 156.0f;
    private static final float ADVANCED_BUTTON_WIDTH = 156.0f;
    private static final float CONTROL_HEIGHT = 24.0f;
    private static final float PROFILER_BUTTON_HEIGHT = 26.0f;
    private static final float PROFILER_REFRESH_INTERVAL_SECONDS = 0.25f;
    private static final float SLIDER_WIDTH = 170.0f;
    private static final float SLIDER_HEIGHT = 20.0f;
    private static final float SLIDER_VALUE_WIDTH = 72.0f;
    private static final float SLIDER_VALUE_GAP = 8.0f;
    private static final float TEXT_CONTROL_GAP = 24.0f;
    private static final float RIGHT_MARGIN = 14.0f;
    private static final float LEFT_MARGIN = 12.0f;
    private static final float PROFILER_TEXT_COLUMN_WIDTH = 790.0f;

    private final SettingsDialog settingsDialog;
    private final List<OptionControl> controls = new ArrayList<>();
    private final Map<Button, OptionControl> buttonToControl = new IdentityHashMap<>();
    private final List<OptionControl> sliderControls = new ArrayList<>();
    private final Map<Button, String> ssoModToggleButtons = new IdentityHashMap<>();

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
    private Set<String> disabledSsoModsBaseline;
    private Set<String> disabledSsoModsDraft;

    public SSOptimizerSettingsPanel(final SettingsDialog settingsDialog) {
        this.settingsDialog = settingsDialog;
        this.baseline = SsoConfig.current();
        this.draft = this.baseline;
        this.disabledSsoModsBaseline = readDisabledSsoMods();
        this.disabledSsoModsDraft = new LinkedHashSet<>(this.disabledSsoModsBaseline);
        buildLayout();
    }

    private void buildLayout() {
        final float preservedYOffset = scrollPanel != null ? scrollPanel.getYOffset() : 0.0f;

        clearChildren();
        controls.clear();
        buttonToControl.clear();
        sliderControls.clear();
        ssoModToggleButtons.clear();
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
        contentHeight += headerHint.getHeight() + 6.0f;
        UIComponent previous = headerHint;

        for (final ConfigCategory category : ConfigCategory.values()) {
            final List<ConfigOption> options = SsoConfigSchema.standardOptionsInCategory(category);
            if (options.isEmpty() && category != ConfigCategory.PROFILER) {
                continue;
            }

            final LabelImpl categoryLabel = createCategoryLabel(category.displayName());
            scrollPanel.add(categoryLabel).belowLeft(previous, CATEGORY_TOP_GAP);
            contentHeight += categoryLabel.getHeight() + CATEGORY_TOP_GAP;
            previous = categoryLabel;

            boolean shaded = false;
            if (category == ConfigCategory.PROFILER) {
                shaded = true;
                final OptionRow controlRow = createProfilerControlRow();
                scrollPanel.add(controlRow).belowLeft(previous, ROW_GAP);
                contentHeight += controlRow.getHeight() + ROW_GAP;
                previous = controlRow;
            }

            for (final ConfigOption option : options) {
                shaded = !shaded;
                final OptionRow row = createOptionRow(option, shaded);
                scrollPanel.add(row).belowLeft(previous, ROW_GAP);
                contentHeight += row.getHeight() + ROW_GAP;
                previous = row;
            }
        }

        previous = appendSsoModsSection(previous);

        if (SsoConfigSchema.advancedOptionCount() > 0) {
            final OptionRow advancedToggleRow = createAdvancedToggleRow();
            scrollPanel.add(advancedToggleRow).belowLeft(previous, ADVANCED_SECTION_TOP_GAP);
            contentHeight += advancedToggleRow.getHeight() + ADVANCED_SECTION_TOP_GAP;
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
                    contentHeight += categoryLabel.getHeight() + CATEGORY_TOP_GAP;
                    previous = categoryLabel;

                    boolean shaded = false;
                    for (final ConfigOption option : advancedOptions) {
                        shaded = !shaded;
                        final OptionRow row = createOptionRow(option, shaded);
                        scrollPanel.add(row).belowLeft(previous, ROW_GAP);
                        contentHeight += row.getHeight() + ROW_GAP;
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
        label.setAlignment(Alignment.TL);
        label.getRenderer().setBorderEnabled(true);
        final float height = measureWrappedLabelHeight(label, ROW_WIDTH, HEADER_HEIGHT);
        label.setSize(ROW_WIDTH, height);
        return label;
    }

    private LabelImpl createCategoryLabel(final String title) {
        final LabelImpl label = new LabelImpl(title, CATEGORY_FONT);
        label.setColor(UISettingsColors.buttonText);
        label.setAlignment(Alignment.LMID);
        final float height = Math.max(CATEGORY_HEIGHT, (float) Math.ceil(label.getLineHeight()) + 4.0f);
        label.setSize(ROW_WIDTH, height);
        label.getRenderer().setBorderEnabled(true);
        return label;
    }

    private OptionRow createAdvancedToggleRow() {
        final String heading = advancedExpanded ? "[-] 高级设置" : "[+] 高级设置";
        final LabelImpl titleLabel = new LabelImpl(heading, CATEGORY_FONT);
        titleLabel.setColor(UISettingsColors.buttonText);
        titleLabel.setAlignment(Alignment.TL);
        titleLabel.getRenderer().setBorderEnabled(true);
        final float titleHeight = Math.max(22.0f, (float) Math.ceil(titleLabel.getLineHeight()) + 2.0f);
        titleLabel.setSize(PROFILER_TEXT_COLUMN_WIDTH, titleHeight);

        final int totalAdvanced = SsoConfigSchema.advancedOptionCount();
        final int modifiedCount = countModifiedAdvancedOptions(draft);
        final String summaryText = formatAdvancedSummary(advancedExpanded, totalAdvanced, modifiedCount);
        advancedSummaryLabel = new LabelImpl(summaryText, Fonts.DEFAULT_SMALL);
        advancedSummaryLabel.setColor(UISettingsColors.textGrayColor);
        advancedSummaryLabel.setAlignment(Alignment.TL);
        advancedSummaryLabel.getRenderer().setBorderEnabled(true);
        final float summaryHeight = measureWrappedLabelHeight(advancedSummaryLabel, PROFILER_TEXT_COLUMN_WIDTH, 18.0f);
        advancedSummaryLabel.setSize(PROFILER_TEXT_COLUMN_WIDTH, summaryHeight);

        final float textBlockHeight = titleHeight + TITLE_DESC_GAP + summaryHeight;
        final float rowHeight = Math.max(
                ADVANCED_TOGGLE_ROW_HEIGHT,
                ROW_TOP_PADDING + textBlockHeight + ROW_BOTTOM_PADDING
        );
        final float titleY = Math.max(ROW_TOP_PADDING, (float) Math.floor((rowHeight - textBlockHeight) * 0.5f));

        final OptionRow row = new OptionRow(ROW_WIDTH, rowHeight, true);
        row.add(titleLabel).inTL(LEFT_MARGIN, titleY);
        row.add(advancedSummaryLabel).inTL(LEFT_MARGIN, titleY + titleHeight + TITLE_DESC_GAP);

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
        profilerStatusLabel = new LabelImpl("", Fonts.DEFAULT_SMALL);
        profilerStatusLabel.setColor(UISettingsColors.standardTextColor);
        profilerStatusLabel.setAlignment(Alignment.TL);
        profilerStatusLabel.getRenderer().setBorderEnabled(true);
        final float statusHeight = Math.max(20.0f, (float) Math.ceil(profilerStatusLabel.getLineHeight()) + 2.0f);
        profilerStatusLabel.setSize(PROFILER_TEXT_COLUMN_WIDTH, statusHeight);

        profilerDetailLabel = new LabelImpl("", Fonts.DEFAULT_SMALL);
        profilerDetailLabel.setColor(UISettingsColors.textGrayColor);
        profilerDetailLabel.setAlignment(Alignment.TL);
        profilerDetailLabel.getRenderer().setBorderEnabled(true);
        final float detailHeight = Math.max(18.0f, (float) Math.ceil(profilerDetailLabel.getLineHeight()) + 2.0f);
        profilerDetailLabel.setSize(PROFILER_TEXT_COLUMN_WIDTH, detailHeight);

        final float textBlockHeight = statusHeight + TITLE_DESC_GAP + detailHeight;
        final float rowHeight = Math.max(
                PROFILER_CONTROL_ROW_HEIGHT,
                ROW_TOP_PADDING + textBlockHeight + ROW_BOTTOM_PADDING
        );
        final float topY = Math.max(ROW_TOP_PADDING, (float) Math.floor((rowHeight - textBlockHeight) * 0.5f));

        final OptionRow row = new OptionRow(ROW_WIDTH, rowHeight, true);
        row.add(profilerStatusLabel).inTL(LEFT_MARGIN, topY);
        row.add(profilerDetailLabel).inTL(LEFT_MARGIN, topY + statusHeight + TITLE_DESC_GAP);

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
        final float textWidth = textColumnWidthFor(option);

        final LabelImpl titleLabel = createTitleLabel(option, textWidth);
        final float titleHeight = titleLabel.getHeight();

        final LabelImpl descLabel = new LabelImpl(option.description(), Fonts.DEFAULT_SMALL);
        descLabel.setColor(UISettingsColors.textGrayColor);
        descLabel.setAlignment(Alignment.TL);
        descLabel.getRenderer().setBorderEnabled(true);
        final float descHeight = measureWrappedLabelHeight(descLabel, textWidth, 16.0f);
        descLabel.setSize(textWidth, descHeight);

        final float textBlockHeight = titleHeight + TITLE_DESC_GAP + descHeight;
        final float rowHeight = Math.max(
                MIN_ROW_HEIGHT,
                ROW_TOP_PADDING + textBlockHeight + ROW_BOTTOM_PADDING
        );
        final float titleY = Math.max(ROW_TOP_PADDING, (float) Math.floor((rowHeight - textBlockHeight) * 0.5f));

        final OptionRow row = new OptionRow(ROW_WIDTH, rowHeight, showBg);
        row.add(titleLabel).inTL(LEFT_MARGIN, titleY);
        row.add(descLabel).inTL(LEFT_MARGIN, titleY + titleHeight + TITLE_DESC_GAP);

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
                final Button button = UIElementFactory.createTextButton(formatEnumValue(option, value), BUTTON_FONT, this);
                row.add(button).setSize(ENUM_BUTTON_WIDTH, CONTROL_HEIGHT).inRMid(RIGHT_MARGIN);

                final OptionControl control = OptionControl.forButton(option, button);
                controls.add(control);
                buttonToControl.put(button, control);
            }
            case STRING -> {
                final String value = draft.getString(option);
                final Button button = UIElementFactory.createTextButton(formatStringValue(option, value), BUTTON_FONT, this);
                row.add(button).setSize(STRING_BUTTON_WIDTH, CONTROL_HEIGHT).inRMid(RIGHT_MARGIN);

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

                final float sliderSpan = Math.max(1.0f, (float) (option.maxValue() - option.minValue()));
                final ProgressBar bar = new ProgressBar("", 0.0f, sliderSpan);
                bar.setBarColor(UISettingsColors.progressBarStandardColor);
                bar.setRangeMin(0.0f);
                bar.setRangeMax(sliderSpan);
                bar.setRoundBarValue(true);
                bar.setRoundingIncrement(option.step());
                bar.setShowNoText(true);
                bar.setUserAdjustable(true);
                bar.setShowAdjustableIndicator(true);
                bar.setProgress(toSliderProgress(option, value));
                bar.forceSync();
                row.add(bar).setSize(SLIDER_WIDTH, SLIDER_HEIGHT).leftOfMid(valueLabel, SLIDER_VALUE_GAP);

                final OptionControl control = OptionControl.forSlider(option, bar, valueLabel);
                controls.add(control);
                sliderControls.add(control);
            }
        }
        return row;
    }

    private LabelImpl createTitleLabel(final ConfigOption option, final float textWidth) {
        final boolean restartRequired = option.effect() == ConfigEffect.RESTART_REQUIRED;
        final String text = restartRequired ? option.title() + "  [需重启]" : option.title();
        final LabelImpl label = new LabelImpl(text, Fonts.DEFAULT_SMALL);
        label.setColor(UISettingsColors.standardTextColor);
        label.setAlignment(Alignment.TL);
        label.getRenderer().setBorderEnabled(true);
        final float height = measureWrappedLabelHeight(label, textWidth, 18.0f);
        label.setSize(textWidth, height);
        // setSize 会触发 sizeChanged -> setText 清空高亮区间，因此必须在最终定尺后设置高亮
        if (restartRequired) {
            label.setHighlight(new String[]{"[需重启]"});
            label.setHighlightColors(new Color[]{UISettingsColors.yellowTextColor});
        }
        return label;
    }

    private static float textColumnWidthFor(final ConfigOption option) {
        final float controlWidth = switch (option.type()) {
            case BOOLEAN -> TOGGLE_WIDTH;
            case ENUM -> ENUM_BUTTON_WIDTH;
            case STRING -> STRING_BUTTON_WIDTH;
            case INT -> SLIDER_WIDTH + SLIDER_VALUE_GAP + SLIDER_VALUE_WIDTH;
        };
        return ROW_WIDTH - LEFT_MARGIN - RIGHT_MARGIN - controlWidth - TEXT_CONTROL_GAP;
    }

    /**
     * 先按目标宽度执行换行测量，再为 {@link LabelImpl#setSize(float, float)} 附加 2px 容错余量，
     * 防止 {@code BitmapFontRenderer.drawTextWrapped} 因浮点舍入裁掉最后一行。
     */
    private static float measureWrappedLabelHeight(final LabelImpl label,
                                                   final float width,
                                                   final float minHeight) {
        label.autoSizeToWidth(width);
        final float measured = label.getHeight();
        final float base = measured > 0.0f ? measured : label.getLineHeight();
        return Math.max(minHeight, (float) Math.ceil(base) + 2.0f);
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
            final int snapped = fromSliderProgress(control.option, control.slider.getProgress());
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
        final String toggledModId = ssoModToggleButtons.get(button);
        if (toggledModId != null) {
            final boolean enabled = button.isChecked();
            if (enabled) {
                disabledSsoModsDraft.remove(toggledModId);
            } else {
                disabledSsoModsDraft.add(toggledModId);
            }
            updateToggleButtonText(button, booleanLabel(enabled));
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
                button.setText(formatEnumValue(option, next));
                if (option.advanced()) {
                    refreshAdvancedSummary();
                }
            }
            case STRING -> openFontPicker(option, button);
            case INT -> {
                // 整数选项由滑条在 advanceImpl 中同步
            }
        }
    }

    @Override
    public boolean changesPending() {
        return !draft.equals(baseline) || !disabledSsoModsDraft.equals(disabledSsoModsBaseline);
    }

    @Override
    public void commitChanges() {
        if (!changesPending()) {
            return;
        }
        final boolean configChanged = !draft.equals(baseline);
        final boolean ssoModsChanged = !disabledSsoModsDraft.equals(disabledSsoModsBaseline);
        boolean restartRequired = ssoModsChanged;
        boolean fontChanged = false;
        boolean anyApplied = false;

        if (configChanged) {
            final SsoConfig.SaveResult result = SsoConfig.saveAndApply(draft);
            if (!result.success()) {
                LOGGER.warn("[SSOptimizer] 保存配置失败: " + result.errorMessage());
                showMessage("SSOptimizer 设置保存失败: " + result.errorMessage());
                return;
            }
            baseline = SsoConfig.current();
            draft = baseline;
            restartRequired = restartRequired || result.restartRequired();
            fontChanged = hasFontOptionChange(result.changedOptions());
            anyApplied = !result.changedOptions().isEmpty();
        }

        if (ssoModsChanged) {
            final SsoModCatalogQuery query = ServiceRegistry.getOrNull(SsoModCatalogQuery.class);
            if (query != null) {
                try {
                    SsoModDisabledStore.write(query.disabledModsFile(), disabledSsoModsDraft);
                    disabledSsoModsBaseline = Set.copyOf(disabledSsoModsDraft);
                    anyApplied = true;
                } catch (final IOException e) {
                    LOGGER.error("[SSOptimizer] 保存 SSO 扩展模组开关失败: " + query.disabledModsFile(), e);
                    showMessage("SSO 扩展模组开关保存失败: " + e.getMessage());
                    return;
                }
            }
        }

        if (fontChanged) {
            buildLayout();
        } else {
            syncControlsFromDraft();
        }
        if (restartRequired) {
            showMessage("SSOptimizer 设置已保存，部分选项将在重启游戏后生效");
        } else if (anyApplied) {
            showMessage("SSOptimizer 设置已保存并即时生效");
        }
    }

    @Override
    public void rollbackChanges() {
        draft = baseline;
        disabledSsoModsDraft = new LinkedHashSet<>(disabledSsoModsBaseline);
        syncControlsFromDraft();
    }

    /** 将所有选项草稿重置为默认值并刷新界面控件。 */
    public void resetDefaultsToDraft() {
        draft = SsoConfig.defaults();
        disabledSsoModsDraft.clear();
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
        final SsoModCatalogQuery query = ServiceRegistry.getOrNull(SsoModCatalogQuery.class);
        final boolean ssoModsChanged = !disabledSsoModsBaseline.isEmpty();
        if (query != null && ssoModsChanged) {
            try {
                SsoModDisabledStore.write(query.disabledModsFile(), Set.of());
                disabledSsoModsBaseline = Set.of();
                disabledSsoModsDraft = new LinkedHashSet<>();
            } catch (final IOException e) {
                LOGGER.error("[SSOptimizer] 重置 SSO 扩展模组开关失败: " + query.disabledModsFile(), e);
                syncControlsFromDraft();
                showMessage("主配置已重置，但 SSO 扩展模组开关重置失败: " + e.getMessage());
                return;
            }
        }
        if (hasFontOptionChange(result.changedOptions())) {
            buildLayout();
        } else {
            syncControlsFromDraft();
        }
        if (result.restartRequired() || ssoModsChanged) {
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
                case ENUM -> control.button.setText(formatEnumValue(option, draft.getString(option)));
                case STRING -> control.button.setText(formatStringValue(option, draft.getString(option)));
                case INT -> {
                    final int value = draft.getInt(option);
                    control.slider.setProgress(toSliderProgress(option, value));
                    control.slider.forceSync();
                    control.valueLabel.setText(formatIntValue(option, value));
                }
            }
        }
        for (final Map.Entry<Button, String> entry : ssoModToggleButtons.entrySet()) {
            final boolean enabled = !disabledSsoModsDraft.contains(entry.getValue());
            entry.getKey().setChecked(enabled);
            updateToggleButtonText(entry.getKey(), booleanLabel(enabled));
        }
        refreshAdvancedSummary();
    }

    private UIComponent appendSsoModsSection(final UIComponent anchor) {
        final SsoModCatalogQuery query = ServiceRegistry.getOrNull(SsoModCatalogQuery.class);
        if (query == null) {
            return anchor;
        }
        UIComponent previous = anchor;
        final LabelImpl categoryLabel = createCategoryLabel("SSO 扩展模组");
        scrollPanel.add(categoryLabel).belowLeft(previous, CATEGORY_TOP_GAP);
        contentHeight += categoryLabel.getHeight() + CATEGORY_TOP_GAP;
        previous = categoryLabel;

        final List<SsoModRecord> records = query.records();
        if (records.isEmpty()) {
            final OptionRow emptyRow = createSsoModEmptyRow(query.modsDirectory());
            scrollPanel.add(emptyRow).belowLeft(previous, ROW_GAP);
            contentHeight += emptyRow.getHeight() + ROW_GAP;
            return emptyRow;
        }

        boolean shaded = false;
        final Set<String> seenToggleIds = new LinkedHashSet<>();
        for (final SsoModRecord record : records) {
            shaded = !shaded;
            final boolean toggleable = record.state() != SsoModState.INVALID_MANIFEST
                    && seenToggleIds.add(record.metadata().id());
            final OptionRow row = createSsoModRow(record, shaded, toggleable);
            scrollPanel.add(row).belowLeft(previous, ROW_GAP);
            contentHeight += row.getHeight() + ROW_GAP;
            previous = row;
        }
        return previous;
    }

    private OptionRow createSsoModEmptyRow(final Path modsDirectory) {
        final float textWidth = ROW_WIDTH - LEFT_MARGIN - RIGHT_MARGIN;
        final LabelImpl titleLabel = new LabelImpl("未检测到 SSO 扩展模组", Fonts.DEFAULT_SMALL);
        titleLabel.setColor(UISettingsColors.standardTextColor);
        titleLabel.setAlignment(Alignment.TL);
        titleLabel.getRenderer().setBorderEnabled(true);
        final float titleHeight = Math.max(20.0f, (float) Math.ceil(titleLabel.getLineHeight()) + 2.0f);
        titleLabel.setSize(textWidth, titleHeight);

        final LabelImpl descLabel = new LabelImpl(
                "存放目录: " + modsDirectory + "  |  将 SSO 模组 JAR 放入该目录后重启游戏即可自动解析",
                Fonts.DEFAULT_SMALL
        );
        descLabel.setColor(UISettingsColors.textGrayColor);
        descLabel.setAlignment(Alignment.TL);
        descLabel.getRenderer().setBorderEnabled(true);
        final float descHeight = measureWrappedLabelHeight(descLabel, textWidth, 16.0f);
        descLabel.setSize(textWidth, descHeight);

        final float textBlockHeight = titleHeight + TITLE_DESC_GAP + descHeight;
        final float rowHeight = Math.max(MIN_ROW_HEIGHT, ROW_TOP_PADDING + textBlockHeight + ROW_BOTTOM_PADDING);
        final float titleY = Math.max(ROW_TOP_PADDING, (float) Math.floor((rowHeight - textBlockHeight) * 0.5f));
        final OptionRow row = new OptionRow(ROW_WIDTH, rowHeight, true);
        row.add(titleLabel).inTL(LEFT_MARGIN, titleY);
        row.add(descLabel).inTL(LEFT_MARGIN, titleY + titleHeight + TITLE_DESC_GAP);
        return row;
    }

    private OptionRow createSsoModRow(final SsoModRecord record, final boolean showBg, final boolean toggleable) {
        final float textWidth = toggleable
                ? ROW_WIDTH - LEFT_MARGIN - RIGHT_MARGIN - TOGGLE_WIDTH - TEXT_CONTROL_GAP
                : ROW_WIDTH - LEFT_MARGIN - RIGHT_MARGIN;

        final String versionPart = record.metadata().version().isBlank() ? "" : " v" + record.metadata().version();
        final String heading = record.metadata().name() + versionPart + "  [" + formatSsoModState(record.state()) + "]  [需重启]";
        final LabelImpl titleLabel = new LabelImpl(heading, Fonts.DEFAULT_SMALL);
        titleLabel.setColor(record.isActive() ? UISettingsColors.standardTextColor : UISettingsColors.yellowTextColor);
        titleLabel.setAlignment(Alignment.TL);
        titleLabel.getRenderer().setBorderEnabled(true);
        final float titleHeight = measureWrappedLabelHeight(titleLabel, textWidth, 20.0f);
        titleLabel.setSize(textWidth, titleHeight);

        final StringBuilder detail = new StringBuilder();
        if (!record.metadata().description().isBlank()) {
            detail.append(record.metadata().description());
        }
        if (!record.detail().isBlank() && !record.isActive()) {
            if (detail.length() > 0) {
                detail.append("  |  ");
            }
            detail.append(record.detail());
        }
        if (detail.length() == 0) {
            detail.append("ID: ").append(record.metadata().id());
        }
        final LabelImpl descLabel = new LabelImpl(detail.toString(), Fonts.DEFAULT_SMALL);
        descLabel.setColor(UISettingsColors.textGrayColor);
        descLabel.setAlignment(Alignment.TL);
        descLabel.getRenderer().setBorderEnabled(true);
        final float descHeight = measureWrappedLabelHeight(descLabel, textWidth, 16.0f);
        descLabel.setSize(textWidth, descHeight);

        final float textBlockHeight = titleHeight + TITLE_DESC_GAP + descHeight;
        final float rowHeight = Math.max(MIN_ROW_HEIGHT, ROW_TOP_PADDING + textBlockHeight + ROW_BOTTOM_PADDING);
        final float titleY = Math.max(ROW_TOP_PADDING, (float) Math.floor((rowHeight - textBlockHeight) * 0.5f));

        final OptionRow row = new OptionRow(ROW_WIDTH, rowHeight, showBg);
        row.add(titleLabel).inTL(LEFT_MARGIN, titleY);
        row.add(descLabel).inTL(LEFT_MARGIN, titleY + titleHeight + TITLE_DESC_GAP);

        if (toggleable) {
            final boolean enabled = !disabledSsoModsDraft.contains(record.metadata().id());
            final Button toggle = UIElementFactory.createToggleButton(
                    booleanLabel(enabled), BUTTON_FONT, ToggleButton.Size.SMALL, this);
            toggle.setChecked(enabled);
            row.add(toggle).setSize(TOGGLE_WIDTH, CONTROL_HEIGHT).inRMid(RIGHT_MARGIN);
            ssoModToggleButtons.put(toggle, record.metadata().id());
        }
        return row;
    }

    private static Set<String> readDisabledSsoMods() {
        final SsoModCatalogQuery query = ServiceRegistry.getOrNull(SsoModCatalogQuery.class);
        if (query == null) {
            return Set.of();
        }
        try {
            return SsoModDisabledStore.read(query.disabledModsFile());
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 读取 SSO 扩展模组禁用列表失败: " + query.disabledModsFile(), e);
            return Set.of();
        }
    }

    private static String formatSsoModState(final SsoModState state) {
        return switch (state) {
            case ACTIVE -> "已激活";
            case DISABLED_BY_USER -> "已禁用";
            case INACTIVE_MISSING_GAME_MOD -> "未启用前置模组";
            case INACTIVE_VERSION_MISMATCH -> "版本不匹配";
            case INACTIVE_MISSING_SSO_MOD -> "缺少依赖";
            case INACTIVE_CONFLICT -> "冲突";
            case INACTIVE_NAMESPACE_MISMATCH -> "模式不匹配";
            case INVALID_MANIFEST -> "清单无效";
            case FAILED_INIT -> "初始化失败";
        };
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

    /**
     * 原版 {@link ProgressBar} 内部将 {@code shownMin} 默认设为 {@code 0} 并在每帧钳位，
     * 传入负数下界会导致滑条无法拖入负区；因此统一将逻辑区间平移至 {@code [0, max - min]}。
     */
    static float toSliderProgress(final ConfigOption option, final int value) {
        return (float) (value - option.minValue());
    }

    static int fromSliderProgress(final ConfigOption option, final float sliderProgress) {
        return snapIntValue(option, option.minValue() + sliderProgress);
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
        if (option == SsoConfigSchema.RUNTIME_WORKER_THREADS
                || option == SsoConfigSchema.LOADING_TEX_COMPRESS_THREADS) {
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
        if (option == SsoConfigSchema.FONT_OUTLINE_WIDTH) {
            return value <= 0 ? "关闭" : String.format(Locale.ROOT, "%.2f px", value / 100.0f);
        }
        if (option == SsoConfigSchema.FONT_OUTLINE_ALPHA
                || option == SsoConfigSchema.FONT_SIZE_SCALE
                || option == SsoConfigSchema.FONT_CJK_SIZE_SCALE
                || option == SsoConfigSchema.FONT_SMALL_SIZE_SCALE) {
            return value + "%";
        }
        if (option == SsoConfigSchema.FONT_GAMMA) {
            return String.format(Locale.ROOT, "%.2f", value / 100.0f);
        }
        if (option == SsoConfigSchema.FONT_WEIGHT) {
            return value <= 0 ? "0.00 px" : String.format(Locale.ROOT, "+%.2f px", value / 100.0f);
        }
        if (option == SsoConfigSchema.FONT_LETTER_SPACING) {
            return value == 0 ? "0 px" : String.format(Locale.ROOT, "%+d px", value);
        }
        if (option == SsoConfigSchema.FONT_VERTICAL_OFFSET) {
            final float px = value * 0.2f;
            return value == 0 ? "0.0 px" : String.format(Locale.ROOT, "%+.1f px", px);
        }
        return Integer.toString(value);
    }

    private void openFontPicker(final ConfigOption option, final Button button) {
        if (settingsDialog == null || settingsDialog.getDialogParent() == null) {
            return;
        }
        final FontLibrary library = ServiceRegistry.getOrNull(FontLibrary.class);
        final FontPickerDialog dialog = new FontPickerDialog(
                settingsDialog.getDialogParent(),
                "选择 " + option.title(),
                draft.getString(option),
                defaultFontLabel(option),
                option == SsoConfigSchema.FONT_CJK_FONT,
                library,
                selectedId -> {
                    draft = draft.with(option, selectedId);
                    button.setText(formatStringValue(option, selectedId));
                    if (option.advanced()) {
                        refreshAdvancedSummary();
                    }
                }
        );
        dialog.show(0.2f, 0.15f);
    }

    private static boolean hasFontOptionChange(final List<ConfigOption> changed) {
        for (final ConfigOption option : changed) {
            if (option.key().startsWith("font.")) {
                return true;
            }
        }
        return false;
    }

    private static String formatEnumValue(final ConfigOption option, final String value) {
        if (option == SsoConfigSchema.FONT_FILTER_MODE) {
            return switch (value) {
                case "auto" -> "自动";
                case "linear" -> "线性平滑";
                case "nearest" -> "邻近锐利";
                default -> value;
            };
        }
        return value;
    }

    private static String formatStringValue(final ConfigOption option, final String value) {
        final String defaultLabel = defaultFontLabel(option);
        final FontLibrary library = ServiceRegistry.getOrNull(FontLibrary.class);
        final String label = library != null
                ? library.resolveDisplayLabel(value, defaultLabel)
                : (value == null || value.isBlank() || "default".equalsIgnoreCase(value) ? defaultLabel : value);
        return label.length() > 22 ? label.substring(0, 19) + "..." : label;
    }

    private static String defaultFontLabel(final ConfigOption option) {
        if (option == SsoConfigSchema.FONT_CJK_FONT) {
            return "默认 (MiSans)";
        }
        if (option == SsoConfigSchema.FONT_UI_FONT) {
            return "默认 (原版匹配)";
        }
        if (option == SsoConfigSchema.FONT_TITLE_FONT) {
            return "默认 (Orbitron)";
        }
        if (option == SsoConfigSchema.FONT_MONO_FONT) {
            return "默认 (Oxanium)";
        }
        return "默认";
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

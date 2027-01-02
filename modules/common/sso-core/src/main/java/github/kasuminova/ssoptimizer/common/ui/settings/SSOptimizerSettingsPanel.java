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
import com.fs.starfarer.ui.TextFieldImpl;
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
import github.kasuminova.ssoptimizer.common.profiler.AsyncProfilerLoader;
import github.kasuminova.ssoptimizer.common.profiler.ProfileEvent;
import github.kasuminova.ssoptimizer.common.profiler.ProfilerRecorder;
import github.kasuminova.ssoptimizer.common.profiler.ProfilerSettings;
import github.kasuminova.ssoptimizer.common.profiler.SsoProfiler;
import github.kasuminova.ssoptimizer.util.mod.SsoModDisabledStore;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.awt.Color;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 嵌入原版设置对话框的 SSOptimizer 配置标签页。
 * 仅在游戏 UI 主线程创建与交互，保存时委托 {@link SsoConfig#saveAndApply(SsoConfigData)}。
 */
public final class SSOptimizerSettingsPanel extends Panel implements SettingsTab, ActionListener {

    private static final Logger LOGGER = Logger.getLogger(SSOptimizerSettingsPanel.class);

    // 只过滤当前平台能调节的非独立字体面板控件，保留配置文件中其他平台的设置。
    private static final List<ConfigOption> ADVANCED_CONTROLS = SsoConfigSchema.advancedOptions().stream()
            .filter(option -> !SsoConfigSchema.isDedicatedFontOption(option))
            .filter(option -> {
                if (option == SsoConfigSchema.PROFILER_CPU_INTERVAL_US
                        || option == SsoConfigSchema.PROFILER_HARDWARE_EVENT
                        || option == SsoConfigSchema.PROFILER_HARDWARE_PERIOD) {
                    return ProfileEvent.HARDWARE.supportedOn(AsyncProfilerLoader.PLATFORM);
                }
                if (option == SsoConfigSchema.PROFILER_WALL_INTERVAL_MS
                        || option == SsoConfigSchema.PROFILER_ALLOCATION_INTERVAL_KB
                        || option == SsoConfigSchema.PROFILER_TRACE_METHOD) {
                    return AsyncProfilerLoader.PLATFORM != null;
                }
                return true;
            }).toList();

    private static final String CATEGORY_FONT = Fonts.ORBITRON_20AA;
    private static final String BUTTON_FONT   = Fonts.ORBITRON_12;

    private static final float ROW_WIDTH          = 990.0f;
    private static final float TOOLTIP_WIDTH      = 460.0f;
    private static final float HEADER_HEIGHT      = 24.0f;
    private static final float CATEGORY_HEIGHT    = 28.0f;
    private static final float MIN_ROW_HEIGHT     = 34.0f;
    private static final float ROW_TOP_PADDING    = 6.0f;
    private static final float ROW_BOTTOM_PADDING = 6.0f;
    private static final float TITLE_DESC_GAP     = 4.0f;

    private static final float ROW_GAP          = 4.0f;
    private static final float CATEGORY_TOP_GAP = 12.0f;
    private static final float BOTTOM_PADDING   = 16.0f;

    private static final float PROFILER_CONTROL_ROW_HEIGHT = 56.0f;
    private static final float ADVANCED_TOGGLE_ROW_HEIGHT  = 54.0f;
    private static final float ADVANCED_SECTION_TOP_GAP    = 18.0f;

    private static final float TOGGLE_WIDTH         = 104.0f;
    private static final float ENUM_BUTTON_WIDTH    = 140.0f;
    private static final float STRING_BUTTON_WIDTH  = 228.0f;
    private static final float ACTION_BUTTON_WIDTH  = 156.0f;
    private static final float CONTROL_HEIGHT       = 24.0f;
    private static final float ACTION_BUTTON_HEIGHT = 26.0f;
    private static final float PROFILER_BUTTON_GAP  = 8.0f;

    private static final float SLIDER_WIDTH       = 170.0f;
    private static final float SLIDER_HEIGHT      = 20.0f;
    private static final float SLIDER_VALUE_WIDTH = 72.0f;
    private static final float SLIDER_VALUE_GAP   = 8.0f;
    private static final float TEXT_CONTROL_GAP   = 24.0f;
    private static final float RIGHT_MARGIN       = 14.0f;
    private static final float LEFT_MARGIN        = 12.0f;

    private static final float PROFILER_OPEN_DIR_BUTTON_WIDTH    = 112.0f;
    private static final float PROFILER_REFRESH_INTERVAL_SECONDS = 0.25f;
    private static final float ADVANCED_TEXT_COLUMN_WIDTH        = ROW_WIDTH - LEFT_MARGIN - RIGHT_MARGIN - ACTION_BUTTON_WIDTH - TEXT_CONTROL_GAP;
    private static final float PROFILER_TEXT_COLUMN_WIDTH        = ADVANCED_TEXT_COLUMN_WIDTH - PROFILER_BUTTON_GAP - PROFILER_OPEN_DIR_BUTTON_WIDTH;

    private final @Nullable SettingsDialog settingsDialog;
    private final @Nullable Runnable       openFontTabCallback;
    private final @Nullable Runnable       commitCoordinator;

    private final List<OptionControl>        controls        = new ArrayList<>();
    private final Map<Button, OptionControl> buttonToControl = new IdentityHashMap<>();
    private final List<OptionControl>        sliderControls  = new ArrayList<>();

    private final Map<Button, String> ssoModToggleButtons = new IdentityHashMap<>();

    private @Nullable ScrollPanelImpl scrollPanel;
    private @Nullable TextFieldImpl   traceMethodField;
    private @Nullable Button          openFontSettingsButton;
    private @Nullable LabelImpl       profilerStatusLabel;
    private @Nullable LabelImpl       profilerDetailLabel;
    private @Nullable Button          profilerActionButton;
    private @Nullable Button          profilerOpenDirButton;
    private @Nullable LabelImpl       advancedSummaryLabel;
    private @Nullable Button          advancedToggleButton;

    private boolean advancedExpanded;
    private float   profilerRefreshAccumulator;

    private @Nullable String  lastProfilerStatusText;
    private @Nullable String  lastProfilerDetailText;
    private @Nullable String  lastProfilerButtonText;
    private @Nullable Boolean lastProfilerButtonEnabled;
    private @Nullable Boolean lastProfilerStatusHighlight;

    private float         contentHeight;
    private SsoConfigData baseline;
    private SsoConfigData draft;
    private Set<String>   disabledSsoModsBaseline;
    private Set<String>   disabledSsoModsDraft;

    public SSOptimizerSettingsPanel(final @Nullable SettingsDialog settingsDialog) {
        this(settingsDialog, null, null);
    }

    public SSOptimizerSettingsPanel(final @Nullable SettingsDialog settingsDialog,
                                    final @Nullable Runnable openFontTabCallback) {
        this(settingsDialog, openFontTabCallback, null);
    }

    public SSOptimizerSettingsPanel(final @Nullable SettingsDialog settingsDialog,
                                    final @Nullable Runnable openFontTabCallback,
                                    final @Nullable Runnable commitCoordinator) {
        this.settingsDialog = settingsDialog;
        this.openFontTabCallback = openFontTabCallback;
        this.commitCoordinator = commitCoordinator;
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
        traceMethodField = null;
        openFontSettingsButton = null;
        profilerStatusLabel = null;
        profilerDetailLabel = null;
        profilerActionButton = null;
        profilerOpenDirButton = null;
        advancedSummaryLabel = null;
        advancedToggleButton = null;
        profilerRefreshAccumulator = 0.0f;
        lastProfilerStatusText = null;
        lastProfilerDetailText = null;
        lastProfilerButtonText = null;
        lastProfilerButtonEnabled = null;
        lastProfilerStatusHighlight = null;

        final ScrollPanelImpl scroll = new ScrollPanelImpl();
        scroll.setShowScrollbars(true);
        scroll.setUseMWheel(true);
        scrollPanel = scroll;
        contentHeight = 0.0f;

        final LabelImpl headerHint = createWrappedLabel(
                "配置: " + SsoConfig.configFile() + "  |  悬浮配置项查看说明  |  [需重启] 下次启动生效",
                Fonts.DEFAULT_SMALL, UISettingsColors.textGrayColor, ROW_WIDTH, HEADER_HEIGHT, true);
        scroll.add(headerHint).inTMid(6.0f);
        contentHeight += headerHint.getHeight() + 6.0f;
        UIComponent previous = headerHint;

        for (final ConfigCategory category : ConfigCategory.values()) {
            final List<ConfigOption> options = SsoConfigSchema.standardOptionsInCategory(category).stream()
                    .filter(option -> !SsoConfigSchema.isDedicatedFontOption(option))
                    .toList();
            if (options.isEmpty() && category != ConfigCategory.PROFILER) {
                continue;
            }
            previous = appendBelow(scroll, previous, createCategoryLabel(category.displayName()), CATEGORY_TOP_GAP);
            boolean shaded = false;
            if (category == ConfigCategory.PROFILER) {
                shaded = true;
                previous = appendBelow(scroll, previous, createProfilerControlRow(), ROW_GAP);
            }
            previous = appendOptionRows(scroll, previous, options, shaded);
            if (category == ConfigCategory.FONT_IME && openFontTabCallback != null) {
                previous = appendBelow(scroll, previous, createOpenFontSettingsRow(!((options.size() & 1) == 1)), ROW_GAP);
            }
        }

        previous = appendSsoModsSection(scroll, previous);

        if (!ADVANCED_CONTROLS.isEmpty()) {
            previous = appendBelow(scroll, previous, createAdvancedToggleRow(), ADVANCED_SECTION_TOP_GAP);
            if (advancedExpanded) {
                for (final ConfigCategory category : ConfigCategory.values()) {
                    final List<ConfigOption> advancedOptions = ADVANCED_CONTROLS.stream()
                            .filter(option -> option.category() == category).toList();
                    if (advancedOptions.isEmpty()) {
                        continue;
                    }
                    final String sectionTitle = category == ConfigCategory.DIAGNOSTICS
                            ? category.displayName()
                            : "高级 · " + category.displayName();
                    previous = appendBelow(scroll, previous, createCategoryLabel(sectionTitle), CATEGORY_TOP_GAP);
                    previous = appendOptionRows(scroll, previous, advancedOptions, false);
                }
            }
        }

        contentHeight += BOTTOM_PADDING;
        add(scroll).inTL(0.0f, 0.0f);

        syncControlsFromDraft();
        refreshProfilerControlRow();
        sizeChanged(getPosition().getWidth(), getPosition().getHeight());
        pack();
        if (preservedYOffset != 0.0f) {
            final float maxOffset = Math.max(0.0f, contentHeight - getPosition().getHeight());
            scroll.setYOffset(Math.max(0.0f, Math.min(preservedYOffset, maxOffset)));
            scroll.clampOffset();
        }
    }

    private UIComponent appendBelow(final ScrollPanelImpl scroll,
                                    final UIComponent previous,
                                    final UIComponent child,
                                    final float gap) {
        scroll.add(child).belowLeft(previous, gap);
        contentHeight += child.getHeight() + gap;
        return child;
    }

    private UIComponent appendOptionRows(final ScrollPanelImpl scroll,
                                         final UIComponent anchor,
                                         final List<ConfigOption> options,
                                         final boolean startShaded) {
        UIComponent previous = anchor;
        boolean shaded = startShaded;
        for (final ConfigOption option : options) {
            shaded = !shaded;
            previous = appendBelow(scroll, previous, createOptionRow(option, shaded), ROW_GAP);
        }
        return previous;
    }

    private static LabelImpl createWrappedLabel(final String text,
                                                final String font,
                                                final Color color,
                                                final float width,
                                                final float minHeight,
                                                final boolean wrap) {
        final LabelImpl label = new LabelImpl(text, font);
        label.setColor(color);
        label.setAlignment(Alignment.TL);
        label.getRenderer().setBorderEnabled(true);
        final float height = wrap
                ? measureWrappedLabelHeight(label, width, minHeight)
                : Math.max(minHeight, (float) Math.ceil(label.getLineHeight()) + 2.0f);
        label.setSize(width, height);
        return label;
    }

    private static OptionRow createTwoLineRow(final LabelImpl titleLabel,
                                              final LabelImpl descLabel,
                                              final float minRowHeight,
                                              final boolean showBg) {
        final float titleHeight = titleLabel.getHeight();
        final float textBlockHeight = titleHeight + TITLE_DESC_GAP + descLabel.getHeight();
        final float rowHeight = Math.max(minRowHeight, ROW_TOP_PADDING + textBlockHeight + ROW_BOTTOM_PADDING);
        final float titleY = Math.max(ROW_TOP_PADDING, (float) Math.floor((rowHeight - textBlockHeight) * 0.5f));

        final OptionRow row = new OptionRow(ROW_WIDTH, rowHeight, showBg);
        row.add(titleLabel).inTL(LEFT_MARGIN, titleY);
        row.add(descLabel).inTL(LEFT_MARGIN, titleY + titleHeight + TITLE_DESC_GAP);
        return row;
    }

    private LabelImpl createCategoryLabel(final String title) {
        final LabelImpl label = new LabelImpl(title, CATEGORY_FONT);
        label.setColor(UISettingsColors.buttonText);
        label.setAlignment(Alignment.LMID);
        label.setSize(ROW_WIDTH, Math.max(CATEGORY_HEIGHT, (float) Math.ceil(label.getLineHeight()) + 4.0f));
        label.getRenderer().setBorderEnabled(true);
        return label;
    }

    private static OptionRow createSingleLineRow(final LabelImpl titleLabel,
                                                 final float minRowHeight,
                                                 final boolean showBg) {
        final float rowHeight = Math.max(minRowHeight, titleLabel.getHeight() + ROW_TOP_PADDING + ROW_BOTTOM_PADDING);
        final OptionRow row = new OptionRow(ROW_WIDTH, rowHeight, showBg);
        row.add(titleLabel).inLMid(LEFT_MARGIN);
        return row;
    }

    private OptionRow createOpenFontSettingsRow(final boolean showBg) {
        final LabelImpl titleLabel = createSingleLineLabel(
                "字体与实时预览设置", Fonts.DEFAULT_SMALL, UISettingsColors.standardTextColor,
                ADVANCED_TEXT_COLUMN_WIDTH, 22.0f);
        final OptionRow row = createSingleLineRow(titleLabel, MIN_ROW_HEIGHT, showBg);
        SettingsTooltips.attachBelow(
                row,
                "在独立的「字体设置」标签页中按原版字体角色配置首选与备选字体链、多字重、实时渲染微调与多分辨率预览。",
                TOOLTIP_WIDTH, true);
        openFontSettingsButton = UIElementFactory.createTextButton("打开字体设置", BUTTON_FONT, this);
        row.add(openFontSettingsButton).setSize(ACTION_BUTTON_WIDTH, ACTION_BUTTON_HEIGHT).inRMid(RIGHT_MARGIN);
        return row;
    }

    private OptionRow createAdvancedToggleRow() {
        final LabelImpl titleLabel = createWrappedLabel(
                advancedExpanded ? "[-] 高级设置" : "[+] 高级设置",
                CATEGORY_FONT, UISettingsColors.buttonText, ADVANCED_TEXT_COLUMN_WIDTH, 22.0f, false);
        final String summaryText = formatAdvancedSummary(
                advancedExpanded, ADVANCED_CONTROLS.size(), countModifiedAdvancedOptions(draft));
        advancedSummaryLabel = createWrappedLabel(
                summaryText, Fonts.DEFAULT_SMALL, UISettingsColors.textGrayColor, ADVANCED_TEXT_COLUMN_WIDTH, 18.0f, true);

        final OptionRow row = createTwoLineRow(titleLabel, advancedSummaryLabel, ADVANCED_TOGGLE_ROW_HEIGHT, true);
        advancedToggleButton = UIElementFactory.createTextButton(
                advancedExpanded ? "收起高级设置" : "展开高级设置", BUTTON_FONT, this);
        row.add(advancedToggleButton).setSize(ACTION_BUTTON_WIDTH, ACTION_BUTTON_HEIGHT).inRMid(RIGHT_MARGIN);
        return row;
    }

    private void refreshAdvancedSummary() {
        if (advancedSummaryLabel == null) {
            return;
        }
        advancedSummaryLabel.setText(formatAdvancedSummary(
                advancedExpanded, ADVANCED_CONTROLS.size(), countModifiedAdvancedOptions(draft)));
    }

    static int countModifiedAdvancedOptions(final SsoConfigData data) {
        int modified = 0;
        for (final ConfigOption option : ADVANCED_CONTROLS) {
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
        return modifiedCount > 0 ? base + "  |  " + modifiedCount + " 项已偏离默认值" : base;
    }

    private OptionRow createProfilerControlRow() {
        profilerStatusLabel = createWrappedLabel(
                "", Fonts.DEFAULT_SMALL, UISettingsColors.standardTextColor, PROFILER_TEXT_COLUMN_WIDTH, 20.0f, false);
        profilerDetailLabel = createWrappedLabel(
                "", Fonts.DEFAULT_SMALL, UISettingsColors.textGrayColor, PROFILER_TEXT_COLUMN_WIDTH, 18.0f, false);

        final OptionRow row = createTwoLineRow(profilerStatusLabel, profilerDetailLabel, PROFILER_CONTROL_ROW_HEIGHT, true);
        profilerActionButton = UIElementFactory.createTextButton("开始录制", BUTTON_FONT, this);
        row.add(profilerActionButton).setSize(ACTION_BUTTON_WIDTH, ACTION_BUTTON_HEIGHT).inRMid(RIGHT_MARGIN);
        profilerOpenDirButton = UIElementFactory.createTextButton("打开目录", BUTTON_FONT, this);
        row.add(profilerOpenDirButton)
                .setSize(PROFILER_OPEN_DIR_BUTTON_WIDTH, ACTION_BUTTON_HEIGHT)
                .leftOfMid(profilerActionButton, PROFILER_BUTTON_GAP);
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

        final ProfilerRecorder.ActiveSession session = snapshot.activeSession();
        if (!snapshot.available()) {
            statusText = "性能分析不可用: " + snapshot.unavailableReason();
            detailText = "输出目录: " + formatDirectoryPath(snapshot.outputDirectory());
            buttonText = "当前不可用";
            buttonEnabled = false;
            highlightStatus = true;
        } else if (session != null) {
            statusText = "正在录制 [" + formatElapsedDuration(snapshot.activeElapsedMillis()) + "]"
                    + formatBackendTag(snapshot.backendName())
                    + "  |  " + session.origin().displayName() + " · " + session.phase().displayName()
                    + "  |  " + session.settings().event().displayName();
            detailText = "导出设置 · " + session.settings().compression().displayName()
                    + "  |  " + formatSingleFileName(session.exportTarget());
            buttonText = "停止并导出";
            buttonEnabled = true;
            highlightStatus = true;
        } else {
            statusText = "性能分析就绪" + formatBackendTag(snapshot.backendName())
                    + "  |  当前阶段: " + snapshot.currentPhase().displayName();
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
        final OptionRow row = createSingleLineRow(titleLabel, MIN_ROW_HEIGHT, showBg);
        SettingsTooltips.attachBelow(row, option.description(), TOOLTIP_WIDTH, true);

        switch (option.type()) {
            case BOOLEAN -> {
                final boolean value = draft.getBoolean(option);
                final Button toggle = UIElementFactory.createToggleButton(
                        booleanLabel(value), BUTTON_FONT, ToggleButton.Size.SMALL, this);
                toggle.setChecked(value);
                registerButtonControl(row, option, toggle, TOGGLE_WIDTH);
            }
            case ENUM -> {
                final Button button = UIElementFactory.createTextButton(
                        formatEnumValue(option, draft.getString(option)), BUTTON_FONT, this);
                registerButtonControl(row, option, button, ENUM_BUTTON_WIDTH);
            }
            case STRING -> {
                if (option == SsoConfigSchema.PROFILER_TRACE_METHOD) {
                    traceMethodField = new TextFieldImpl(draft.getString(option), Fonts.DEFAULT_SMALL, this);
                    traceMethodField.setUndoOnEscape(false);
                    traceMethodField.setHint("example.Engine.update(F)V");
                    row.add(traceMethodField).setSize(STRING_BUTTON_WIDTH, CONTROL_HEIGHT).inRMid(RIGHT_MARGIN);
                }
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

    private void registerButtonControl(final OptionRow row,
                                       final ConfigOption option,
                                       final Button button,
                                       final float width) {
        row.add(button).setSize(width, CONTROL_HEIGHT).inRMid(RIGHT_MARGIN);
        final OptionControl control = OptionControl.forButton(option, button);
        controls.add(control);
        buttonToControl.put(button, control);
    }

    private static LabelImpl createSingleLineLabel(final String text,
                                                   final String font,
                                                   final Color color,
                                                   final float width,
                                                   final float height) {
        final LabelImpl label = new LabelImpl(text, font);
        label.setColor(color);
        label.setAlignment(Alignment.LMID);
        label.setSize(width, height);
        label.getRenderer().setBorderEnabled(true);
        return label;
    }

    private LabelImpl createTitleLabel(final ConfigOption option, final float textWidth) {
        final boolean restartRequired = option.effect() == ConfigEffect.RESTART_REQUIRED;
        final String text = restartRequired ? option.title() + "  [需重启]" : option.title();
        final LabelImpl label = createSingleLineLabel(
                text, Fonts.DEFAULT_SMALL, UISettingsColors.standardTextColor, textWidth, 22.0f);
        // setSize 会触发 sizeChanged -> setText 清空高亮区间，因此必须在最终定尺后设置高亮。
        if (restartRequired) {
            label.setHighlight(new String[] {"[需重启]"});
            label.setHighlightColors(new Color[] {UISettingsColors.yellowTextColor});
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
     * 先按目标宽度执行换行测量，再附加 2px 余量，
     * 防止 {@code BitmapFontRenderer.drawTextWrapped} 因浮点舍入裁掉最后一行。
     */
    private static float measureWrappedLabelHeight(final LabelImpl label, final float width, final float minHeight) {
        label.autoSizeToWidth(width);
        final float measured = label.getHeight();
        final float base = measured > 0.0f ? measured : label.getLineHeight();
        return Math.max(minHeight, (float) Math.ceil(base) + 2.0f);
    }

    @Override
    public void sizeChanged(final float width, final float height) {
        super.sizeChanged(width, height);
        final PositionImpl pos = getPosition();
        if (scrollPanel != null) {
            scrollPanel.setSize(pos.getWidth(), pos.getHeight());
            scrollPanel.setContentSize(pos.getWidth(), contentHeight);
        }
    }

    @Override
    protected void advanceImpl(final float amount) {
        super.advanceImpl(amount);
        for (final OptionControl control : sliderControls) {
            if (control.slider == null || control.valueLabel == null) {
                continue;
            }
            final int snapped = fromSliderProgress(control.option, control.slider.getProgress());
            if (snapped != draft.getInt(control.option)) {
                draft = draft.with(control.option, snapped);
                control.valueLabel.setText(formatIntValue(control.option, snapped));
                if (control.option.advanced()) {
                    refreshAdvancedSummary();
                }
            }
        }
        if (traceMethodField != null) {
            final String method = traceMethodField.getText().trim();
            if (!draft.getString(SsoConfigSchema.PROFILER_TRACE_METHOD).equals(method)) {
                draft = draft.with(SsoConfigSchema.PROFILER_TRACE_METHOD, method);
                refreshAdvancedSummary();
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
    public void actionPerformed(final @Nullable Object event, final @Nullable Object source) {
        if (!(source instanceof Button button)) {
            return;
        }
        if (button == openFontSettingsButton && openFontTabCallback != null) {
            openFontTabCallback.run();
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
                    : SsoProfiler.startManual(ProfilerSettings.fromConfig(draft));
            showMessage(result.message());
            profilerRefreshAccumulator = 0.0f;
            refreshProfilerControlRow();
            return;
        }
        if (button == profilerOpenDirButton) {
            openProfilerOutputDirectory();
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
                final List<String> candidates = option == SsoConfigSchema.PROFILER_EVENT
                        ? option.enumValues().stream()
                                .filter(value -> ProfileEvent.fromConfigValue(value).supportedOn(AsyncProfilerLoader.PLATFORM))
                                .toList()
                        : option.enumValues();
                final int index = candidates.indexOf(draft.getString(option));
                final String next = candidates.get((index + 1) % candidates.size());
                draft = draft.with(option, next);
                button.setText(formatEnumValue(option, next));
                if (option.advanced()) {
                    refreshAdvancedSummary();
                }
            }
            case STRING, INT -> {
                // 文本与整数选项分别由输入框和滑条在 advanceImpl 中同步。
            }
        }
    }

    @Override
    public boolean changesPending() {
        return hasNonFontConfigChanges() || !disabledSsoModsDraft.equals(disabledSsoModsBaseline);
    }

    public boolean hasNonFontConfigChanges() {
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            if (!SsoConfigSchema.isDedicatedFontOption(option)
                    && !Objects.equals(draft.getValue(option), baseline.getValue(option))) {
                return true;
            }
        }
        return false;
    }

    public boolean hasPendingSsoModChanges() {
        return !disabledSsoModsDraft.equals(disabledSsoModsBaseline);
    }

    public SsoConfigData mergeDraftInto(final SsoConfigData base) {
        return mergeNonFontOptions(base, draft);
    }

    public void syncSavedBaseline() {
        baseline = SsoConfig.current();
        draft = baseline;
        syncControlsFromDraft();
    }

    public @Nullable String commitSsoModChanges(final boolean isReset) {
        if (!hasPendingSsoModChanges()) {
            return null;
        }
        final SsoModCatalogQuery query = ServiceRegistry.getOrNull(SsoModCatalogQuery.class);
        if (query == null) {
            return null;
        }
        try {
            SsoModDisabledStore.write(query.disabledModsFile(), disabledSsoModsDraft);
            disabledSsoModsBaseline = Set.copyOf(disabledSsoModsDraft);
            syncControlsFromDraft();
            return null;
        } catch (final IOException e) {
            LOGGER.error("[SSOptimizer] " + (isReset ? "重置" : "保存") + " SSO 扩展模组开关失败: "
                    + query.disabledModsFile(), e);
            if (isReset) {
                syncControlsFromDraft();
            }
            return (isReset ? "主配置已重置，但 SSO 扩展模组开关重置失败: " : "SSO 扩展模组开关保存失败: ") + e.getMessage();
        }
    }

    private static SsoConfigData mergeNonFontOptions(final SsoConfigData base, final SsoConfigData source) {
        SsoConfigData merged = base;
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            if (!SsoConfigSchema.isDedicatedFontOption(option)) {
                merged = merged.with(option, source.getValue(option));
            }
        }
        return merged;
    }

    @Override
    public void commitChanges() {
        if (commitCoordinator != null) {
            commitCoordinator.run();
            return;
        }
        if (!changesPending()) {
            return;
        }
        persistDraftChanges(false);
    }

    @Override
    public void rollbackChanges() {
        draft = baseline;
        disabledSsoModsDraft = new LinkedHashSet<>(disabledSsoModsBaseline);
        syncControlsFromDraft();
    }

    /**
     * 将所有选项草稿重置为默认值并刷新界面控件。
     */
    public void resetDefaultsToDraft() {
        draft = SsoConfig.defaults();
        disabledSsoModsDraft.clear();
        syncControlsFromDraft();
    }

    /**
     * 响应原版「确认重置全部默认设置」：重置全部选项为默认值并立即保存。
     */
    public void resetDefaultsAndSave() {
        resetDefaultsToDraft();
        if (commitCoordinator != null) {
            commitCoordinator.run();
            return;
        }
        persistDraftChanges(true);
    }

    private void persistDraftChanges(final boolean isReset) {
        final boolean configChanged = isReset || hasNonFontConfigChanges();
        final boolean ssoModsChanged = hasPendingSsoModChanges();
        boolean restartRequired = ssoModsChanged;
        boolean anyApplied = false;

        if (configChanged) {
            final SsoConfigData merged = mergeNonFontOptions(SsoConfig.current(), draft);
            final SsoConfig.SaveResult result = SsoConfig.saveAndApply(merged);
            if (!result.success()) {
                LOGGER.warn("[SSOptimizer] " + (isReset ? "重置默认配置并保存" : "保存配置") + "失败: " + result.errorMessage());
                showMessage((isReset ? "SSOptimizer 默认设置保存失败: " : "SSOptimizer 设置保存失败: ") + result.errorMessage());
                return;
            }
            baseline = SsoConfig.current();
            draft = baseline;
            restartRequired = restartRequired || result.restartRequired();
            anyApplied = !result.changedOptions().isEmpty();
        }

        if (ssoModsChanged) {
            final String modError = commitSsoModChanges(isReset);
            if (modError != null) {
                showMessage(modError);
                return;
            }
            anyApplied = true;
        }

        syncControlsFromDraft();
        if (isReset) {
            showMessage(restartRequired
                    ? "SSOptimizer 设置已重置为默认值，部分选项将在重启游戏后生效"
                    : "SSOptimizer 设置已重置为默认值");
        } else if (restartRequired) {
            showMessage("SSOptimizer 设置已保存，部分选项将在重启游戏后生效");
        } else if (anyApplied) {
            showMessage("SSOptimizer 设置已保存并即时生效");
        }
    }

    private void syncControlsFromDraft() {
        if (traceMethodField != null) {
            traceMethodField.setText(draft.getString(SsoConfigSchema.PROFILER_TRACE_METHOD));
        }
        for (final OptionControl control : controls) {
            final ConfigOption option = control.option;
            switch (option.type()) {
                case BOOLEAN -> {
                    if (control.button != null) {
                        final boolean value = draft.getBoolean(option);
                        control.button.setChecked(value);
                        updateToggleButtonText(control.button, booleanLabel(value));
                    }
                }
                case ENUM -> {
                    if (control.button != null) {
                        control.button.setText(formatEnumValue(option, draft.getString(option)));
                    }
                }
                case STRING -> {
                    // 字符串项由独立输入框同步。
                }
                case INT -> {
                    if (control.slider != null && control.valueLabel != null) {
                        final int value = draft.getInt(option);
                        control.slider.setProgress(toSliderProgress(option, value));
                        control.slider.forceSync();
                        control.valueLabel.setText(formatIntValue(option, value));
                    }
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

    private UIComponent appendSsoModsSection(final ScrollPanelImpl scroll, final UIComponent anchor) {
        final SsoModCatalogQuery query = ServiceRegistry.getOrNull(SsoModCatalogQuery.class);
        if (query == null) {
            return anchor;
        }
        UIComponent previous = appendBelow(scroll, anchor, createCategoryLabel("SSO 扩展模组"), CATEGORY_TOP_GAP);
        final List<SsoModRecord> records = query.records();
        if (records.isEmpty()) {
            return appendBelow(scroll, previous, createSsoModEmptyRow(query.modsDirectory()), ROW_GAP);
        }
        boolean shaded = false;
        final Set<String> seenToggleIds = new LinkedHashSet<>();
        for (final SsoModRecord record : records) {
            shaded = !shaded;
            final boolean toggleable = record.state() != SsoModState.INVALID_MANIFEST
                    && seenToggleIds.add(record.metadata().id());
            previous = appendBelow(scroll, previous, createSsoModRow(record, shaded, toggleable), ROW_GAP);
        }
        return previous;
    }

    private OptionRow createSsoModEmptyRow(final Path modsDirectory) {
        final float textWidth = ROW_WIDTH - LEFT_MARGIN - RIGHT_MARGIN;
        final LabelImpl titleLabel = createWrappedLabel(
                "未检测到 SSO 扩展模组", Fonts.DEFAULT_SMALL, UISettingsColors.standardTextColor, textWidth, 20.0f, false);
        final LabelImpl descLabel = createWrappedLabel(
                "存放目录: " + modsDirectory + "  |  将 SSO 模组 JAR 放入该目录后重启游戏即可自动解析",
                Fonts.DEFAULT_SMALL, UISettingsColors.textGrayColor, textWidth, 16.0f, true);
        return createTwoLineRow(titleLabel, descLabel, MIN_ROW_HEIGHT, true);
    }

    private OptionRow createSsoModRow(final SsoModRecord record, final boolean showBg, final boolean toggleable) {
        final float textWidth = toggleable
                ? ROW_WIDTH - LEFT_MARGIN - RIGHT_MARGIN - TOGGLE_WIDTH - TEXT_CONTROL_GAP
                : ROW_WIDTH - LEFT_MARGIN - RIGHT_MARGIN;

        final String versionPart = record.metadata().version().isBlank() ? "" : " v" + record.metadata().version();
        final String heading = record.metadata().name() + versionPart + "  [" + formatSsoModState(record.state()) + "]  [需重启]";
        final LabelImpl titleLabel = createSingleLineLabel(
                heading,
                Fonts.DEFAULT_SMALL,
                record.isActive() ? UISettingsColors.standardTextColor : UISettingsColors.yellowTextColor,
                textWidth, 22.0f);

        final StringBuilder detail = new StringBuilder();
        if (!record.metadata().description().isBlank()) {
            detail.append(record.metadata().description());
        }
        if (!record.detail().isBlank() && !record.isActive()) {
            if (!detail.isEmpty()) {
                detail.append("\n");
            }
            detail.append(record.detail());
        }
        if (detail.isEmpty()) {
            detail.append("ID: ").append(record.metadata().id());
        }
        final OptionRow row = createSingleLineRow(titleLabel, MIN_ROW_HEIGHT, showBg);
        SettingsTooltips.attachBelow(row, detail.toString(), TOOLTIP_WIDTH, true);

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

    private void openProfilerOutputDirectory() {
        final Path outputDir = SsoProfiler.resolveOutputDirectory();
        try {
            Files.createDirectories(outputDir);
            final List<String> command = buildOpenDirectoryCommand(outputDir);
            final Process process = new ProcessBuilder(command)
                    .redirectInput(ProcessBuilder.Redirect.PIPE)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            try (OutputStream stdin = process.getOutputStream()) {
                // 立即关闭父进程侧 stdin 写端，避免外部文件管理器等待输入或延迟释放句柄。
            }
            showMessage("已打开性能分析目录: " + outputDir);
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 打开性能分析目录失败: " + outputDir, e);
            showMessage("无法打开性能分析目录 (" + outputDir + "): " + e.getMessage());
        }
    }

    static List<String> buildOpenDirectoryCommand(final Path directory) {
        final String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        final String pathText = directory.toAbsolutePath().normalize().toString();
        if (osName.contains("win")) {
            return List.of("explorer.exe", pathText);
        }
        if (osName.contains("mac")) {
            return List.of("open", pathText);
        }
        return List.of("xdg-open", pathText);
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
        final int snapped = min + Math.round((rawProgress - min) / step) * step;
        return Math.max(min, Math.min(max, snapped));
    }

    static String formatIntValue(final ConfigOption option, final int value) {
        return switch (option.key()) {
            case "render.contrailMaxPoints" -> value + " 点";
            case "campaign.marketAdvanceInterval" -> value <= 1 ? "每帧" : "每 " + value + " 帧";
            case "runtime.workerThreads", "loading.texCompressThreads" -> value <= 0 ? "自动" : value + " 线程";
            case "save.progressFps" -> value <= 0 ? "自动" : value + " FPS";
            case "loading.specPrefetchMb" -> value <= 0 ? "关闭" : value + " MB";
            case "profiler.intervalMs", "profiler.wallIntervalMs" -> value + " ms";
            case "profiler.cpuIntervalUs" -> value + " µs";
            case "profiler.allocationIntervalKb" -> value + " KiB";
            case "profiler.hardwarePeriod" -> value / 10000 + " 万";
            case "diagnostics.freezeThresholdSeconds" -> value + " 秒";
            default -> Integer.toString(value);
        };
    }

    private static String formatEnumValue(final ConfigOption option, final String value) {
        if (option == SsoConfigSchema.PROFILER_EVENT) {
            return ProfileEvent.fromConfigValue(value).displayName();
        }
        if (option == SsoConfigSchema.PROFILER_COMPRESSION) {
            return ProfilerSettings.Compression.fromConfigValue(value).displayName();
        }
        return value;
    }

    static String formatElapsedDuration(final long elapsedMillis) {
        final long totalSeconds = Math.max(0L, elapsedMillis / 1_000L);
        final long hours = totalSeconds / 3_600L;
        final long minutes = (totalSeconds % 3_600L) / 60L;
        final long seconds = totalSeconds % 60L;
        return hours > 0L
                ? String.format("%02d:%02d:%02d", hours, minutes, seconds)
                : String.format("%02d:%02d", minutes, seconds);
    }

    private static String formatIdleDetail(final ProfilerRecorder.Snapshot snapshot) {
        final ProfilerRecorder.LastExport lastExport = snapshot.lastExport();
        if (lastExport == null) {
            return "输出目录: " + formatDirectoryPath(snapshot.outputDirectory());
        }
        final Path pendingArchive = lastExport.pendingArchive();
        if (pendingArchive != null) {
            return "正在后台压缩并校验 " + formatSingleFileName(pendingArchive);
        }
        final Path exportedFile = lastExport.exportedFile();
        if (lastExport.isSuccess() && exportedFile != null) {
            return "最近导出: " + formatSingleFileName(exportedFile)
                    + " (录制时长 " + formatElapsedDuration(lastExport.durationMillis()) + ")";
        }
        final String errorMessage = lastExport.errorMessage();
        return errorMessage != null ? errorMessage : "";
    }

    private static String formatDirectoryPath(final Path path) {
        final String text = path.toString();
        final int maxChars = 64;
        if (text.length() <= maxChars) {
            return text;
        }
        final int keepHead = 24;
        final int keepTail = maxChars - keepHead - 3;
        return text.substring(0, keepHead) + "..." + text.substring(text.length() - keepTail);
    }

    private static String formatBackendTag(final @Nullable String backendName) {
        return backendName != null && !backendName.isBlank() ? " (" + backendName + ")" : "";
    }

    private static String formatSingleFileName(final Path path) {
        final Path fileName = path.getFileName();
        return fileName != null ? fileName.toString() : path.toString();
    }

    private record OptionControl(
            ConfigOption option,
            @Nullable Button button,
            @Nullable ProgressBar slider,
            @Nullable LabelImpl valueLabel
    ) {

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

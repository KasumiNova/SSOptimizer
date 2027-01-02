package github.kasuminova.ssoptimizer.common.ui.settings;

import com.fs.starfarer.UISettingsColors;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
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
import com.fs.starfarer.ui.ScrollPanelImpl;
import com.fs.starfarer.ui.TextFieldImpl;
import com.fs.starfarer.ui.TitledPanel;
import com.fs.starfarer.ui.UIComponent;
import com.fs.starfarer.ui.UIComponentBase;
import com.fs.starfarer.ui.UIElementFactory;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.config.ConfigEffect;
import github.kasuminova.ssoptimizer.common.config.ConfigOption;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.runtime.EffectiveScreenScale;
import github.kasuminova.ssoptimizer.common.runtime.FontChainCodec;
import github.kasuminova.ssoptimizer.common.runtime.FontChoice;
import github.kasuminova.ssoptimizer.common.runtime.FontLibrary;
import github.kasuminova.ssoptimizer.common.runtime.FontRole;
import github.kasuminova.ssoptimizer.common.runtime.FontRoleOverrides;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.awt.Color;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 独立字体设置与实时预览标签页，全部复用原版 Starsector UI 控件与 {@link UISettingsColors} 配色。
 * 仅在游戏 UI 主线程创建与交互，未保存的草稿可实时预览并在取消或关闭窗口时自动还原。
 */
public final class FontSettingsPanel extends Panel implements SettingsTab, ActionListener {

    private static final Logger LOGGER = Logger.getLogger(FontSettingsPanel.class);

    private static final float PANEL_PADDING      = 8.0f;
    private static final float COLUMN_GAP         = 10.0f;
    private static final float ROLE_BAR_HEIGHT    = 58.0f;
    private static final float ROLE_BUTTON_HEIGHT = 24.0f;
    private static final float ROLE_BUTTON_GAP    = 6.0f;
    private static final float LEFT_COLUMN_RATIO  = 0.53f;

    private static final float ROW_GAP           = 4.0f;
    private static final float CHAIN_ROW_HEIGHT  = 44.0f;
    private static final float OPTION_ROW_HEIGHT = 32.0f;
    private static final float SLIDER_WIDTH      = 148.0f;
    private static final float SLIDER_HEIGHT     = 18.0f;

    private static final float OVERRIDE_SLIDER_WIDTH    = 120.0f;
    private static final float OVERRIDE_RESET_WIDTH     = 46.0f;
    private static final float SLIDER_VALUE_WIDTH       = 92.0f;
    private static final float PREVIEW_DEBOUNCE_SECONDS = 0.06f;

    private static final String DEFAULT_PREVIEW_TEXT = "星际远征 Starsector 0.98 | 巡洋舰 12,480 HP / DPS 850 (αβγ)";
    private static final String ARIAL_BOLD_12_PATH   = "graphics/fonts/arial12bold.fnt";
    private static final String SMALL_FONTS_8_PATH   = "graphics/fonts/small_fonts8.fnt";

    private static final List<ConfigOption> GLOBAL_ONLY_OPTIONS = List.of(
            SsoConfigSchema.FONT_RASTERIZER);

    private record PreviewSampleSpec(
            FontRole role,
            String title,
            String fontPath,
            float nominalSize,
            @Nullable String customSample
    ) {
    }

    private static final List<PreviewSampleSpec> PREVIEW_SPECS = List.of(
            new PreviewSampleSpec(FontRole.TITLE_BOLD, "标题粗体 (Orbitron 24B)", Fonts.ORBITRON_24AABOLD, 24.0f, null),
            new PreviewSampleSpec(FontRole.TITLE_REGULAR, "标题与按钮常规 (Orbitron 20)", Fonts.ORBITRON_20AA, 20.0f, null),
            new PreviewSampleSpec(FontRole.BODY_EMPHASIS, "正文大号与粗体 (Insignia 21)", Fonts.INSIGNIA_LARGE, 21.0f, null),
            new PreviewSampleSpec(FontRole.BODY_EMPHASIS, "图鉴与说明正文 (Insignia 21 -> 18pt)", Fonts.INSIGNIA_LARGE, 18.0f, null),
            new PreviewSampleSpec(FontRole.BODY_REGULAR, "正文常规 (Insignia 15)", Fonts.DEFAULT_SMALL, 15.0f, null),
            new PreviewSampleSpec(FontRole.COMBAT_FLOATING, "战斗伤害飘字 (Orbitron 20B)", Fonts.DAMAGE_FLOATIES_FONT, 20.0f, "-4,280 护盾击穿  CRITICAL"),
            new PreviewSampleSpec(FontRole.TACTICAL_MONO, "战术小字与 HUD (Victor 10)", Fonts.VICTOR_10, 10.0f, "FLUX 68% | CR 85% | SPD 120 | 辐射告警"),
            new PreviewSampleSpec(FontRole.AUX_SMALL, "原版辅助小字 (Arial 12B)", ARIAL_BOLD_12_PATH, 12.0f, null),
            new PreviewSampleSpec(FontRole.AUX_SMALL, "极小辅助标注 (SmallFonts 8)", SMALL_FONTS_8_PATH, 8.0f, "SYS OK 0x4F2A  辅助标注 1024"));

    private final @Nullable SettingsDialog settingsDialog;
    private final @Nullable Runnable       commitCoordinator;

    private final Map<FontRole, Button>      roleButtons          = new EnumMap<>(FontRole.class);
    private final Map<Button, FontRole>      buttonToRole         = new IdentityHashMap<>();
    private final Map<Button, ChainAction>   chainButtonActions   = new IdentityHashMap<>();
    private final Map<Button, EnumBinding>   enumButtons          = new IdentityHashMap<>();
    private final Map<Button, SliderBinding> overrideResetButtons = new IdentityHashMap<>();
    private final List<SliderBinding>        sliderBindings       = new ArrayList<>();

    private SsoConfigData baseline;
    private SsoConfigData draft;
    private FontRole      selectedRole = FontRole.GLOBAL_DEFAULT;

    private PreviewDisplayDialog.Selection previewSelection = new PreviewDisplayDialog.Selection(true, 1920, 1080, 1.0f);

    private String  previewText = DEFAULT_PREVIEW_TEXT;
    private boolean previewDirty;
    private float   previewDebounceTimer;

    private @Nullable TitledPanel     leftContainer;
    private @Nullable ScrollPanelImpl leftScroll;
    private @Nullable Button          addChainFontButton;
    private @Nullable Button          clearRoleChainButton;
    private @Nullable Button          clearRoleOverridesButton;

    private float leftContentHeight;

    private @Nullable TitledPanel     rightContainer;
    private @Nullable Button          previewDisplayButton;
    private @Nullable Button          resetPreviewDisplayButton;
    private @Nullable LabelImpl       presetInfoLabel;
    private @Nullable TextFieldImpl   previewTextField;
    private @Nullable ScrollPanelImpl previewScroll;

    private float previewScrollTopY;
    private float previewScrollWidth;
    private float previewScrollHeight;
    private float previewContentHeight;

    private float lastBuiltWidth  = -1.0f;
    private float lastBuiltHeight = -1.0f;

    public FontSettingsPanel(final @Nullable SettingsDialog settingsDialog) {
        this(settingsDialog, null);
    }

    public FontSettingsPanel(final @Nullable SettingsDialog settingsDialog, final @Nullable Runnable commitCoordinator) {
        this.settingsDialog = settingsDialog;
        this.commitCoordinator = commitCoordinator;
        this.baseline = SsoConfig.current();
        this.draft = this.baseline;
    }

    @Override
    public void sizeChanged(final float width, final float height) {
        super.sizeChanged(width, height);
        if (width <= 0.0f || height <= 0.0f) {
            return;
        }
        if (Math.abs(width - lastBuiltWidth) >= 1.0f || Math.abs(height - lastBuiltHeight) >= 1.0f) {
            lastBuiltWidth = width;
            lastBuiltHeight = height;
            rebuildAll(false);
        }
    }

    private void rebuildAll(final boolean preserveLeftScroll) {
        final float savedLeftOffset = (preserveLeftScroll && leftScroll != null) ? leftScroll.getYOffset() : 0.0f;
        final float savedPreviewOffset = previewScroll != null ? previewScroll.getYOffset() : 0.0f;
        if (previewTextField != null && previewTextField.getText() != null) {
            previewText = previewTextField.getText();
        }

        clearChildren();
        roleButtons.clear();
        buttonToRole.clear();
        chainButtonActions.clear();
        enumButtons.clear();
        overrideResetButtons.clear();
        sliderBindings.clear();
        addChainFontButton = null;
        clearRoleChainButton = null;
        clearRoleOverridesButton = null;

        final float totalWidth = Math.max(640.0f, getPosition().getWidth());
        final float totalHeight = Math.max(420.0f, getPosition().getHeight());
        final float usableWidth = totalWidth - PANEL_PADDING * 2.0f;

        final float columnsTop = PANEL_PADDING + ROLE_BAR_HEIGHT + 6.0f;
        final float columnsHeight = Math.max(260.0f, totalHeight - columnsTop - PANEL_PADDING);
        final float leftWidth = (float) Math.floor((usableWidth - COLUMN_GAP) * LEFT_COLUMN_RATIO);
        final float rightWidth = usableWidth - COLUMN_GAP - leftWidth;

        buildLeftConfigPanel(leftWidth, columnsHeight, columnsTop, savedLeftOffset);
        buildRightPreviewPanel(rightWidth, columnsHeight, PANEL_PADDING + leftWidth + COLUMN_GAP, columnsTop, savedPreviewOffset);
        buildRoleSelectorBar(usableWidth);
        pack();
    }

    private void buildRoleSelectorBar(final float usableWidth) {
        final FontRole[] roles = FontRole.values();
        final int perRow = 4;
        final float buttonWidth = (usableWidth - ROLE_BUTTON_GAP * (perRow - 1)) / perRow;
        for (int i = 0; i < roles.length; i++) {
            final FontRole role = roles[i];
            final int row = i / perRow;
            final int col = i % perRow;
            final boolean customized = isRoleCustomized(role);
            final String label = customized ? role.displayName() + " *" : role.displayName();
            final Button button = UIElementFactory.createTextButton(label, Fonts.ORBITRON_12, this);
            attachBelowTooltip(button, role.description(), false);
            if (role == selectedRole) {
                button.highlight();
            } else {
                button.unhighlight();
            }
            final float x = PANEL_PADDING + col * (buttonWidth + ROLE_BUTTON_GAP);
            final float y = PANEL_PADDING + row * (ROLE_BUTTON_HEIGHT + ROLE_BUTTON_GAP);
            add(button).setSize(buttonWidth, ROLE_BUTTON_HEIGHT).inTL(x, y);
            roleButtons.put(role, button);
            buttonToRole.put(button, role);
        }
    }

    private void buildLeftConfigPanel(final float width,
                                      final float height,
                                      final float topY,
                                      final float preservedScrollOffset) {
        final TitledPanel container = new TitledPanel("字体链与参数微调: " + selectedRole.displayName(), Fonts.DEFAULT_SMALL);
        container.setTitleHeight(22.0f);
        container.setWithBorder(true);
        container.setBgAlpha(0.35f);
        container.setSize(width, height);
        add(container).inTL(PANEL_PADDING, topY);
        leftContainer = container;

        final float innerWidth = width - 10.0f;
        final float innerHeight = Math.max(120.0f, height - container.getTitleHeight() - 8.0f);
        final float rowWidth = innerWidth - 16.0f;

        final ScrollPanelImpl scroll = new ScrollPanelImpl();
        scroll.setShowScrollbars(true);
        scroll.setUseMWheel(true);
        leftScroll = scroll;
        leftContentHeight = 4.0f;

        UIComponent previous = null;

        if (!SsoConfig.getBoolean(SsoConfigSchema.FONT_TTF_ENABLE)) {
            final LabelImpl warnLabel = createWrappedLabel(
                    "当前未启用「TrueType 动态字体渲染」（需在 SSOptimizer 标签页开启并重启后生效）。",
                    Fonts.DEFAULT_SMALL, UISettingsColors.yellowTextColor, rowWidth, 20.0f);
            scroll.add(warnLabel).inTL(2.0f, 4.0f);
            leftContentHeight += warnLabel.getHeight() + ROW_GAP;
            previous = warnLabel;
        }

        previous = appendToLeftScroll(scroll, previous, createSectionHeader("首选与备选字体链", rowWidth), 4.0f);

        final List<String> chain = FontChainCodec.decode(draft.getString(SsoConfigSchema.fontChainOption(selectedRole)));
        if (chain.isEmpty()) {
            final String inheritHint = selectedRole == FontRole.GLOBAL_DEFAULT
                    ? "当前使用 SSOptimizer 内置默认字体链；点击「添加字体」即可指定全局首选与备选字体。"
                    : "当前继承「全局默认」字体链；点击「添加字体」即可为本角色单独配置首选与备选字体。";
            final LabelImpl emptyHint = createWrappedLabel(
                    inheritHint, Fonts.DEFAULT_SMALL, UISettingsColors.textGrayColor, rowWidth, 24.0f);
            previous = appendToLeftScroll(scroll, previous, emptyHint, ROW_GAP);
        } else {
            final FontLibrary library = ServiceRegistry.getOrNull(FontLibrary.class);
            for (int i = 0; i < chain.size(); i++) {
                final String fontId = chain.get(i);
                final RowPanel chainRow = createChainSlotRow(rowWidth, i, chain.size(), fontId, library, (i & 1) == 0);
                previous = appendToLeftScroll(scroll, previous, chainRow, ROW_GAP);
            }
        }

        final Panel chainActionsRow = new Panel();
        chainActionsRow.setSize(rowWidth, 28.0f);
        final Button addBtn = UIElementFactory.createTextButton(
                chain.isEmpty() ? "+ 设置首选字体" : "+ 添加备选字体", Fonts.ORBITRON_12, this);
        addChainFontButton = addBtn;
        chainActionsRow.add(addBtn).setSize(144.0f, 24.0f).inLMid(2.0f);
        final Button clearChainBtn = UIElementFactory.createTextButton(
                selectedRole == FontRole.GLOBAL_DEFAULT ? "清空全局链" : "恢复继承默认", Fonts.ORBITRON_12, this);
        clearChainBtn.setEnabled(!chain.isEmpty());
        clearRoleChainButton = clearChainBtn;
        chainActionsRow.add(clearChainBtn).setSize(132.0f, 24.0f).rightOfMid(addBtn, 8.0f);
        previous = appendToLeftScroll(scroll, previous, chainActionsRow, 6.0f);

        if (selectedRole.concrete()) {
            previous = appendToLeftScroll(scroll, previous, createSectionHeader("当前角色基础参数", rowWidth), 10.0f);
            final ConfigOption scaleOpt = SsoConfigSchema.fontScaleOption(selectedRole);
            if (scaleOpt != null) {
                previous = appendToLeftScroll(scroll, previous, createSliderRow(scaleOpt, false, rowWidth, true), ROW_GAP);
            }
            final ConfigOption weightOpt = SsoConfigSchema.fontWeightOption(selectedRole);
            if (weightOpt != null) {
                previous = appendToLeftScroll(scroll, previous, createSliderRow(weightOpt, false, rowWidth, false), ROW_GAP);
            }

            final FontRoleOverrides roleOverrides = FontRoleOverrides.fromConfig(draft, selectedRole);
            final Panel overrideHeaderRow = new Panel();
            overrideHeaderRow.setSize(rowWidth, 24.0f);
            overrideHeaderRow.add(createSectionHeader("当前角色渲染与排版微调（默认沿用全局）", Math.max(180.0f, rowWidth - 114.0f)))
                    .inLMid(0.0f);
            final Button clearOverridesBtn = UIElementFactory.createTextButton("全部沿用全局", Fonts.ORBITRON_12, this);
            clearOverridesBtn.setEnabled(!roleOverrides.isEmpty());
            clearRoleOverridesButton = clearOverridesBtn;
            overrideHeaderRow.add(clearOverridesBtn).setSize(108.0f, 22.0f).inRMid(0.0f);
            previous = appendToLeftScroll(scroll, previous, overrideHeaderRow, 10.0f);

            boolean shaded = true;
            for (final ConfigOption option : FontRoleOverrides.OVERRIDABLE_OPTIONS) {
                final UIComponent row = switch (option.type()) {
                    case INT -> createSliderRow(option, true, rowWidth, shaded);
                    case ENUM -> createEnumRow(option, true, rowWidth, shaded);
                    default -> null;
                };
                if (row != null) {
                    previous = appendToLeftScroll(scroll, previous, row, ROW_GAP);
                    shaded = !shaded;
                }
            }
        } else {
            previous = appendToLeftScroll(scroll, previous, createSectionHeader("全局默认渲染与排版微调", rowWidth), 10.0f);
            boolean shaded = true;
            for (final ConfigOption option : FontRoleOverrides.OVERRIDABLE_OPTIONS) {
                final UIComponent row = switch (option.type()) {
                    case INT -> createSliderRow(option, false, rowWidth, shaded);
                    case ENUM -> createEnumRow(option, false, rowWidth, shaded);
                    default -> null;
                };
                if (row != null) {
                    previous = appendToLeftScroll(scroll, previous, row, ROW_GAP);
                    shaded = !shaded;
                }
            }
            for (final ConfigOption option : GLOBAL_ONLY_OPTIONS) {
                final UIComponent row = createEnumRow(option, false, rowWidth, shaded);
                previous = appendToLeftScroll(scroll, previous, row, ROW_GAP);
                shaded = !shaded;
            }
        }

        leftContentHeight += 10.0f;
        container.add(scroll).inTL(5.0f, container.getTitleHeight() + 4.0f);
        scroll.setSize(innerWidth, innerHeight);
        scroll.setContentSize(innerWidth, Math.max(innerHeight, leftContentHeight));
        if (preservedScrollOffset > 0.0f) {
            final float maxOffset = Math.max(0.0f, leftContentHeight - innerHeight);
            scroll.setYOffset(Math.min(preservedScrollOffset, maxOffset));
            scroll.clampOffset();
        }
    }

    private RowPanel createChainSlotRow(final float rowWidth,
                                        final int index,
                                        final int total,
                                        final String fontId,
                                        final @Nullable FontLibrary library,
                                        final boolean shaded) {
        final RowPanel row = new RowPanel(rowWidth, CHAIN_ROW_HEIGHT, shaded);
        final String slotName = index == 0 ? "首选" : "备选 " + index;
        final FontChoice choice = library != null ? library.resolveChoice(fontId) : null;
        final String display = choice != null
                ? choice.displayName()
                : (library != null ? library.resolveDisplayLabel(fontId, fontId) : fontId);

        final float controlsWidth = 216.0f;
        final float textWidth = Math.max(120.0f, rowWidth - controlsWidth - 18.0f);

        final LabelImpl titleLabel = createSingleLineLabel(
                "[" + slotName + "] " + truncate(display, 34),
                Fonts.DEFAULT_SMALL,
                index == 0 ? UISettingsColors.yellowTextColor : UISettingsColors.standardTextColor,
                textWidth, 19.0f);
        row.add(titleLabel).inTL(8.0f, 4.0f);

        final String detail = buildChoiceDetail(fontId, choice);
        final LabelImpl detailLabel = createSingleLineLabel(
                truncate(detail, 46), Fonts.DEFAULT_SMALL, UISettingsColors.textGrayColor, textWidth, 16.0f);
        row.add(detailLabel).inTL(8.0f, 24.0f);

        final Button removeBtn = UIElementFactory.createTextButton("移除", Fonts.ORBITRON_12, this);
        row.add(removeBtn).setSize(48.0f, 22.0f).inRMid(6.0f);
        chainButtonActions.put(removeBtn, new ChainAction(ChainActionType.REMOVE, index));

        final Button downBtn = UIElementFactory.createTextButton("下移", Fonts.ORBITRON_12, this);
        downBtn.setEnabled(index < total - 1);
        row.add(downBtn).setSize(46.0f, 22.0f).leftOfMid(removeBtn, 4.0f);
        chainButtonActions.put(downBtn, new ChainAction(ChainActionType.MOVE_DOWN, index));

        final Button upBtn = UIElementFactory.createTextButton("上移", Fonts.ORBITRON_12, this);
        upBtn.setEnabled(index > 0);
        row.add(upBtn).setSize(46.0f, 22.0f).leftOfMid(downBtn, 4.0f);
        chainButtonActions.put(upBtn, new ChainAction(ChainActionType.MOVE_UP, index));

        final Button replaceBtn = UIElementFactory.createTextButton("更换", Fonts.ORBITRON_12, this);
        row.add(replaceBtn).setSize(48.0f, 22.0f).leftOfMid(upBtn, 4.0f);
        chainButtonActions.put(replaceBtn, new ChainAction(ChainActionType.REPLACE, index));

        return row;
    }

    private static String buildChoiceDetail(final String fontId, final @Nullable FontChoice choice) {
        if (choice == null) {
            return fontId;
        }
        final StringBuilder sb = new StringBuilder(64);
        sb.append(choice.fileName());
        if (choice.faceIndex() > 0) {
            sb.append(" #").append(choice.faceIndex());
        }
        if (choice.variableFont() && choice.minWeight() > 0 && choice.maxWeight() > choice.minWeight()) {
            sb.append("  [可变 ").append(choice.minWeight()).append('-').append(choice.maxWeight()).append(']');
        } else {
            sb.append("  [字重 ").append(choice.weightClass()).append(']');
        }
        return sb.toString();
    }

    private RowPanel createSliderRow(final ConfigOption option,
                                     final boolean roleOverrideMode,
                                     final float rowWidth,
                                     final boolean shaded) {
        final FontRoleOverrides roleOverrides = roleOverrideMode
                ? FontRoleOverrides.fromConfig(draft, selectedRole)
                : FontRoleOverrides.EMPTY;
        final boolean overridden = roleOverrideMode && roleOverrides.hasOverride(option);
        final int value = roleOverrideMode
                ? roleOverrides.resolveInt(option, draft)
                : draft.getInt(option);

        final float sliderWidth = roleOverrideMode ? OVERRIDE_SLIDER_WIDTH : SLIDER_WIDTH;
        final float resetExtra = roleOverrideMode ? (OVERRIDE_RESET_WIDTH + 6.0f) : 0.0f;
        final float controlsWidth = sliderWidth + SLIDER_VALUE_WIDTH + resetExtra + 16.0f;
        final float textWidth = Math.max(110.0f, rowWidth - controlsWidth - 14.0f);

        final LabelImpl titleLabel = createSingleLineLabel(
                option.title(), Fonts.DEFAULT_SMALL, UISettingsColors.standardTextColor, textWidth, 22.0f);

        final RowPanel row = new RowPanel(rowWidth, OPTION_ROW_HEIGHT, shaded);
        attachBelowTooltip(row, option.description(), true);
        row.add(titleLabel).inLMid(8.0f);

        Button resetBtn = null;
        final LabelImpl valueLabel = new LabelImpl(
                formatSliderDisplayValue(option, value, roleOverrideMode, overridden), Fonts.DEFAULT_SMALL);
        valueLabel.setColor(roleOverrideMode && !overridden
                ? UISettingsColors.textGrayColor
                : UISettingsColors.buttonText);
        valueLabel.setAlignment(Alignment.RMID);
        valueLabel.setSize(SLIDER_VALUE_WIDTH, 22.0f);
        valueLabel.getRenderer().setBorderEnabled(true);

        if (roleOverrideMode) {
            resetBtn = UIElementFactory.createTextButton("沿用", Fonts.ORBITRON_12, this);
            resetBtn.setEnabled(overridden);
            row.add(resetBtn).setSize(OVERRIDE_RESET_WIDTH, 22.0f).inRMid(6.0f);
            row.add(valueLabel).leftOfMid(resetBtn, 6.0f);
        } else {
            row.add(valueLabel).inRMid(8.0f);
        }

        final float span = Math.max(1.0f, (float) (option.maxValue() - option.minValue()));
        final ProgressBar bar = new ProgressBar("", 0.0f, span);
        bar.setBarColor(UISettingsColors.progressBarStandardColor);
        bar.setRangeMin(0.0f);
        bar.setRangeMax(span);
        bar.setRoundBarValue(true);
        bar.setRoundingIncrement(option.step());
        bar.setShowNoText(true);
        bar.setUserAdjustable(true);
        bar.setShowAdjustableIndicator(true);
        bar.setProgress(toSliderProgress(option, value));
        bar.forceSync();
        row.add(bar).setSize(sliderWidth, SLIDER_HEIGHT).leftOfMid(valueLabel, 6.0f);

        final SliderBinding binding = new SliderBinding(option, roleOverrideMode, bar, valueLabel, resetBtn);
        sliderBindings.add(binding);
        if (resetBtn != null) {
            overrideResetButtons.put(resetBtn, binding);
        }
        return row;
    }

    private RowPanel createEnumRow(final ConfigOption option,
                                   final boolean roleOverrideMode,
                                   final float rowWidth,
                                   final boolean shaded) {
        final float buttonWidth = roleOverrideMode ? 142.0f : 118.0f;
        final float textWidth = Math.max(120.0f, rowWidth - buttonWidth - 24.0f);
        final boolean restartRequired = !roleOverrideMode && option.effect() == ConfigEffect.RESTART_REQUIRED;
        final String title = restartRequired ? option.title() + " [需重启]" : option.title();

        final LabelImpl titleLabel = createSingleLineLabel(
                title, Fonts.DEFAULT_SMALL, UISettingsColors.standardTextColor, textWidth, 22.0f);
        if (restartRequired) {
            titleLabel.setHighlight(new String[] {"[需重启]"});
            titleLabel.setHighlightColors(new Color[] {UISettingsColors.yellowTextColor});
        }

        final RowPanel row = new RowPanel(rowWidth, OPTION_ROW_HEIGHT, shaded);
        attachBelowTooltip(row, option.description(), true);
        row.add(titleLabel).inLMid(8.0f);

        final String buttonText;
        if (roleOverrideMode) {
            final FontRoleOverrides overrides = FontRoleOverrides.fromConfig(draft, selectedRole);
            final boolean overridden = overrides.hasOverride(option);
            final String resolved = overrides.resolveString(option, draft);
            buttonText = overridden ? formatEnumValue(option, resolved) : "沿用: " + formatEnumValue(option, resolved);
        } else {
            buttonText = formatEnumValue(option, draft.getString(option));
        }

        final Button button = UIElementFactory.createTextButton(buttonText, Fonts.ORBITRON_12, this);
        row.add(button).setSize(buttonWidth, 24.0f).inRMid(8.0f);
        enumButtons.put(button, new EnumBinding(option, roleOverrideMode));
        return row;
    }

    private void buildRightPreviewPanel(final float width,
                                        final float height,
                                        final float leftX,
                                        final float topY,
                                        final float preservedScrollOffset) {
        final TitledPanel container = new TitledPanel("实时效果与分辨率缩放预览", Fonts.DEFAULT_SMALL);
        container.setTitleHeight(22.0f);
        container.setWithBorder(true);
        container.setBgAlpha(0.35f);
        container.setSize(width, height);
        add(container).inTL(leftX, topY);
        rightContainer = container;

        final float innerWidth = width - 16.0f;
        float cursorY = container.getTitleHeight() + 6.0f;

        final float resetBtnWidth = 64.0f;
        final Button displayBtn = UIElementFactory.createTextButton(formatDisplayButtonLabel(), Fonts.ORBITRON_12, this);
        previewDisplayButton = displayBtn;
        container.add(displayBtn)
                .setSize(Math.max(180.0f, innerWidth - resetBtnWidth - 6.0f), 24.0f)
                .inTL(8.0f, cursorY);

        final Button resetBtn = UIElementFactory.createTextButton("重置", Fonts.ORBITRON_12, this);
        resetBtn.setEnabled(!previewSelection.followCurrentScreen());
        resetPreviewDisplayButton = resetBtn;
        container.add(resetBtn).setSize(resetBtnWidth, 24.0f).inTR(8.0f, cursorY);
        cursorY += 27.0f;

        final LabelImpl infoLabel = createSingleLineLabel(
                formatPresetMetrics(), Fonts.DEFAULT_SMALL, UISettingsColors.textGrayColor, innerWidth, 18.0f);
        presetInfoLabel = infoLabel;
        container.add(infoLabel).inTL(8.0f, cursorY);
        cursorY += 22.0f;

        final TextFieldImpl textField = new TextFieldImpl(previewText, Fonts.DEFAULT_SMALL, this);
        textField.setHint("输入自定义预览文本...");
        textField.setUndoOnEscape(false);
        previewTextField = textField;
        container.add(textField).setSize(innerWidth, 24.0f).inTL(8.0f, cursorY);
        cursorY += 30.0f;

        previewScrollTopY = cursorY;
        previewScrollWidth = width - 12.0f;
        previewScrollHeight = Math.max(120.0f, height - cursorY - 6.0f);
        previewScroll = null;

        rebuildPreviewContent(preservedScrollOffset);
    }

    private void rebuildPreviewContent(final float preservedScrollOffset) {
        final TitledPanel container = rightContainer;
        if (container == null || previewScrollWidth <= 20.0f || previewScrollHeight <= 20.0f) {
            return;
        }
        if (previewScroll != null) {
            container.remove(previewScroll);
        }

        final PreviewScaleInfo scaleInfo = computePreviewScaleInfo();
        if (previewDisplayButton != null) {
            previewDisplayButton.setText(formatDisplayButtonLabel());
        }
        if (resetPreviewDisplayButton != null) {
            resetPreviewDisplayButton.setEnabled(!previewSelection.followCurrentScreen());
        }
        if (presetInfoLabel != null) {
            presetInfoLabel.setText(formatPresetMetrics());
        }

        // 重建新的 ScrollPanelImpl 实例而非调用 clearChildren()，避免误删内部 ScrollViewport。
        final ScrollPanelImpl scroll = new ScrollPanelImpl();
        scroll.setShowScrollbars(true);
        scroll.setUseMWheel(true);
        previewScroll = scroll;

        final float sampleWidth = Math.max(120.0f, previewScrollWidth - 16.0f);
        final float textInnerWidth = Math.max(96.0f, sampleWidth - 14.0f);
        final float wrapWidth = Math.max(96.0f, textInnerWidth * scaleInfo.logicalWidthRatio());
        UIComponent previous = null;
        previewContentHeight = 4.0f;
        final String customText = previewText == null || previewText.isBlank() ? DEFAULT_PREVIEW_TEXT : previewText;

        final List<PreviewSampleSpec> orderedSpecs = orderedPreviewSpecs();
        for (int i = 0; i < orderedSpecs.size(); i++) {
            final PreviewSampleSpec spec = orderedSpecs.get(i);
            final boolean isSelected = selectedRole != FontRole.GLOBAL_DEFAULT && spec.role() == selectedRole;
            // 1:1 真实物理像素还原目标 UI 缩放：逻辑渲染字号 = nominalSize * (targetScale / currentScale)，
            // 使 FreeType 光栅化尺寸与显示器物理像素点对点对齐，避免低倍率位图被线性放大糊化。
            final float renderedSize = Math.max(6.0f, spec.nominalSize() * scaleInfo.pixelRenderRatio());
            final float targetRasterPx = spec.nominalSize() * scaleInfo.uiScale();

            final String headerText = String.format(
                    Locale.ROOT,
                    "%s%s  (%.0fpt | %.1fpx)",
                    isSelected ? "[当前] " : "",
                    spec.title(),
                    spec.nominalSize(),
                    targetRasterPx);
            final LabelImpl header = createSingleLineLabel(
                    headerText,
                    Fonts.DEFAULT_SMALL,
                    isSelected ? UISettingsColors.yellowTextColor : UISettingsColors.buttonText,
                    textInnerWidth, 18.0f);

            final String sampleText = spec.customSample() != null ? spec.customSample() : customText;
            final LabelImpl sample = new LabelImpl(sampleText, spec.fontPath());
            sample.setColor(UISettingsColors.standardTextColor);
            sample.setAlignment(Alignment.TL);
            sample.getRenderer().setBorderEnabled(true);
            sample.getRenderer().setFontSize(renderedSize);
            sample.autoSizeToWidth(wrapWidth);
            final float measuredHeight = Math.max(sample.getHeight(), sample.getRenderer().getTextHeight());
            final float sampleHeight = Math.max(renderedSize * 1.35f + 4.0f, (float) Math.ceil(measuredHeight) + 6.0f);
            sample.setSize(wrapWidth, sampleHeight);

            final float blockHeight = header.getHeight() + 4.0f + sampleHeight + 10.0f;
            final RowPanel block = new RowPanel(sampleWidth, blockHeight, (i & 1) == 0, isSelected);
            block.add(header).inTL(7.0f, 4.0f);
            block.add(sample).inTL(7.0f, 4.0f + header.getHeight() + 4.0f);

            if (previous == null) {
                scroll.add(block).inTL(2.0f, 4.0f);
                previewContentHeight += blockHeight;
            } else {
                scroll.add(block).belowLeft(previous, ROW_GAP);
                previewContentHeight += blockHeight + ROW_GAP;
            }
            previous = block;
        }

        previewContentHeight += 10.0f;
        container.add(scroll).inTL(6.0f, previewScrollTopY);
        scroll.setSize(previewScrollWidth, previewScrollHeight);
        scroll.setContentSize(previewScrollWidth, Math.max(previewScrollHeight, previewContentHeight));
        if (preservedScrollOffset > 0.0f) {
            final float maxOffset = Math.max(0.0f, previewContentHeight - previewScrollHeight);
            scroll.setYOffset(Math.min(preservedScrollOffset, maxOffset));
            scroll.clampOffset();
        }
        scroll.pack();
        container.pack();
    }

    private List<PreviewSampleSpec> orderedPreviewSpecs() {
        if (selectedRole == FontRole.GLOBAL_DEFAULT) {
            return PREVIEW_SPECS;
        }
        final List<PreviewSampleSpec> ordered = new ArrayList<>(PREVIEW_SPECS.size());
        for (final PreviewSampleSpec spec : PREVIEW_SPECS) {
            if (spec.role() == selectedRole) {
                ordered.add(spec);
            }
        }
        for (final PreviewSampleSpec spec : PREVIEW_SPECS) {
            if (spec.role() != selectedRole) {
                ordered.add(spec);
            }
        }
        return ordered;
    }

    private void attachBelowTooltip(final UIComponentBase target,
                                    final String description,
                                    final boolean playHoverSound) {
        final float tooltipWidth = leftContainer != null
                ? Math.max(280.0f, Math.min(440.0f, leftContainer.getPosition().getWidth() - 24.0f))
                : 420.0f;
        SettingsTooltips.attachBelow(target, description, tooltipWidth, playHoverSound);
    }

    private UIComponent appendToLeftScroll(final ScrollPanelImpl scroll,
                                           final @Nullable UIComponent previous,
                                           final UIComponent child,
                                           final float gap) {
        if (previous == null) {
            scroll.add(child).inTL(2.0f, gap);
            leftContentHeight += child.getHeight() + gap;
        } else {
            scroll.add(child).belowLeft(previous, gap);
            leftContentHeight += child.getHeight() + gap;
        }
        return child;
    }

    private static LabelImpl createSectionHeader(final String title, final float width) {
        final LabelImpl label = new LabelImpl(title, Fonts.ORBITRON_12);
        label.setColor(UISettingsColors.buttonText);
        label.setAlignment(Alignment.LMID);
        label.setSize(width, 22.0f);
        label.getRenderer().setBorderEnabled(true);
        return label;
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

    private static LabelImpl createWrappedLabel(final String text,
                                                final String font,
                                                final Color color,
                                                final float width,
                                                final float minHeight) {
        final LabelImpl label = new LabelImpl(text, font);
        label.setColor(color);
        label.setAlignment(Alignment.TL);
        label.getRenderer().setBorderEnabled(true);
        label.autoSizeToWidth(width);
        final float measured = label.getHeight();
        final float base = measured > 0.0f ? measured : label.getLineHeight();
        label.setSize(width, Math.max(minHeight, (float) Math.ceil(base) + 2.0f));
        return label;
    }

    @Override
    protected void advanceImpl(final float amount) {
        super.advanceImpl(amount);
        boolean sliderChanged = false;
        for (final SliderBinding binding : sliderBindings) {
            final float rawProgress = binding.slider().getProgress();
            final int snapped = fromSliderProgress(binding.option(), rawProgress);
            if (binding.roleOverrideMode() && selectedRole.concrete()) {
                final FontRoleOverrides currentOverrides = FontRoleOverrides.fromConfig(draft, selectedRole);
                final int currentVal = currentOverrides.resolveInt(binding.option(), draft);
                if (snapped != currentVal) {
                    final FontRoleOverrides updated = currentOverrides.withInt(binding.option(), snapped);
                    writeRoleOverrides(selectedRole, updated);
                    binding.valueLabel().setText(formatSliderDisplayValue(binding.option(), snapped, true, true));
                    binding.valueLabel().setColor(UISettingsColors.buttonText);
                    final Button resetButton = binding.resetButton();
                    if (resetButton != null) {
                        resetButton.setEnabled(true);
                    }
                    if (clearRoleOverridesButton != null) {
                        clearRoleOverridesButton.setEnabled(true);
                    }
                    refreshRoleButtonLabel(selectedRole);
                    final float alignedProgress = toSliderProgress(binding.option(), snapped);
                    if (Math.abs(rawProgress - alignedProgress) > 0.5f) {
                        binding.slider().setProgress(alignedProgress);
                    }
                    sliderChanged = true;
                }
            } else if (snapped != draft.getInt(binding.option())) {
                draft = draft.with(binding.option(), snapped);
                binding.valueLabel().setText(formatOptionIntValue(binding.option(), snapped));
                final float alignedProgress = toSliderProgress(binding.option(), snapped);
                if (Math.abs(rawProgress - alignedProgress) > 0.5f) {
                    binding.slider().setProgress(alignedProgress);
                }
                refreshRoleButtonLabel(selectedRole);
                sliderChanged = true;
            }
        }
        if (sliderChanged) {
            scheduleLivePreview();
        }
        if (previewTextField != null && previewTextField.getText() != null) {
            final String nextText = previewTextField.getText();
            if (!nextText.equals(previewText)) {
                previewText = nextText;
                if (previewScroll != null) {
                    rebuildPreviewContent(previewScroll.getYOffset());
                }
            }
        }
        if (previewDirty) {
            previewDebounceTimer -= Math.max(0.0f, amount);
            if (previewDebounceTimer <= 0.0f) {
                previewDirty = false;
                applyLivePreviewNow();
            }
        }
    }

    @Override
    public void actionPerformed(final @Nullable Object event, final @Nullable Object source) {
        if (!(source instanceof Button button)) {
            return;
        }
        final FontRole clickedRole = buttonToRole.get(button);
        if (clickedRole != null) {
            if (clickedRole != selectedRole) {
                selectedRole = clickedRole;
                rebuildAll(false);
            }
            return;
        }
        if (button == addChainFontButton) {
            openFontPickerForChain(-1);
            return;
        }
        if (button == clearRoleChainButton) {
            updateCurrentRoleChain(List.of());
            return;
        }
        if (button == clearRoleOverridesButton && selectedRole.concrete()) {
            writeRoleOverrides(selectedRole, FontRoleOverrides.EMPTY);
            applyLivePreviewNow();
            rebuildAll(true);
            return;
        }
        final SliderBinding resetBinding = overrideResetButtons.get(button);
        if (resetBinding != null && selectedRole.concrete()) {
            final FontRoleOverrides updated = FontRoleOverrides.fromConfig(draft, selectedRole)
                    .without(resetBinding.option());
            writeRoleOverrides(selectedRole, updated);
            final int globalVal = draft.getInt(resetBinding.option());
            resetBinding.slider().setProgress(toSliderProgress(resetBinding.option(), globalVal));
            resetBinding.slider().forceSync();
            resetBinding.valueLabel().setText(formatSliderDisplayValue(resetBinding.option(), globalVal, true, false));
            resetBinding.valueLabel().setColor(UISettingsColors.textGrayColor);
            button.setEnabled(false);
            if (clearRoleOverridesButton != null) {
                clearRoleOverridesButton.setEnabled(!updated.isEmpty());
            }
            refreshRoleButtonLabel(selectedRole);
            applyLivePreviewNow();
            return;
        }
        if (button == previewDisplayButton) {
            openPreviewDisplayDialog();
            return;
        }
        if (button == resetPreviewDisplayButton) {
            final CurrentDisplay current = readCurrentDisplay();
            previewSelection = PreviewDisplayDialog.Selection.currentScreen(
                    current.widthPx(), current.heightPx(), current.uiScale());
            rebuildPreviewContent(previewScroll != null ? previewScroll.getYOffset() : 0.0f);
            return;
        }
        final ChainAction chainAction = chainButtonActions.get(button);
        if (chainAction != null) {
            handleChainAction(chainAction);
            return;
        }
        final EnumBinding enumBinding = enumButtons.get(button);
        if (enumBinding != null) {
            handleEnumClick(button, enumBinding);
        }
    }

    private void handleEnumClick(final Button button, final EnumBinding binding) {
        final ConfigOption option = binding.option();
        final List<String> candidates = option.enumValues();
        if (binding.roleOverrideMode() && selectedRole.concrete()) {
            final FontRoleOverrides current = FontRoleOverrides.fromConfig(draft, selectedRole);
            final String inheritedValue = draft.getString(option);
            final FontRoleOverrides nextOverrides;
            if (!current.hasOverride(option)) {
                final int inheritedIndex = candidates.indexOf(inheritedValue);
                final String firstOverride = candidates.get((inheritedIndex + 1) % candidates.size());
                nextOverrides = current.withString(option, firstOverride);
            } else {
                final String currentValue = current.resolveString(option, draft);
                final int index = candidates.indexOf(currentValue);
                final String nextCandidate = candidates.get((index + 1) % candidates.size());
                if (nextCandidate.equals(inheritedValue)) {
                    nextOverrides = current.without(option);
                } else {
                    nextOverrides = current.withString(option, nextCandidate);
                }
            }
            writeRoleOverrides(selectedRole, nextOverrides);
            final boolean overridden = nextOverrides.hasOverride(option);
            final String resolved = nextOverrides.resolveString(option, draft);
            button.setText(overridden ? formatEnumValue(option, resolved) : "沿用: " + formatEnumValue(option, resolved));
            if (clearRoleOverridesButton != null) {
                clearRoleOverridesButton.setEnabled(!nextOverrides.isEmpty());
            }
            refreshRoleButtonLabel(selectedRole);
            applyLivePreviewNow();
            return;
        }
        final int index = candidates.indexOf(draft.getString(option));
        final String next = candidates.get((index + 1) % candidates.size());
        draft = draft.with(option, next);
        button.setText(formatEnumValue(option, next));
        applyLivePreviewNow();
    }

    private void writeRoleOverrides(final FontRole role, final FontRoleOverrides overrides) {
        final ConfigOption opt = SsoConfigSchema.fontOverridesOption(role);
        if (opt != null) {
            draft = draft.with(opt, overrides.encode());
        }
    }

    private boolean isRoleCustomized(final FontRole role) {
        if (!FontChainCodec.decode(draft.getString(SsoConfigSchema.fontChainOption(role))).isEmpty()) {
            return true;
        }
        if (!role.concrete()) {
            return false;
        }
        if (!FontRoleOverrides.fromConfig(draft, role).isEmpty()) {
            return true;
        }
        final ConfigOption scaleOpt = SsoConfigSchema.fontScaleOption(role);
        if (scaleOpt != null && draft.getInt(scaleOpt) != ((Integer) scaleOpt.defaultValue())) {
            return true;
        }
        final ConfigOption weightOpt = SsoConfigSchema.fontWeightOption(role);
        return weightOpt != null && draft.getInt(weightOpt) != 0;
    }

    private void refreshRoleButtonLabel(final FontRole role) {
        final Button btn = roleButtons.get(role);
        if (btn != null) {
            btn.setText(isRoleCustomized(role) ? role.displayName() + " *" : role.displayName());
        }
    }

    private void handleChainAction(final ChainAction action) {
        final ConfigOption chainOpt = SsoConfigSchema.fontChainOption(selectedRole);
        final List<String> current = new ArrayList<>(FontChainCodec.decode(draft.getString(chainOpt)));
        if (action.index() < 0 || action.index() >= current.size()) {
            return;
        }
        switch (action.type()) {
            case REPLACE -> openFontPickerForChain(action.index());
            case MOVE_UP -> {
                if (action.index() > 0) {
                    final String moved = current.remove(action.index());
                    current.add(action.index() - 1, moved);
                    updateCurrentRoleChain(current);
                }
            }
            case MOVE_DOWN -> {
                if (action.index() < current.size() - 1) {
                    final String moved = current.remove(action.index());
                    current.add(action.index() + 1, moved);
                    updateCurrentRoleChain(current);
                }
            }
            case REMOVE -> {
                current.remove(action.index());
                updateCurrentRoleChain(current);
            }
        }
    }

    private void openFontPickerForChain(final int replaceIndex) {
        if (settingsDialog == null) {
            return;
        }
        final Panel dialogParent = settingsDialog.getDialogParent();
        if (dialogParent == null) {
            return;
        }
        final ConfigOption chainOpt = SsoConfigSchema.fontChainOption(selectedRole);
        final List<String> current = new ArrayList<>(FontChainCodec.decode(draft.getString(chainOpt)));
        final String currentId = (replaceIndex >= 0 && replaceIndex < current.size())
                ? current.get(replaceIndex)
                : FontChoice.DEFAULT_ID;
        final String slotLabel = replaceIndex == 0 || (replaceIndex < 0 && current.isEmpty())
                ? "首选字体"
                : "备选字体";
        final FontLibrary library = ServiceRegistry.getOrNull(FontLibrary.class);
        final FontPickerDialog dialog = new FontPickerDialog(
                dialogParent,
                "选择 " + selectedRole.displayName() + " / " + slotLabel,
                currentId,
                "恢复默认 / 继承",
                selectedRole == FontRole.GLOBAL_DEFAULT || selectedRole == FontRole.BODY_REGULAR || selectedRole == FontRole.BODY_EMPHASIS,
                replaceIndex >= 0,
                library,
                selectedId -> {
                    final List<String> updated = new ArrayList<>(FontChainCodec.decode(draft.getString(chainOpt)));
                    if (FontChoice.DEFAULT_ID.equalsIgnoreCase(selectedId)) {
                        if (replaceIndex >= 0 && replaceIndex < updated.size()) {
                            updated.remove(replaceIndex);
                        }
                    } else if (replaceIndex >= 0 && replaceIndex < updated.size()) {
                        updated.set(replaceIndex, selectedId);
                    } else {
                        updated.add(selectedId);
                    }
                    updateCurrentRoleChain(updated);
                });
        dialog.show(0.2f, 0.15f);
    }

    private void updateCurrentRoleChain(final List<String> nextChain) {
        final ConfigOption chainOpt = SsoConfigSchema.fontChainOption(selectedRole);
        draft = draft.with(chainOpt, FontChainCodec.encode(nextChain));
        applyLivePreviewNow();
        rebuildAll(true);
    }

    private void scheduleLivePreview() {
        previewDirty = true;
        previewDebounceTimer = PREVIEW_DEBOUNCE_SECONDS;
    }

    private void openPreviewDisplayDialog() {
        if (settingsDialog == null) {
            return;
        }
        final Panel dialogParent = settingsDialog.getDialogParent();
        if (dialogParent == null) {
            return;
        }
        final CurrentDisplay current = readCurrentDisplay();
        final PreviewDisplayDialog dialog = new PreviewDisplayDialog(
                dialogParent,
                current.widthPx(),
                current.heightPx(),
                current.uiScale(),
                previewSelection,
                selected -> {
                    previewSelection = selected;
                    rebuildPreviewContent(previewScroll != null ? previewScroll.getYOffset() : 0.0f);
                });
        dialog.show(0.2f, 0.15f);
    }

    private void applyLivePreviewNow() {
        previewDirty = false;
        final FontLibrary library = ServiceRegistry.getOrNull(FontLibrary.class);
        if (library != null) {
            library.applyPreviewConfig(mergeDedicatedFontOptions(SsoConfig.current(), draft));
        }
        if (previewScroll != null) {
            rebuildPreviewContent(previewScroll.getYOffset());
        }
    }

    public void onDialogClosed() {
        previewDirty = false;
        final FontLibrary library = ServiceRegistry.getOrNull(FontLibrary.class);
        if (library != null) {
            library.clearPreviewConfig();
        }
    }

    @Override
    public boolean changesPending() {
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            if (SsoConfigSchema.isDedicatedFontOption(option)
                    && !Objects.equals(draft.getValue(option), baseline.getValue(option))) {
                return true;
            }
        }
        return false;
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
        persistDedicatedFontChanges(false);
    }

    @Override
    public void rollbackChanges() {
        draft = baseline;
        onDialogClosed();
        if (lastBuiltWidth > 0.0f && lastBuiltHeight > 0.0f) {
            rebuildAll(true);
        }
    }

    public void resetDraftToDefaults() {
        draft = mergeDedicatedFontOptions(SsoConfig.current(), SsoConfig.defaults());
    }

    public SsoConfigData mergeDraftInto(final SsoConfigData base) {
        return mergeDedicatedFontOptions(base, draft);
    }

    public void syncSavedBaseline() {
        baseline = SsoConfig.current();
        draft = baseline;
        onDialogClosed();
        if (lastBuiltWidth > 0.0f && lastBuiltHeight > 0.0f) {
            rebuildAll(true);
        }
    }

    public void resetDefaultsAndSave() {
        resetDraftToDefaults();
        if (commitCoordinator != null) {
            commitCoordinator.run();
            return;
        }
        persistDedicatedFontChanges(true);
    }

    private void persistDedicatedFontChanges(final boolean isReset) {
        final SsoConfigData merged = mergeDedicatedFontOptions(SsoConfig.current(), draft);
        final SsoConfig.SaveResult result = SsoConfig.saveAndApply(merged);
        if (!result.success()) {
            LOGGER.warn("[SSOptimizer] 保存字体设置失败: " + result.errorMessage());
            if (settingsDialog != null) {
                settingsDialog.setMessage("字体设置保存失败: " + result.errorMessage());
            }
            return;
        }
        syncSavedBaseline();
        if (settingsDialog != null) {
            if (isReset) {
                settingsDialog.setMessage(result.restartRequired()
                        ? "字体设置已重置为默认值，部分选项将在重启游戏后生效"
                        : "字体设置已重置为默认值");
            } else if (result.restartRequired()) {
                settingsDialog.setMessage("字体设置已保存，部分选项将在重启游戏后生效");
            } else if (!result.changedOptions().isEmpty()) {
                settingsDialog.setMessage("字体设置已保存并即时生效");
            }
        }
    }

    private static SsoConfigData mergeDedicatedFontOptions(final SsoConfigData base, final SsoConfigData fontSource) {
        SsoConfigData merged = base;
        for (final ConfigOption option : SsoConfigSchema.allOptions()) {
            if (SsoConfigSchema.isDedicatedFontOption(option)) {
                merged = merged.with(option, fontSource.getValue(option));
            }
        }
        return merged;
    }

    private CurrentDisplay readCurrentDisplay() {
        int currentW = 1920;
        int currentH = 1080;
        float currentScale = EffectiveScreenScale.current();
        try {
            final SettingsAPI settings = Global.getSettings();
            if (settings != null) {
                currentW = Math.max(640, (int) Math.round(settings.getScreenWidthPixels()));
                currentH = Math.max(480, (int) Math.round(settings.getScreenHeightPixels()));
                final float gameScale = settings.getScreenScaleMult();
                if (Float.isFinite(gameScale) && gameScale > currentScale) {
                    currentScale = gameScale;
                }
            }
        } catch (final LinkageError | RuntimeException e) {
            LOGGER.debug("[SSOptimizer] 读取当前分辨率失败，预览使用默认 1080p: " + e.getMessage());
        }
        return new CurrentDisplay(currentW, currentH, Math.max(0.5f, currentScale));
    }

    private PreviewScaleInfo computePreviewScaleInfo() {
        final CurrentDisplay current = readCurrentDisplay();
        return computePreviewScaleInfo(current.widthPx(), current.heightPx(), current.uiScale(), previewSelection);
    }

    static PreviewScaleInfo computePreviewScaleInfo(final int currentW,
                                                    final int currentH,
                                                    final float currentScale,
                                                    final PreviewDisplayDialog.@Nullable Selection selection) {
        final float safeCurrentScale = Math.max(0.5f, currentScale);
        if (selection == null || selection.followCurrentScreen()) {
            return new PreviewScaleInfo(currentW, currentH, safeCurrentScale, 1.0f, 1.0f);
        }
        final int targetW = Math.max(640, selection.widthPx());
        final int targetH = Math.max(480, selection.heightPx());
        final float targetScale = Math.max(0.5f, selection.uiScale());
        final float pixelRenderRatio = Math.max(0.45f, Math.min(2.20f, targetScale / safeCurrentScale));
        final float currentLogicalW = Math.max(320.0f, currentW / safeCurrentScale);
        final float targetLogicalW = Math.max(320.0f, targetW / targetScale);
        final float logicalWidthRatio = Math.max(0.45f, Math.min(1.0f, targetLogicalW / currentLogicalW));
        return new PreviewScaleInfo(targetW, targetH, targetScale, pixelRenderRatio, logicalWidthRatio);
    }

    private String formatDisplayButtonLabel() {
        final PreviewScaleInfo info = computePreviewScaleInfo();
        if (previewSelection.followCurrentScreen()) {
            return String.format(Locale.ROOT, "预览环境: 当前屏幕 (%dx%d @ %.2fx)",
                    info.widthPx(), info.heightPx(), info.uiScale());
        }
        return String.format(Locale.ROOT, "预览环境: %dx%d @ %.2fx",
                info.widthPx(), info.heightPx(), info.uiScale());
    }

    private String formatPresetMetrics() {
        final PreviewScaleInfo info = computePreviewScaleInfo();
        final int logicalW = Math.round(info.widthPx() / Math.max(0.5f, info.uiScale()));
        final int logicalH = Math.round(info.heightPx() / Math.max(0.5f, info.uiScale()));
        return String.format(Locale.ROOT, "逻辑 %dx%d  |  目标缩放 %.2fx  |  1:1 像素 %.2fx",
                logicalW, logicalH, info.uiScale(), info.pixelRenderRatio());
    }

    private static boolean isRoleTargetWeightOption(final ConfigOption option) {
        final String key = option.key();
        return key.startsWith("font.role.") && key.endsWith(".weight");
    }

    private static float toSliderProgress(final ConfigOption option, final int value) {
        return Math.max(0.0f, (float) (value - option.minValue()));
    }

    static int fromSliderProgress(final ConfigOption option, final float progress) {
        final int min = option.minValue();
        final int max = option.maxValue();
        final int step = option.step();
        final int raw = Math.round(min + progress);
        int snapped = min + Math.round((raw - min) / (float) step) * step;
        snapped = Math.max(min, Math.min(max, snapped));
        if (isRoleTargetWeightOption(option) && snapped > 0 && snapped < 100) {
            return raw < 50 ? 0 : 100;
        }
        return snapped;
    }

    private static String formatSliderDisplayValue(final ConfigOption option,
                                                   final int value,
                                                   final boolean roleOverrideMode,
                                                   final boolean overridden) {
        final String formatted = formatOptionIntValue(option, value);
        return (roleOverrideMode && !overridden) ? "沿用 " + formatted : formatted;
    }

    static String formatOptionIntValue(final ConfigOption option, final int value) {
        if (option.key().startsWith("font.role.") && option.key().endsWith(".scale")) {
            return value + "%";
        }
        if (isRoleTargetWeightOption(option)) {
            return formatWeightValue(value);
        }
        return switch (option.key()) {
            case "font.outlineWidth" -> value <= 0 ? "关闭" : String.format(Locale.ROOT, "%.2f px", value / 100.0f);
            case "font.outlineAlpha", "font.cjkSizeScale" -> value + "%";
            case "font.gamma" -> String.format(Locale.ROOT, "%.2f", value / 100.0f);
            case "font.weight" -> value <= 0 ? "0.00 px" : String.format(Locale.ROOT, "+%.2f px", value / 100.0f);
            case "font.letterSpacing" -> value == 0 ? "0 px" : String.format(Locale.ROOT, "%+d px", value);
            case "font.verticalOffset" -> value == 0 ? "0.0 px" : String.format(Locale.ROOT, "%+.1f px", value * 0.2f);
            default -> Integer.toString(value);
        };
    }

    static String formatWeightValue(final int weight) {
        if (weight <= 0) {
            return "自动";
        }
        final String name = switch (weight) {
            case 100 -> "Thin";
            case 200 -> "ExtraLight";
            case 300 -> "Light";
            case 400 -> "Regular";
            case 500 -> "Medium";
            case 600 -> "SemiBold";
            case 700 -> "Bold";
            case 800 -> "ExtraBold";
            case 900 -> "Black";
            default -> "";
        };
        return name.isEmpty() ? Integer.toString(weight) : weight + " " + name;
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
        if (option == SsoConfigSchema.FONT_HINTING) {
            return switch (value) {
                case "auto" -> "自动 (Light)";
                case "light" -> "轻度 (Light)";
                case "normal" -> "标准 (Normal)";
                case "mono" -> "点阵 (Mono)";
                case "none" -> "关闭 (None)";
                default -> value;
            };
        }
        return value;
    }

    private static String truncate(final @Nullable String text, final int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, Math.max(1, maxChars - 3)) + "...";
    }

    private enum ChainActionType {
        REPLACE,
        MOVE_UP,
        MOVE_DOWN,
        REMOVE
    }

    private record ChainAction(
            ChainActionType type,
            int index
    ) {
    }

    private record SliderBinding(
            ConfigOption option,
            boolean roleOverrideMode,
            ProgressBar slider,
            LabelImpl valueLabel,
            @Nullable Button resetButton
    ) {
    }

    private record EnumBinding(
            ConfigOption option,
            boolean roleOverrideMode
    ) {
    }

    private record CurrentDisplay(
            int widthPx,
            int heightPx,
            float uiScale
    ) {
    }

    record PreviewScaleInfo(
            int widthPx,
            int heightPx,
            float uiScale,
            float pixelRenderRatio,
            float logicalWidthRatio
    ) {
    }

    private static final class RowPanel extends Panel {

        private final boolean shaded;
        private final boolean highlighted;

        RowPanel(final float width, final float height, final boolean shaded) {
            this(width, height, shaded, false);
        }

        RowPanel(final float width, final float height, final boolean shaded, final boolean highlighted) {
            this.shaded = shaded;
            this.highlighted = highlighted;
            setSize(width, height);
        }

        @Override
        protected void renderImpl(final float alphaMult) {
            if (highlighted) {
                ShapeRenderer.drawRectOnWidget(getPosition(), UISettingsColors.buttonBg, alphaMult * 0.45f);
            } else if (shaded) {
                ShapeRenderer.drawRectOnWidget(getPosition(), UISettingsColors.standardGridColor, alphaMult * 0.45f);
            }
            super.renderImpl(alphaMult);
        }

    }

}

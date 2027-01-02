package github.kasuminova.ssoptimizer.common.ui.settings;

import com.fs.starfarer.UISettingsColors;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.CutStyle;
import com.fs.starfarer.api.ui.Fonts;
import com.fs.starfarer.renderers.ShapeRenderer;
import com.fs.starfarer.ui.Button;
import com.fs.starfarer.ui.LabelImpl;
import com.fs.starfarer.ui.Panel;
import com.fs.starfarer.ui.ScrollPanelImpl;
import com.fs.starfarer.ui.TextFieldImpl;
import com.fs.starfarer.ui.TitledPanel;
import com.fs.starfarer.ui.ToggleButton;
import com.fs.starfarer.ui.UIComponent;
import com.fs.starfarer.ui.UIElementFactory;
import com.fs.starfarer.ui.impl.ButtonDialog;
import github.kasuminova.ssoptimizer.common.runtime.FontChoice;
import github.kasuminova.ssoptimizer.common.runtime.FontLibrary;
import org.apache.log4j.Logger;

import java.awt.Color;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 基于原版 {@link ButtonDialog} 与 {@link TitledPanel} 构建的游戏内字体选择弹窗。
 */
final class FontPickerDialog extends ButtonDialog {

    private static final Logger LOGGER = Logger.getLogger(FontPickerDialog.class);

    private static final float DIALOG_WIDTH     = 760.0f;
    private static final float DIALOG_HEIGHT    = 590.0f;
    private static final float PADDING          = 12.0f;
    private static final float ROW_HEIGHT       = 44.0f;
    private static final float ROW_GAP          = 4.0f;
    private static final int   MAX_VISIBLE_ROWS = 120;

    private enum SourceFilter {

        ALL("来源: 全部"),
        FONT_DIR("来源: fonts"),
        SYSTEM("来源: 系统");

        private final String label;

        SourceFilter(final String label) {
            this.label = label;
        }

        SourceFilter next() {
            final SourceFilter[] values = values();
            return values[(ordinal() + 1) % values.length];
        }

    }

    private final String           currentFontId;
    private final String           defaultLabel;
    private final boolean          allowDefaultRow;
    private final FontLibrary      fontLibrary;
    private final Consumer<String> onSelect;

    private final Map<Button, String> selectButtons = new IdentityHashMap<>();
    private List<FontChoice>          allFonts      = List.of();
    private volatile List<FontChoice> pendingScannedFonts;

    private volatile boolean scanning;
    private volatile int     scanGeneration;

    private SourceFilter sourceFilter = SourceFilter.ALL;
    private boolean      cjkOnly;
    private String       lastQuery    = "";

    private TitledPanel     listContainer;
    private ScrollPanelImpl listScroll;
    private float           listInnerWidth;
    private float           listInnerHeight;

    private TextFieldImpl searchField;
    private Button        sourceFilterButton;
    private Button        cjkOnlyToggle;
    private Button        refreshButton;
    private Button        defaultButton;
    private Button        cancelButton;
    private LabelImpl     footerStatusLabel;

    FontPickerDialog(final Panel dialogParent,
                     final String title,
                     final String currentFontId,
                     final String defaultLabel,
                     final boolean defaultCjkOnly,
                     final FontLibrary fontLibrary,
                     final Consumer<String> onSelect) {
        this(dialogParent, title, currentFontId, defaultLabel, defaultCjkOnly, true, fontLibrary, onSelect);
    }

    FontPickerDialog(final Panel dialogParent,
                     final String title,
                     final String currentFontId,
                     final String defaultLabel,
                     final boolean defaultCjkOnly,
                     final boolean allowDefaultRow,
                     final FontLibrary fontLibrary,
                     final Consumer<String> onSelect) {
        super(dialogParent, null);
        this.currentFontId = currentFontId == null || currentFontId.isBlank()
                ? FontChoice.DEFAULT_ID
                : currentFontId.trim();
        this.defaultLabel = defaultLabel;
        this.cjkOnly = defaultCjkOnly;
        this.allowDefaultRow = allowDefaultRow;
        this.fontLibrary = fontLibrary;
        this.onSelect = Objects.requireNonNull(onSelect, "onSelect");

        setSize(DIALOG_WIDTH, DIALOG_HEIGHT);
        setAbsorbOutsideEvents(true);
        setBackgroundDimAmount(0.55f);
        setRMBAnywhereCancels(true);
        setOptionOnKeyboardCancel(0);

        buildChrome(title);
        reloadFonts(false);
    }

    private void buildChrome(final String title) {
        final Panel inner = getInnerPanel();
        final float contentWidth = inner.getWidth() - PADDING * 2.0f;

        inner.add(createLabel(title, Fonts.ORBITRON_20AA, UISettingsColors.buttonText,
                Alignment.LMID, contentWidth, 24.0f, true)).inTL(PADDING, 8.0f);
        inner.add(createLabel(formatPrimaryDirectoryHint(), Fonts.DEFAULT_SMALL, UISettingsColors.textGrayColor,
                Alignment.LMID, contentWidth, 18.0f, true)).inTL(PADDING, 34.0f);

        final float filterY = 58.0f;
        final float filterH = 26.0f;
        final float gap = 8.0f;
        final float refreshW = 104.0f;
        final float cjkW = 128.0f;
        final float sourceW = 114.0f;
        final float searchW = Math.max(160.0f, contentWidth - refreshW - cjkW - sourceW - gap * 3.0f);

        searchField = new TextFieldImpl("", Fonts.DEFAULT_SMALL, this);
        searchField.setHint("搜索字体名或文件名...");
        searchField.setSize(searchW, filterH);
        searchField.setUndoOnEscape(false);
        inner.add(searchField).inTL(PADDING, filterY);

        sourceFilterButton = UIElementFactory.createTextButton(sourceFilter.label, Fonts.ORBITRON_12, this);
        inner.add(sourceFilterButton).setSize(sourceW, filterH).inTL(PADDING + searchW + gap, filterY);

        cjkOnlyToggle = UIElementFactory.createToggleButton(
                cjkToggleLabel(), Fonts.ORBITRON_12, ToggleButton.Size.SMALL, this);
        cjkOnlyToggle.setChecked(cjkOnly);
        inner.add(cjkOnlyToggle).setSize(cjkW, filterH).inTL(PADDING + searchW + sourceW + gap * 2.0f, filterY);

        refreshButton = UIElementFactory.createTextButton("刷新列表", Fonts.ORBITRON_12, this);
        inner.add(refreshButton).setSize(refreshW, filterH).inTR(PADDING, filterY);

        final float listTop = filterY + filterH + 10.0f;
        final float listPanelHeight = Math.max(180.0f, inner.getHeight() - listTop - 48.0f);
        listContainer = new TitledPanel("可用字体（选用后将立即在右侧预览，满意后点击设置页「应用」或「保存」生效）", Fonts.DEFAULT_SMALL);
        listContainer.setTitleHeight(22.0f);
        listContainer.setWithBorder(true);
        listContainer.setBgAlpha(0.35f);
        listContainer.setSize(contentWidth, listPanelHeight);
        inner.add(listContainer).inTL(PADDING, listTop);

        listInnerWidth = contentWidth - 10.0f;
        listInnerHeight = listPanelHeight - listContainer.getTitleHeight() - 8.0f;

        footerStatusLabel = createLabel("", Fonts.DEFAULT_SMALL, UISettingsColors.textGrayColor,
                Alignment.LMID, contentWidth - 260.0f, 26.0f, true);
        inner.add(footerStatusLabel).inBL(PADDING, 10.0f);

        cancelButton = UIElementFactory.createCutStyleButton("取消", Fonts.ORBITRON_16, Alignment.MID, CutStyle.TL_BR, this);
        inner.add(cancelButton).setSize(112.0f, 28.0f).inBR(PADDING, 10.0f);

        if (allowDefaultRow) {
            defaultButton = UIElementFactory.createCutStyleButton("恢复默认", Fonts.ORBITRON_16, Alignment.MID, CutStyle.TL_BR, this);
            inner.add(defaultButton).setSize(124.0f, 28.0f).inBR(PADDING + 122.0f, 10.0f);
        }
    }

    private static LabelImpl createLabel(final String text,
                                         final String font,
                                         final Color color,
                                         final Alignment alignment,
                                         final float width,
                                         final float height,
                                         final boolean borderEnabled) {
        final LabelImpl label = new LabelImpl(text, font);
        label.setColor(color);
        label.setAlignment(alignment);
        label.setSize(width, height);
        if (borderEnabled) {
            label.getRenderer().setBorderEnabled(true);
        }
        return label;
    }

    private String formatPrimaryDirectoryHint() {
        if (fontLibrary == null) {
            return "字体目录服务未就绪（当前仅支持默认字体）";
        }
        final List<Path> dirs = fontLibrary.fontDirectories();
        if (dirs.isEmpty()) {
            return "扫描范围: 操作系统字体目录";
        }
        final String primary = dirs.getFirst().toString();
        final String suffix = dirs.size() > 1 ? " 等 " + dirs.size() + " 个目录与系统字体" : " 与系统字体";
        return "字体目录: " + truncateMiddle(primary, 52) + suffix;
    }

    private void reloadFonts(final boolean forceRefresh) {
        if (fontLibrary == null) {
            allFonts = List.of();
            scanning = false;
            rebuildList();
            return;
        }
        final int generation = ++scanGeneration;
        scanning = true;
        pendingScannedFonts = null;
        if (refreshButton != null) {
            refreshButton.setEnabled(false);
        }
        rebuildList();
        Thread.ofVirtual()
                .name("SSOptimizer-FontScan-" + generation)
                .start(() -> {
                    List<FontChoice> scanned = List.of();
                    try {
                        scanned = fontLibrary.listAvailableFonts(forceRefresh);
                    } catch (RuntimeException e) {
                        LOGGER.warn("[SSOptimizer] 后台扫描字体目录失败", e);
                    } finally {
                        if (scanGeneration == generation) {
                            scanning = false;
                            pendingScannedFonts = scanned;
                        }
                    }
                });
    }

    private void rebuildList() {
        if (listScroll != null) {
            listContainer.remove(listScroll);
        }
        selectButtons.clear();

        listScroll = new ScrollPanelImpl();
        listScroll.setShowScrollbars(true);
        listScroll.setUseMWheel(true);

        final String query = currentQueryLower();
        final List<FontChoice> filtered = new ArrayList<>();
        int fontDirCount = 0;
        int systemCount = 0;
        for (final FontChoice choice : allFonts) {
            if (choice.source() == FontChoice.Source.FONT_DIR) {
                fontDirCount++;
            } else if (choice.source() == FontChoice.Source.SYSTEM) {
                systemCount++;
            }
            if ((sourceFilter == SourceFilter.FONT_DIR && choice.source() != FontChoice.Source.FONT_DIR)
                    || (sourceFilter == SourceFilter.SYSTEM && choice.source() != FontChoice.Source.SYSTEM)
                    || (cjkOnly && !choice.supportsCjk())
                    || !choice.matchesQuery(query)) {
                continue;
            }
            filtered.add(choice);
        }

        final float rowWidth = listInnerWidth - 14.0f;
        UIComponent previous = null;
        float contentHeight = 4.0f;
        if (allowDefaultRow) {
            final FontRow defaultRow = createFontRow(
                    rowWidth, defaultLabel, "[默认] 使用 SSOptimizer 内置字体或继承全局配置",
                    FontChoice.DEFAULT_ID, FontChoice.DEFAULT_ID.equalsIgnoreCase(currentFontId), true);
            listScroll.add(defaultRow).inTL(2.0f, 4.0f);
            previous = defaultRow;
            contentHeight += ROW_HEIGHT + ROW_GAP;
        }

        final int visibleCount = Math.min(filtered.size(), MAX_VISIBLE_ROWS);
        for (int i = 0; i < visibleCount; i++) {
            final FontChoice choice = filtered.get(i);
            final String sourceTag = choice.source() == FontChoice.Source.FONT_DIR ? "[fonts]" : "[系统]";
            final String cjkTag = choice.supportsCjk() ? "  [中文]" : "";
            final String varTag = choice.variableFont()
                    ? (choice.minWeight() > 0 && choice.maxWeight() > choice.minWeight()
                            ? "  [可变 " + choice.minWeight() + "-" + choice.maxWeight() + "]"
                            : "  [可变]")
                    : "  [字重 " + choice.weightClass() + "]";
            final String faceTag = choice.faceIndex() > 0 ? " #" + choice.faceIndex() : "";
            final String instTag = choice.namedInstanceIndex() > 0 ? "@inst=" + choice.namedInstanceIndex() : "";
            final FontRow row = createFontRow(
                    rowWidth, choice.displayName(),
                    sourceTag + cjkTag + varTag + "  " + choice.fileName() + faceTag + instTag,
                    choice.id(), choice.id().equals(currentFontId), (i & 1) == 0);
            if (previous == null) {
                listScroll.add(row).inTL(2.0f, 4.0f);
            } else {
                listScroll.add(row).belowLeft(previous, ROW_GAP);
            }
            previous = row;
            contentHeight += ROW_HEIGHT + ROW_GAP;
        }

        if (filtered.size() > MAX_VISIBLE_ROWS) {
            contentHeight += appendNoticeRow(
                    "仅展示前 " + MAX_VISIBLE_ROWS + " 项（共匹配 " + filtered.size() + " 项），请输入关键词进一步筛选",
                    UISettingsColors.yellowTextColor, rowWidth, 24.0f, previous);
        } else if (scanning && filtered.isEmpty()) {
            contentHeight += appendNoticeRow(
                    "正在扫描 fonts 目录与操作系统字体，请稍候...",
                    UISettingsColors.yellowTextColor, rowWidth, 28.0f, previous);
        } else if (filtered.isEmpty()) {
            contentHeight += appendNoticeRow(
                    "未找到匹配的字体，可尝试清空关键词或关闭「仅含中文」筛选",
                    UISettingsColors.textGrayColor, rowWidth, 28.0f, previous);
        }

        contentHeight += 6.0f;
        listContainer.add(listScroll).inTL(5.0f, listContainer.getTitleHeight() + 4.0f);
        listScroll.setSize(listInnerWidth, listInnerHeight);
        listScroll.setContentSize(listInnerWidth, Math.max(listInnerHeight, contentHeight));
        listScroll.setYOffset(0.0f);
        listScroll.clampOffset();

        footerStatusLabel.setText(scanning
                ? "正在后台扫描 fonts 目录与系统字体..."
                : "匹配 " + filtered.size() + " 项  |  共扫描 " + allFonts.size()
                        + " 个字体（fonts: " + fontDirCount + "，系统: " + systemCount + "）");
    }

    private float appendNoticeRow(final String text,
                                  final Color color,
                                  final float rowWidth,
                                  final float height,
                                  final UIComponent previous) {
        final LabelImpl label = createLabel(text, Fonts.DEFAULT_SMALL, color, Alignment.MID, rowWidth, height, false);
        if (previous == null) {
            listScroll.add(label).inTL(2.0f, 4.0f);
        } else {
            listScroll.add(label).belowLeft(previous, ROW_GAP);
        }
        return height + ROW_GAP;
    }

    private FontRow createFontRow(final float rowWidth,
                                  final String title,
                                  final String detail,
                                  final String fontId,
                                  final boolean selected,
                                  final boolean shaded) {
        final FontRow row = new FontRow(rowWidth, ROW_HEIGHT, shaded, selected);
        final float labelWidth = rowWidth - 118.0f;
        row.add(createLabel(truncate(title, 54), Fonts.DEFAULT_SMALL,
                selected ? UISettingsColors.yellowTextColor : UISettingsColors.standardTextColor,
                Alignment.LMID, labelWidth, 20.0f, true)).inTL(10.0f, 4.0f);
        row.add(createLabel(truncate(detail, 72), Fonts.DEFAULT_SMALL,
                UISettingsColors.textGrayColor, Alignment.LMID, labelWidth, 16.0f, true)).inTL(10.0f, 24.0f);

        final Button pick = UIElementFactory.createTextButton(selected ? "当前" : "选用", Fonts.ORBITRON_12, this);
        row.add(pick).setSize(82.0f, 24.0f).inRMid(10.0f);
        selectButtons.put(pick, fontId);
        return row;
    }

    @Override
    protected void advanceImpl(final float amount) {
        super.advanceImpl(amount);
        final List<FontChoice> scanned = pendingScannedFonts;
        if (scanned != null) {
            pendingScannedFonts = null;
            allFonts = scanned;
            if (refreshButton != null) {
                refreshButton.setEnabled(true);
            }
            rebuildList();
            return;
        }
        final String query = currentQueryLower();
        if (!query.equals(lastQuery)) {
            lastQuery = query;
            rebuildList();
        }
    }

    @Override
    public void actionPerformed(final Object event, final Object source) {
        if (!(source instanceof Button button)) {
            return;
        }
        if (button == cancelButton) {
            dismiss(0);
            return;
        }
        if (button == defaultButton) {
            onSelect.accept(FontChoice.DEFAULT_ID);
            dismiss(1);
            return;
        }
        if (button == sourceFilterButton) {
            sourceFilter = sourceFilter.next();
            sourceFilterButton.setText(sourceFilter.label);
            rebuildList();
            return;
        }
        if (button == cjkOnlyToggle) {
            cjkOnly = button.isChecked();
            updateToggleText(button, cjkToggleLabel());
            rebuildList();
            return;
        }
        if (button == refreshButton) {
            reloadFonts(true);
            return;
        }
        final String pickedId = selectButtons.get(button);
        if (pickedId != null) {
            onSelect.accept(pickedId);
            dismiss(1);
        }
    }

    private String currentQueryLower() {
        return searchField == null || searchField.getText() == null
                ? ""
                : searchField.getText().trim().toLowerCase(Locale.ROOT);
    }

    private String cjkToggleLabel() {
        return cjkOnly ? "仅含中文: 开" : "仅含中文: 关";
    }

    private static void updateToggleText(final Button button, final String text) {
        final ToggleButton renderer = button.getRendererCheckbox();
        if (renderer != null && renderer.getTextRenderer() != null) {
            renderer.getTextRenderer().setText(text);
        }
    }

    private static String truncate(final String text, final int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, Math.max(1, maxChars - 3)) + "...";
    }

    private static String truncateMiddle(final String text, final int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        final int keep = Math.max(4, (maxChars - 3) / 2);
        return text.substring(0, keep) + "..." + text.substring(text.length() - keep);
    }

    private static final class FontRow extends Panel {

        private final boolean shaded;
        private final boolean selected;

        FontRow(final float width, final float height, final boolean shaded, final boolean selected) {
            this.shaded = shaded;
            this.selected = selected;
            setSize(width, height);
        }

        @Override
        protected void renderImpl(final float alphaMult) {
            if (selected) {
                ShapeRenderer.drawRectOnWidget(getPosition(), UISettingsColors.buttonBgDark, alphaMult * 0.85f);
            } else if (shaded) {
                ShapeRenderer.drawRectOnWidget(getPosition(), UISettingsColors.standardGridColor, alphaMult * 0.45f);
            }
            super.renderImpl(alphaMult);
        }

    }

}

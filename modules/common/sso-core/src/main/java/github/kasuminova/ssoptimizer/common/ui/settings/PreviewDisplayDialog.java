package github.kasuminova.ssoptimizer.common.ui.settings;

import com.fs.starfarer.UISettingsColors;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.Fonts;
import com.fs.starfarer.renderers.ShapeRenderer;
import com.fs.starfarer.ui.ActionListener;
import com.fs.starfarer.ui.Button;
import com.fs.starfarer.ui.LabelImpl;
import com.fs.starfarer.ui.Panel;
import com.fs.starfarer.ui.ScrollPanelImpl;
import com.fs.starfarer.ui.TitledPanel;
import com.fs.starfarer.ui.UIComponent;
import com.fs.starfarer.ui.UIElementFactory;
import com.fs.starfarer.ui.impl.ButtonDialog;
import org.jspecify.annotations.Nullable;

import java.awt.Color;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 原版风格的预览分辨率与 UI 缩放选择弹窗，左栏选择目标分辨率，右栏选择目标 UI 缩放倍率。
 */
final class PreviewDisplayDialog extends ButtonDialog implements ActionListener {

    private static final float MAX_DIALOG_WIDTH  = 840.0f;
    private static final float MAX_DIALOG_HEIGHT = 540.0f;
    private static final float PADDING           = 12.0f;
    private static final float COLUMN_GAP        = 10.0f;
    private static final float ROW_HEIGHT        = 42.0f;
    private static final float ROW_GAP           = 3.0f;

    record ResolutionOption(int widthPx, int heightPx, String note, boolean currentScreen) {

        String label() {
            return widthPx + " x " + heightPx;
        }

    }

    record ScaleOption(float scale, String note, boolean currentScreen) {

        String label() {
            return String.format(Locale.ROOT, "%.2fx", scale);
        }

    }

    record Selection(boolean followCurrentScreen, int widthPx, int heightPx, float uiScale) {

        static Selection currentScreen(final int widthPx, final int heightPx, final float uiScale) {
            return new Selection(true, widthPx, heightPx, uiScale);
        }

    }

    private static final List<ResolutionOption> STANDARD_RESOLUTIONS = List.of(
            new ResolutionOption(1280, 720, "720p HD (16:9)", false),
            new ResolutionOption(1366, 768, "WXGA (16:9)", false),
            new ResolutionOption(1600, 900, "900p HD+ (16:9)", false),
            new ResolutionOption(1920, 1080, "1080p FHD (16:9)", false),
            new ResolutionOption(2560, 1080, "1080p 宽屏 (21:9)", false),
            new ResolutionOption(2560, 1440, "1440p QHD (16:9)", false),
            new ResolutionOption(3440, 1440, "1440p 超宽 (21:9)", false),
            new ResolutionOption(3840, 2160, "4K UHD (16:9)", false)
    );

    private static final float[] STANDARD_SCALES = {
            0.75f, 0.85f, 1.00f, 1.10f, 1.25f, 1.50f, 1.75f, 2.00f, 2.25f, 2.50f
    };

    private final int   currentWidthPx;
    private final int   currentHeightPx;
    private final float currentUiScale;

    private final List<ResolutionOption> resolutions;
    private final List<ScaleOption>      scales;

    private final @Nullable Consumer<Selection> onConfirm;

    private final Map<Button, ResolutionOption> resolutionButtons = new IdentityHashMap<>();
    private final Map<Button, ScaleOption>      scaleButtons      = new IdentityHashMap<>();

    private boolean followCurrentScreen;
    private int     selectedWidthPx;
    private int     selectedHeightPx;
    private float   selectedUiScale;

    private @Nullable LabelImpl summaryLabel;
    private @Nullable Button    resetCurrentButton;
    private @Nullable Button    confirmButton;
    private @Nullable Button    cancelButton;

    private @Nullable TitledPanel     resolutionContainer;
    private @Nullable ScrollPanelImpl resolutionScroll;

    private float resolutionInnerWidth;
    private float resolutionInnerHeight;

    private @Nullable TitledPanel     scaleContainer;
    private @Nullable ScrollPanelImpl scaleScroll;

    private float scaleInnerWidth;
    private float scaleInnerHeight;

    PreviewDisplayDialog(final @Nullable Panel parent,
                         final int currentWidthPx,
                         final int currentHeightPx,
                         final float currentUiScale,
                         final @Nullable Selection initialSelection,
                         final @Nullable Consumer<Selection> onConfirm) {
        super(parent, null);
        this.currentWidthPx = Math.max(640, currentWidthPx);
        this.currentHeightPx = Math.max(480, currentHeightPx);
        this.currentUiScale = Math.max(0.5f, currentUiScale);
        this.onConfirm = onConfirm;

        if (initialSelection == null || initialSelection.followCurrentScreen()) {
            this.followCurrentScreen = true;
            this.selectedWidthPx = this.currentWidthPx;
            this.selectedHeightPx = this.currentHeightPx;
            this.selectedUiScale = this.currentUiScale;
        } else {
            this.followCurrentScreen = false;
            this.selectedWidthPx = initialSelection.widthPx();
            this.selectedHeightPx = initialSelection.heightPx();
            this.selectedUiScale = initialSelection.uiScale();
        }

        this.resolutions = buildResolutionOptions(this.currentWidthPx, this.currentHeightPx);
        this.scales = buildScaleOptions(this.currentUiScale);

        setSize(computeDialogWidth(parent), computeDialogHeight(parent));
        setAbsorbOutsideEvents(true);
        setBackgroundDimAmount(0.55f);
        setRMBAnywhereCancels(true);
        setOptionOnKeyboardCancel(1);
        buildContent();
    }

    private static float computeDialogWidth(final @Nullable Panel parent) {
        final float parentWidth = parent != null ? parent.getPosition().getWidth() : 1280.0f;
        return Math.min(MAX_DIALOG_WIDTH, Math.max(600.0f, parentWidth - 100.0f));
    }

    private static float computeDialogHeight(final @Nullable Panel parent) {
        final float parentHeight = parent != null ? parent.getPosition().getHeight() : 720.0f;
        return Math.min(MAX_DIALOG_HEIGHT, Math.max(400.0f, parentHeight - 90.0f));
    }

    private static List<ResolutionOption> buildResolutionOptions(final int currentW, final int currentH) {
        final List<ResolutionOption> list = new ArrayList<>(STANDARD_RESOLUTIONS.size() + 1);
        list.add(new ResolutionOption(currentW, currentH, "当前游戏窗口实际分辨率", true));
        for (final ResolutionOption option : STANDARD_RESOLUTIONS) {
            if (option.widthPx() == currentW && option.heightPx() == currentH) {
                continue;
            }
            list.add(option);
        }
        return List.copyOf(list);
    }

    private static List<ScaleOption> buildScaleOptions(final float currentScale) {
        final List<ScaleOption> list = new ArrayList<>(STANDARD_SCALES.length + 1);
        boolean matchedStandard = false;
        for (final float preset : STANDARD_SCALES) {
            if (Math.abs(preset - currentScale) < 0.01f) {
                list.add(new ScaleOption(preset, "当前屏幕实际缩放", true));
                matchedStandard = true;
            } else {
                list.add(new ScaleOption(preset, describeScale(preset), false));
            }
        }
        if (!matchedStandard) {
            list.addFirst(new ScaleOption(currentScale, "当前屏幕实际缩放", true));
        }
        return List.copyOf(list);
    }

    private static String describeScale(final float scale) {
        if (scale < 1.0f) {
            return "缩小界面";
        }
        if (Math.abs(scale - 1.0f) < 0.01f) {
            return "1:1 像素";
        }
        if (scale <= 1.25f) {
            return "轻度放大";
        }
        if (scale <= 1.5f) {
            return "中度放大";
        }
        return "高倍放大";
    }

    private void buildContent() {
        final Panel inner = getInnerPanel();
        final float contentWidth = inner.getWidth() - PADDING * 2.0f;

        final LabelImpl titleLabel = createLabel(
                "选择预览分辨率与 UI 缩放",
                Fonts.ORBITRON_20AA,
                UISettingsColors.buttonText,
                Alignment.LMID,
                contentWidth - 138.0f,
                26.0f
        );
        inner.add(titleLabel).inTL(PADDING, 10.0f);

        final Button resetBtn = UIElementFactory.createTextButton("恢复当前屏幕", Fonts.ORBITRON_12, this);
        inner.add(resetBtn).setSize(130.0f, 24.0f).inTR(PADDING, 11.0f);
        resetCurrentButton = resetBtn;

        final LabelImpl summary = createLabel(
                "",
                Fonts.DEFAULT_SMALL,
                UISettingsColors.yellowTextColor,
                Alignment.LMID,
                contentWidth,
                20.0f
        );
        inner.add(summary).inTL(PADDING, 38.0f);
        summaryLabel = summary;

        final float columnsTop = 64.0f;
        final float columnsHeight = Math.max(200.0f, inner.getHeight() - columnsTop - 48.0f);
        final float leftWidth = (float) Math.floor((contentWidth - COLUMN_GAP) * 0.45f);
        final float rightWidth = contentWidth - COLUMN_GAP - leftWidth;

        final TitledPanel resPanel = new TitledPanel("目标屏幕分辨率", Fonts.DEFAULT_SMALL);
        resPanel.setTitleHeight(22.0f);
        resPanel.setWithBorder(true);
        resPanel.setBgAlpha(0.35f);
        resPanel.setSize(leftWidth, columnsHeight);
        inner.add(resPanel).inTL(PADDING, columnsTop);
        resolutionContainer = resPanel;
        resolutionInnerWidth = leftWidth - 10.0f;
        resolutionInnerHeight = columnsHeight - resPanel.getTitleHeight() - 8.0f;

        final TitledPanel sclPanel = new TitledPanel("目标 UI 缩放倍率", Fonts.DEFAULT_SMALL);
        sclPanel.setTitleHeight(22.0f);
        sclPanel.setWithBorder(true);
        sclPanel.setBgAlpha(0.35f);
        sclPanel.setSize(rightWidth, columnsHeight);
        inner.add(sclPanel).inTL(PADDING + leftWidth + COLUMN_GAP, columnsTop);
        scaleContainer = sclPanel;
        scaleInnerWidth = rightWidth - 10.0f;
        scaleInnerHeight = columnsHeight - sclPanel.getTitleHeight() - 8.0f;

        final Button cancelBtn = UIElementFactory.createTextButton("取消", Fonts.ORBITRON_12, this);
        inner.add(cancelBtn).setSize(96.0f, 26.0f).inBR(PADDING, 10.0f);
        cancelButton = cancelBtn;

        final Button confirmBtn = UIElementFactory.createTextButton("应用预览", Fonts.ORBITRON_12, this);
        inner.add(confirmBtn).setSize(112.0f, 26.0f).leftOfMid(cancelBtn, 8.0f);
        confirmButton = confirmBtn;

        refreshListsAndSummary();
    }

    private void refreshListsAndSummary() {
        updateSummary();
        rebuildResolutionList();
        rebuildScaleList();
        pack();
    }

    private void updateSummary() {
        final FontSettingsPanel.PreviewScaleInfo metrics = FontSettingsPanel.computePreviewScaleInfo(
                currentWidthPx, currentHeightPx, currentUiScale,
                new Selection(followCurrentScreen, selectedWidthPx, selectedHeightPx, selectedUiScale));
        final int logicalW = Math.round(metrics.widthPx() / Math.max(0.5f, metrics.uiScale()));
        final int logicalH = Math.round(metrics.heightPx() / Math.max(0.5f, metrics.uiScale()));
        final String mode = followCurrentScreen ? "跟随当前屏幕" : "自定义模拟";
        if (summaryLabel != null) {
            summaryLabel.setText(String.format(
                    Locale.ROOT,
                    "%s: %dx%d @ %.2fx  ->  逻辑 %dx%d  |  1:1 像素预览 %.2fx",
                    mode, metrics.widthPx(), metrics.heightPx(), metrics.uiScale(),
                    logicalW, logicalH, metrics.pixelRenderRatio()));
        }
        if (resetCurrentButton != null) {
            resetCurrentButton.setEnabled(!followCurrentScreen);
        }
    }

    private void rebuildResolutionList() {
        final TitledPanel container = resolutionContainer;
        if (container == null) {
            return;
        }
        final float savedOffset = resolutionScroll != null ? resolutionScroll.getYOffset() : 0.0f;
        if (resolutionScroll != null) {
            container.remove(resolutionScroll);
        }
        resolutionButtons.clear();

        final ScrollPanelImpl scroll = new ScrollPanelImpl();
        scroll.setShowScrollbars(true);
        scroll.setUseMWheel(true);
        resolutionScroll = scroll;

        final float rowWidth = resolutionInnerWidth - 14.0f;
        UIComponent previous = null;
        float contentHeight = 4.0f;

        for (int i = 0; i < resolutions.size(); i++) {
            final ResolutionOption option = resolutions.get(i);
            final boolean selected = option.widthPx() == selectedWidthPx && option.heightPx() == selectedHeightPx;
            final String title = option.currentScreen() ? option.label() + " [当前屏幕]" : option.label();
            final OptionRow row = createOptionRow(rowWidth, title, option.note(), selected, (i & 1) == 0);
            resolutionButtons.put(row.actionButton(), option);
            if (previous == null) {
                scroll.add(row).inTL(2.0f, 4.0f);
            } else {
                scroll.add(row).belowLeft(previous, ROW_GAP);
            }
            previous = row;
            contentHeight += ROW_HEIGHT + ROW_GAP;
        }

        contentHeight += 6.0f;
        container.add(scroll).inTL(5.0f, container.getTitleHeight() + 4.0f);
        scroll.setSize(resolutionInnerWidth, resolutionInnerHeight);
        scroll.setContentSize(resolutionInnerWidth, Math.max(resolutionInnerHeight, contentHeight));
        if (savedOffset > 0.0f) {
            scroll.setYOffset(Math.min(savedOffset, Math.max(0.0f, contentHeight - resolutionInnerHeight)));
            scroll.clampOffset();
        }
        scroll.pack();
    }

    private void rebuildScaleList() {
        final TitledPanel container = scaleContainer;
        if (container == null) {
            return;
        }
        final float savedOffset = scaleScroll != null ? scaleScroll.getYOffset() : 0.0f;
        if (scaleScroll != null) {
            container.remove(scaleScroll);
        }
        scaleButtons.clear();

        final ScrollPanelImpl scroll = new ScrollPanelImpl();
        scroll.setShowScrollbars(true);
        scroll.setUseMWheel(true);
        scaleScroll = scroll;

        final float rowWidth = scaleInnerWidth - 14.0f;
        UIComponent previous = null;
        float contentHeight = 4.0f;

        for (int i = 0; i < scales.size(); i++) {
            final ScaleOption option = scales.get(i);
            final boolean selected = Math.abs(option.scale() - selectedUiScale) < 0.01f;
            final int logicalW = Math.round(selectedWidthPx / option.scale());
            final int logicalH = Math.round(selectedHeightPx / option.scale());
            final String title = option.currentScreen() ? option.label() + " [当前]" : option.label();
            final String subtitle = option.currentScreen()
                    ? "逻辑 " + logicalW + "x" + logicalH + " | 当前缩放"
                    : "逻辑 " + logicalW + "x" + logicalH + " | " + option.note();
            final OptionRow row = createOptionRow(rowWidth, title, subtitle, selected, (i & 1) == 0);
            scaleButtons.put(row.actionButton(), option);
            if (previous == null) {
                scroll.add(row).inTL(2.0f, 4.0f);
            } else {
                scroll.add(row).belowLeft(previous, ROW_GAP);
            }
            previous = row;
            contentHeight += ROW_HEIGHT + ROW_GAP;
        }

        contentHeight += 6.0f;
        container.add(scroll).inTL(5.0f, container.getTitleHeight() + 4.0f);
        scroll.setSize(scaleInnerWidth, scaleInnerHeight);
        scroll.setContentSize(scaleInnerWidth, Math.max(scaleInnerHeight, contentHeight));
        if (savedOffset > 0.0f) {
            scroll.setYOffset(Math.min(savedOffset, Math.max(0.0f, contentHeight - scaleInnerHeight)));
            scroll.clampOffset();
        }
        scroll.pack();
    }

    private OptionRow createOptionRow(final float rowWidth,
                                      final String title,
                                      final String subtitle,
                                      final boolean selected,
                                      final boolean shaded) {
        final float buttonWidth = 64.0f;
        final float textWidth = Math.max(100.0f, rowWidth - buttonWidth - 20.0f);

        final LabelImpl titleLabel = createLabel(
                title,
                Fonts.DEFAULT_SMALL,
                selected ? UISettingsColors.yellowTextColor : UISettingsColors.standardTextColor,
                Alignment.TL,
                textWidth,
                18.0f
        );
        final LabelImpl subLabel = createLabel(
                subtitle,
                Fonts.DEFAULT_SMALL,
                UISettingsColors.textGrayColor,
                Alignment.TL,
                textWidth,
                16.0f
        );

        final Button button = UIElementFactory.createTextButton(selected ? "当前" : "选择", Fonts.ORBITRON_12, this);
        button.setEnabled(!selected);

        final OptionRow row = new OptionRow(rowWidth, ROW_HEIGHT, shaded, selected, button);
        row.add(titleLabel).inTL(8.0f, 4.0f);
        row.add(subLabel).inTL(8.0f, 22.0f);
        row.add(button).setSize(buttonWidth, 22.0f).inRMid(6.0f);
        return row;
    }

    private static LabelImpl createLabel(final String text,
                                         final String font,
                                         final Color color,
                                         final Alignment alignment,
                                         final float width,
                                         final float height) {
        final LabelImpl label = new LabelImpl(text, font);
        label.setColor(color);
        label.setAlignment(alignment);
        label.setSize(width, height);
        label.getRenderer().setBorderEnabled(true);
        return label;
    }

    @Override
    public void actionPerformed(final @Nullable Object event, final @Nullable Object source) {
        if (source == cancelButton) {
            dismiss(1);
            return;
        }
        if (source == resetCurrentButton) {
            followCurrentScreen = true;
            selectedWidthPx = currentWidthPx;
            selectedHeightPx = currentHeightPx;
            selectedUiScale = currentUiScale;
            refreshListsAndSummary();
            return;
        }
        if (source == confirmButton) {
            final Selection selection = new Selection(
                    followCurrentScreen, selectedWidthPx, selectedHeightPx, selectedUiScale);
            if (onConfirm != null) {
                onConfirm.accept(selection);
            }
            dismiss(0);
            return;
        }
        if (source instanceof Button button) {
            final ResolutionOption chosenRes = resolutionButtons.get(button);
            if (chosenRes != null) {
                selectedWidthPx = chosenRes.widthPx();
                selectedHeightPx = chosenRes.heightPx();
                followCurrentScreen = isMatchingCurrentScreen();
                refreshListsAndSummary();
                return;
            }
            final ScaleOption chosenScale = scaleButtons.get(button);
            if (chosenScale != null) {
                selectedUiScale = chosenScale.scale();
                followCurrentScreen = isMatchingCurrentScreen();
                refreshListsAndSummary();
                return;
            }
        }
        super.actionPerformed(event, source);
    }

    private boolean isMatchingCurrentScreen() {
        return selectedWidthPx == currentWidthPx
                && selectedHeightPx == currentHeightPx
                && Math.abs(selectedUiScale - currentUiScale) < 0.01f;
    }

    private static final class OptionRow extends Panel {

        private final boolean shaded;
        private final boolean selected;
        private final Button  actionButton;

        OptionRow(final float width,
                  final float height,
                  final boolean shaded,
                  final boolean selected,
                  final Button actionButton) {
            this.shaded = shaded;
            this.selected = selected;
            this.actionButton = actionButton;
            setSize(width, height);
        }

        Button actionButton() {
            return actionButton;
        }

        @Override
        protected void renderImpl(final float alphaMult) {
            if (selected) {
                ShapeRenderer.drawRectOnWidget(getPosition(), UISettingsColors.buttonBg, alphaMult * 0.45f);
            } else if (shaded) {
                ShapeRenderer.drawRectOnWidget(getPosition(), UISettingsColors.standardGridColor, alphaMult * 0.45f);
            }
            super.renderImpl(alphaMult);
        }

    }

}

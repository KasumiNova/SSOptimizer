package github.kasuminova.ssoptimizer.common.ui.settings;

import com.fs.starfarer.UISettingsColors;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.Fonts;
import com.fs.starfarer.ui.LabelImpl;
import com.fs.starfarer.ui.Panel;
import com.fs.starfarer.ui.TooltipComponent;
import com.fs.starfarer.ui.UIComponentBase;
import com.fs.starfarer.ui.impl.StandardTooltipV2;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 为设置面板控件挂载原版 {@link StandardTooltipV2} 悬浮提示：
 * 零延迟即时显示、展示时播放原版 UI 悬浮音效，并固定显示在对应选项行的正下方（底部空间不足时自动翻至上方）。
 */
final class SettingsTooltips {

    private static final Logger LOGGER = Logger.getLogger(SettingsTooltips.class);

    private static final String HOVER_SOUND_ID       = "ui_button_mouseover";
    private static final long   SOUND_COOLDOWN_NANOS = 45_000_000L;

    private static final float PAD_X        = 12.0f;
    private static final float PAD_Y        = 9.0f;
    private static final float VERTICAL_GAP = 4.0f;

    private static final float SCREEN_BOTTOM_MARGIN = 40.0f;

    private static long lastSoundNanos;

    private SettingsTooltips() {
    }

    static void attachBelow(final @Nullable UIComponentBase target,
                            final @Nullable String description,
                            final float contentWidth,
                            final boolean playHoverSound) {
        if (target == null || description == null || description.isBlank()) {
            return;
        }
        final Panel contentPanel = new Panel();
        final CompactTextTooltip tooltip = new CompactTextTooltip(
                target, contentPanel, description, Math.max(240.0f, contentWidth), playHoverSound);
        target.setTooltip(0.0f, tooltip);
        // UIComponentBase.setTooltip 内部会覆盖为全局延迟，必须在注册后显式归零以实现即时弹出。
        final TooltipComponent logic = target.getTooltipLogic();
        if (logic != null) {
            logic.setDelay(0.0f);
        }
    }

    private static void playHoverSoundIfReady() {
        final long now = System.nanoTime();
        if (now - lastSoundNanos < SOUND_COOLDOWN_NANOS) {
            return;
        }
        lastSoundNanos = now;
        try {
            final SoundPlayerAPI soundPlayer = Global.getSoundPlayer();
            if (soundPlayer != null) {
                soundPlayer.playUISound(HOVER_SOUND_ID, 1.0f, 1.0f);
            }
        } catch (final LinkageError | RuntimeException e) {
            LOGGER.debug("[SSOptimizer] 播放设置项悬浮音效失败: " + e.getMessage());
        }
    }

    private static final class CompactTextTooltip extends StandardTooltipV2 {

        private final UIComponentBase target;
        private final Panel           contentPanel;
        private final String          description;
        private final float           contentWidth;
        private final boolean         playHoverSound;

        CompactTextTooltip(final UIComponentBase target,
                           final Panel contentPanel,
                           final String description,
                           final float contentWidth,
                           final boolean playHoverSound) {
            super(contentPanel, new Panel());
            this.target = target;
            this.contentPanel = contentPanel;
            this.description = description;
            this.contentWidth = contentWidth;
            this.playHoverSound = playHoverSound;
            setOuterPadX(4.0f);
            setOuterPadY(4.0f);
        }

        @Override
        public void beforeShown() {
            super.beforeShown();
            contentPanel.clearChildren();
            final float textWidth = Math.max(160.0f, contentWidth - PAD_X * 2.0f);

            final LabelImpl bodyLabel = new LabelImpl(description, Fonts.DEFAULT_SMALL);
            bodyLabel.setColor(UISettingsColors.standardTextColor);
            bodyLabel.setAlignment(Alignment.TL);
            bodyLabel.getRenderer().setBorderEnabled(true);
            bodyLabel.autoSizeToWidth(textWidth);
            final float bodyH = Math.max(18.0f, (float) Math.ceil(bodyLabel.getHeight()) + 2.0f);
            bodyLabel.setSize(textWidth, bodyH);
            contentPanel.add(bodyLabel).inTL(PAD_X, PAD_Y);

            contentPanel.setSize(contentWidth, bodyH + PAD_Y * 2.0f);
            contentPanel.pack();
            updateSize();

            // 固定左对齐在当前选项行正下方；底部空间不足时翻转至该行正上方。
            final float tooltipHeight = getPosition().getHeight();
            final float rowBottomY = target.getPosition().getY();
            final float rowHeight = target.getPosition().getHeight();
            final float offsetY = (rowBottomY - VERTICAL_GAP - tooltipHeight >= SCREEN_BOTTOM_MARGIN)
                    ? -(tooltipHeight + VERTICAL_GAP)
                    : (rowHeight + VERTICAL_GAP);
            target.setTooltipPositionRelativeToAnchor(0.0f, offsetY, target);
        }

        @Override
        public void notifyShown() {
            super.notifyShown();
            if (playHoverSound) {
                playHoverSoundIfReady();
            }
        }

    }

}

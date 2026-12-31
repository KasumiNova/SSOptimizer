package github.kasuminova.ssoptimizer.common.ui.settings;

import com.fs.starfarer.UISettingsColors;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.Fonts;
import com.fs.starfarer.ui.LabelImpl;
import com.fs.starfarer.ui.Panel;
import com.fs.starfarer.ui.TooltipComponent;
import com.fs.starfarer.ui.UIComponent;
import com.fs.starfarer.ui.UIComponentBase;
import com.fs.starfarer.ui.impl.StandardTooltipV2;
import org.apache.log4j.Logger;

/**
 * 为设置面板控件挂载原版 {@link StandardTooltipV2} 悬浮提示：
 * 零延迟即时显示、展示时播放原版 UI 悬浮音效，并支持固定到指定锚点位置。
 */
final class SettingsTooltips {
    private static final Logger LOGGER = Logger.getLogger(SettingsTooltips.class);
    private static final String HOVER_SOUND_ID = "ui_button_mouseover";
    private static final long SOUND_COOLDOWN_NANOS = 45_000_000L;
    private static final float PAD_X = 12.0f;
    private static final float PAD_Y = 9.0f;
    private static final float TITLE_BODY_GAP = 5.0f;

    private static long lastSoundNanos;

    private SettingsTooltips() {
    }

    static void attach(final UIComponentBase target,
                       final String title,
                       final String description,
                       final UIComponent anchor,
                       final float offsetX,
                       final float offsetY,
                       final float contentWidth,
                       final boolean playHoverSound) {
        if (target == null || description == null || description.isBlank()) {
            return;
        }
        final Panel contentPanel = new Panel();
        final CompactTextTooltip tooltip = new CompactTextTooltip(
                contentPanel, title, description, Math.max(240.0f, contentWidth), playHoverSound);
        target.setTooltip(0.0f, tooltip);
        // UIComponentBase.setTooltip 内部会覆盖为全局延迟，必须在注册后显式归零以实现即时弹出。
        final TooltipComponent logic = target.getTooltipLogic();
        if (logic != null) {
            logic.setDelay(0.0f);
        }
        if (anchor != null) {
            target.setTooltipPositionRelativeToAnchor(offsetX, offsetY, anchor);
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
        private final Panel contentPanel;
        private final String title;
        private final String description;
        private final float contentWidth;
        private final boolean playHoverSound;

        CompactTextTooltip(final Panel contentPanel,
                           final String title,
                           final String description,
                           final float contentWidth,
                           final boolean playHoverSound) {
            super(contentPanel, new Panel());
            this.contentPanel = contentPanel;
            this.title = title;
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
            float cursorY = PAD_Y;

            if (title != null && !title.isBlank()) {
                final LabelImpl titleLabel = new LabelImpl(title, Fonts.DEFAULT_SMALL);
                titleLabel.setColor(UISettingsColors.buttonText);
                titleLabel.setAlignment(Alignment.TL);
                titleLabel.getRenderer().setBorderEnabled(true);
                titleLabel.autoSizeToWidth(textWidth);
                final float titleH = Math.max(18.0f, (float) Math.ceil(titleLabel.getHeight()) + 2.0f);
                titleLabel.setSize(textWidth, titleH);
                contentPanel.add(titleLabel).inTL(PAD_X, cursorY);
                cursorY += titleH + TITLE_BODY_GAP;
            }

            final LabelImpl bodyLabel = new LabelImpl(description, Fonts.DEFAULT_SMALL);
            bodyLabel.setColor(UISettingsColors.standardTextColor);
            bodyLabel.setAlignment(Alignment.TL);
            bodyLabel.getRenderer().setBorderEnabled(true);
            bodyLabel.autoSizeToWidth(textWidth);
            final float bodyH = Math.max(18.0f, (float) Math.ceil(bodyLabel.getHeight()) + 2.0f);
            bodyLabel.setSize(textWidth, bodyH);
            contentPanel.add(bodyLabel).inTL(PAD_X, cursorY);
            cursorY += bodyH + PAD_Y;

            contentPanel.setSize(contentWidth, cursorY);
            contentPanel.pack();
            updateSize();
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

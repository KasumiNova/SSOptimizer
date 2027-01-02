package github.kasuminova.sectorbench.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import com.fs.starfarer.api.ui.Fonts;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import github.kasuminova.sectorbench.metrics.LoadSchedule;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;

import java.awt.Color;

public final class BenchmarkHudOverlay {

    private static final float PANEL_WIDTH  = 445f;
    private static final float PANEL_HEIGHT = 178f;
    private static final float MARGIN_RIGHT = 64f;
    private static final float MARGIN_TOP   = 16f;
    private static final float PAD_X        = 12f;
    private static final float PAD_Y        = 8f;
    private static final float BAR_HEIGHT   = 7f;

    private static final Color COLOR_TITLE = new Color(115, 225, 255);
    private static final Color COLOR_TEXT  = new Color(225, 240, 248);
    private static final Color COLOR_MUTED = new Color(155, 185, 200);
    private static final Color COLOR_WARN  = new Color(255, 195, 75);
    private static final Color COLOR_DONE  = new Color(120, 245, 165);

    private record HudElements(
            CustomPanelAPI rootPanel,
            LabelAPI titleLabel,
            LabelAPI phaseLabel,
            LabelAPI fpsLabel,
            LabelAPI dpLabel,
            LabelAPI entityLabel,
            LabelAPI resourceLabel,
            LabelAPI footerLabel
    ) {
    }

    private @Nullable HudElements hudElements;

    private LoadSchedule.Phase currentPhase = LoadSchedule.Phase.WARMUP;

    private float progressRatio;
    private float lastScreenWidth  = -1f;
    private float lastScreenHeight = -1f;

    public void updateLines(LoadSchedule.Phase phase,
                            float progressRatio,
                            String title,
                            String phaseText,
                            String fpsText,
                            String dpText,
                            String entityText,
                            String resourceText,
                            String footerText,
                            boolean footerWarning,
                            boolean finished) {
        this.currentPhase = phase;
        this.progressRatio = Math.max(0f, Math.min(1f, progressRatio));
        HudElements ui = ensureInitialized();

        ui.titleLabel().setText(title);
        ui.phaseLabel().setText(phaseText);
        ui.fpsLabel().setText(fpsText);
        ui.dpLabel().setText(dpText);
        ui.entityLabel().setText(entityText);
        ui.resourceLabel().setText(resourceText);
        ui.footerLabel().setText(footerText);

        if (finished) {
            ui.footerLabel().setColor(COLOR_DONE);
        } else if (footerWarning) {
            ui.footerLabel().setColor(COLOR_WARN);
        } else {
            ui.footerLabel().setColor(COLOR_MUTED);
        }
    }

    public void render() {
        HudElements ui = ensureInitialized();
        float screenWidth = Global.getSettings().getScreenWidth();
        float screenHeight = Global.getSettings().getScreenHeight();
        float x = Math.max(12f, screenWidth - PANEL_WIDTH - MARGIN_RIGHT);
        float y = Math.max(12f, screenHeight - PANEL_HEIGHT - MARGIN_TOP);
        if (Math.abs(screenWidth - lastScreenWidth) > 0.5f || Math.abs(screenHeight - lastScreenHeight) > 0.5f) {
            ui.rootPanel().getPosition().setSize(PANEL_WIDTH, PANEL_HEIGHT).setLocation(x, y);
            lastScreenWidth = screenWidth;
            lastScreenHeight = screenHeight;
        }

        drawBackdropAndBar(x, y);
        ui.rootPanel().render(1f);
    }

    private HudElements ensureInitialized() {
        HudElements existing = hudElements;
        if (existing != null) {
            return existing;
        }
        float screenWidth = Global.getSettings().getScreenWidth();
        float screenHeight = Global.getSettings().getScreenHeight();
        float x = Math.max(12f, screenWidth - PANEL_WIDTH - MARGIN_RIGHT);
        float y = Math.max(12f, screenHeight - PANEL_HEIGHT - MARGIN_TOP);
        lastScreenWidth = screenWidth;
        lastScreenHeight = screenHeight;

        CustomPanelAPI rootPanel = Global.getSettings().createCustom(PANEL_WIDTH, PANEL_HEIGHT, null);
        rootPanel.getPosition().setSize(PANEL_WIDTH, PANEL_HEIGHT).setLocation(x, y);

        TooltipMakerAPI tooltip = rootPanel.createUIElement(PANEL_WIDTH - PAD_X * 2f, PANEL_HEIGHT - PAD_Y * 2f, false);
        tooltip.setParaFont(Fonts.DEFAULT_SMALL);

        LabelAPI titleLabel = tooltip.addPara("SectorBench", COLOR_TITLE, 0f);
        LabelAPI phaseLabel = tooltip.addPara("初始化中...", COLOR_TEXT, 4f);
        // 留出进度条绘制槽位的垂直间距。
        LabelAPI fpsLabel = tooltip.addPara("FPS: --", COLOR_TEXT, 16f);
        LabelAPI dpLabel = tooltip.addPara("DP: --", COLOR_TEXT, 4f);
        LabelAPI entityLabel = tooltip.addPara("实体: --", COLOR_TEXT, 4f);
        LabelAPI resourceLabel = tooltip.addPara("资源: --", COLOR_MUTED, 4f);
        LabelAPI footerLabel = tooltip.addPara("快捷键: [ / ] 缩放  C 镜头  F9 提前导出", COLOR_MUTED, 6f);

        rootPanel.addUIElement(tooltip).inTL(PAD_X, PAD_Y);
        HudElements created = new HudElements(
                rootPanel, titleLabel, phaseLabel, fpsLabel, dpLabel, entityLabel, resourceLabel, footerLabel);
        hudElements = created;
        return created;
    }

    private void drawBackdropAndBar(float x, float y) {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_LINE_BIT | GL11.GL_CURRENT_BIT);
        try {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

            GL11.glColor4f(0.03f, 0.08f, 0.13f, 0.80f);
            drawQuad(x, y, PANEL_WIDTH, PANEL_HEIGHT);

            GL11.glLineWidth(1.5f);
            GL11.glColor4f(0.28f, 0.78f, 0.94f, 0.75f);
            GL11.glBegin(GL11.GL_LINE_LOOP);
            GL11.glVertex2f(x, y);
            GL11.glVertex2f(x + PANEL_WIDTH, y);
            GL11.glVertex2f(x + PANEL_WIDTH, y + PANEL_HEIGHT);
            GL11.glVertex2f(x, y + PANEL_HEIGHT);
            GL11.glEnd();

            // 进度条槽位位于第二行与第三行文字之间。
            float barX = x + PAD_X;
            float barWidth = PANEL_WIDTH - PAD_X * 2f;
            float barY = y + PANEL_HEIGHT - 54f;

            GL11.glColor4f(0.10f, 0.22f, 0.30f, 0.90f);
            drawQuad(barX, barY, barWidth, BAR_HEIGHT);

            if (currentPhase == LoadSchedule.Phase.FINISHED) {
                GL11.glColor4f(0.35f, 0.92f, 0.56f, 0.95f);
            } else if (currentPhase == LoadSchedule.Phase.WARMUP) {
                GL11.glColor4f(0.95f, 0.72f, 0.24f, 0.95f);
            } else {
                GL11.glColor4f(0.28f, 0.84f, 0.98f, 0.95f);
            }
            if (progressRatio > 0.001f) {
                drawQuad(barX, barY, barWidth * progressRatio, BAR_HEIGHT);
            }
        } finally {
            GL11.glPopAttrib();
        }
    }

    private static void drawQuad(float x, float y, float w, float h) {
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x + w, y);
        GL11.glVertex2f(x + w, y + h);
        GL11.glVertex2f(x, y + h);
        GL11.glEnd();
    }

}

package github.kasuminova.ssoptimizer.common.render.engine;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import com.fs.graphics.util.RenderStateUtils;
import com.fs.starfarer.combat.entities.Engine.EngineGlowType;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.render.list.RetainedListManager;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CollectedBatch;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.FrameInput;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.GlowGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.SlotInput;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripInstance;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;
import github.kasuminova.ssoptimizer.mixin.render.accessor.EngineOwnerAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.EngineSlotAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.EngineStateAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShipAccessor;
import org.apache.log4j.Logger;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;

public final class EngineBatch {
    private static final Logger LOGGER = Logger.getLogger(EngineBatch.class);
    private static final EngineBatch INSTANCE = new EngineBatch();
    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_BLEND = 0x0BE2;
    private static final int GL_SRC_ALPHA = 0x0302;
    private static final int GL_ONE = 1;

    private final boolean enabled;
    private volatile boolean buildingListLogged;
    private volatile boolean firstBatchLogged;

    private EngineBatch() {
        boolean enable = ShipEngineRenderToggle.isEnabled();
        this.enabled = enable;
        if (enable && RenderThreadMode.isEnabled()) {
            LOGGER.debug("[SSOptimizer] 渲染线程分离模式：引擎合批走渲染队列批处理通道");
        }
    }

    public static EngineBatch getInstance() {
        return INSTANCE;
    }

    public boolean tryRender(EngineBridge engine, float alphaScale) {
        if (!enabled || !RenderThreadMode.isEnabled()) {
            return false;
        }
        if (RetainedListManager.isRecordingList()) {
            if (!buildingListLogged) {
                buildingListLogged = true;
                LOGGER.debug("[SSOptimizer] 检测到软件列表捕获，引擎渲染交回流式路径执行");
            }
            return false;
        }
        if (!GlDispatch.canSubmitOwnedDraw()) {
            return false;
        }
        renderQueuedNative(engine, alphaScale);
        return true;
    }

    private void renderQueuedNative(EngineBridge engine, float alphaScale) {
        CollectedBatch batch = captureAndEncodeFrozen(engine, alphaScale);
        github.kasuminova.flare2d.bridge.opengl.mirror.GL11.glEnable(GL_TEXTURE_2D);
        github.kasuminova.flare2d.bridge.opengl.mirror.GL11.glEnable(GL_BLEND);
        github.kasuminova.flare2d.bridge.opengl.mirror.GL11.glBlendFunc(GL_SRC_ALPHA, GL_ONE);
        if (batch != null && !batch.isEmpty()) {
            logBatchStats(batch);
            if (!EngineNativeExecutor.INSTANCE.trySubmitModernSegment(batch)) {
                GlDispatch.submit(new EngineNativeRenderCommand(batch));
            }
        }
    }

    void logBatchStats(CollectedBatch batch) {
        if (firstBatchLogged || batch.isEmpty()) {
            return;
        }
        firstBatchLogged = true;
        int stripCount = 0;
        for (StripGroup group : batch.strips) {
            stripCount += group.instances().size();
        }
        int coreCount = 0;
        for (CoreGroup group : batch.cores) {
            coreCount += group.instances().size();
        }
        int glowCount = 0;
        for (GlowGroup group : batch.glows) {
            glowCount += group.instances().size();
        }

        String sample = "无条带样本";
        if (!batch.strips.isEmpty() && !batch.strips.get(0).instances().isEmpty()) {
            StripInstance s = batch.strips.get(0).instances().get(0);
            sample = String.format(
                    "样本[pos=(%.1f,%.1f) len=%.2f halfW=%.2f alphaMid=%d tex=%d]",
                    s.posX(), s.posY(), s.stripLength(), s.halfWidth(), s.alphaMid(), s.textureId());
        }
        LOGGER.debug(String.format(
                "[SSOptimizer] 引擎合批首批次：strips=%d cores=%d glows=%d %s",
                stripCount, coreCount, glowCount, sample));
    }

    private CollectedBatch captureAndEncodeFrozen(EngineBridge engine, float alphaScale) {
        EngineOwnerAccessor owner = (EngineOwnerAccessor) engine.ssoptimizer$getOwner();
        List<EngineSlot> engineSlots = owner.ssoptimizer$getEngineLocations();
        boolean fighter = owner.ssoptimizer$isFighter();

        boolean omegaMode = !engineSlots.isEmpty()
                && ((EngineSlotAccessor) engineSlots.get(0)).ssoptimizer$isOmegaMode();
        boolean withSpread = engineSlots.isEmpty()
                || ((EngineSlotAccessor) engineSlots.get(0)).ssoptimizer$isWithSpread();

        TextureObject primaryGlow = engine.ssoptimizer$getPrimaryGlowTexture();
        TextureObject secondaryGlow = engine.ssoptimizer$getSecondaryGlowTexture();
        TextureObject flame = engine.ssoptimizer$getFlameTexture();
        Sprite glowSprite = engine.ssoptimizer$getGlowSprite();
        TextureObject glowTexture = glowSprite == null ? null : glowSprite.getTexture();

        FrameInput frame = new FrameInput(
                alphaScale,
                owner.ssoptimizer$getAngularVelocity(),
                omegaMode,
                withSpread,
                fighter,
                owner.ssoptimizer$isMissile(),
                engine.ssoptimizer$isBoostedFlameMode(),
                engine.ssoptimizer$getPrimaryFader().getBrightness(),
                engine.ssoptimizer$getSecondaryFader().getBrightness(),
                engine.ssoptimizer$getLengthShifter().isShifted()
                        || engine.ssoptimizer$getWidthShifter().isShifted()
                        || engine.ssoptimizer$getGlowShifter().isShifted(),
                engine.ssoptimizer$getLengthShifter().getCurr(),
                engine.ssoptimizer$getWidthShifter().getCurr(),
                engine.ssoptimizer$getGlowShifter().getCurr(),
                primaryGlow == null ? -1 : primaryGlow.getTextureId(),
                secondaryGlow == null ? -1 : secondaryGlow.getTextureId(),
                flame == null ? -1 : flame.getTextureId(),
                glowTexture == null ? -1 : glowTexture.getTextureId(),
                glowTexture == null ? 1.0f : glowTexture.getUScale(),
                glowTexture == null ? 1.0f : glowTexture.getVScale());

        List<SlotInput> slots = new ArrayList<>(engineSlots.size());
        float facing = owner.ssoptimizer$getFacing();
        for (EngineSlot slot : engineSlots) {
            EngineSlotAccessor slotAccessor = (EngineSlotAccessor) slot;
            EngineStateAccessor state = (EngineStateAccessor) engine.ssoptimizer$getState(slot);

            float flameLevel = state.ssoptimizer$getFlameLevel();
            float adjustedLevel = flameLevel;
            if (slotAccessor.ssoptimizer$isSystemActivated()
                    && engine.ssoptimizer$getOwner() instanceof ShipAccessor ship) {
                if (!engine.ssoptimizer$isSystemActivatedRenderingEnabled()) {
                    continue;
                }
                flameLevel *= engine.ssoptimizer$getLengthShifter()
                        .getShiftProgress(ship.ssoptimizer$getSystem());
                if (flameLevel < 0.25f) {
                    adjustedLevel = 0.0f;
                } else {
                    adjustedLevel = (flameLevel - 0.25f) / 0.75f;
                }
            }
            if (flameLevel == 0.0f) {
                continue;
            }

            Color color = slotAccessor.ssoptimizer$getColor();
            if (engine.ssoptimizer$getColorShifter().isShifted()) {
                color = RenderStateUtils.blendColors(color,
                        engine.ssoptimizer$getColorShifter().getCurrForBase(color),
                        engine.ssoptimizer$getColorShiftFraction());
            }
            Color glowColor = null;
            Color alternate = slotAccessor.ssoptimizer$getGlowAlternateColor();
            if (alternate != null) {
                glowColor = alternate;
                if (engine.ssoptimizer$getColorShifter().isShifted()) {
                    glowColor = RenderStateUtils.blendColors(alternate,
                            engine.ssoptimizer$getColorShifter().getCurrForBase(alternate),
                            engine.ssoptimizer$getColorShiftFraction());
                }
            }

            Vector2f position = slotAccessor.ssoptimizer$computePosition(new Vector2f(), facing);
            slots.add(new SlotInput(
                    flameLevel, adjustedLevel,
                    state.ssoptimizer$getTexU(), state.ssoptimizer$getCoreRotation(),
                    state.ssoptimizer$getSpread(),
                    position.x, position.y,
                    slotAccessor.ssoptimizer$computeMidArcAngle(facing),
                    slotAccessor.ssoptimizer$getMaxSpread(),
                    slotAccessor.ssoptimizer$getLength(), slotAccessor.ssoptimizer$getWidth(),
                    snapshotColor(color), glowColor == null ? null : snapshotColor(glowColor),
                    slotAccessor.ssoptimizer$getGlowSizeMult(),
                    slotAccessor.ssoptimizer$getGlowType() == EngineGlowType.PRIMARY));
        }
        if (slots.isEmpty()) {
            return null;
        }
        CollectedBatch batch = new CollectedBatch();
        EngineInstanceCollector.collect(frame, slots, batch);
        return batch;
    }

    private static Color snapshotColor(Color color) {
        return color.getClass() == Color.class ? color
                : new Color(color.getRed(), color.getGreen(), color.getBlue(), color.getAlpha());
    }
}

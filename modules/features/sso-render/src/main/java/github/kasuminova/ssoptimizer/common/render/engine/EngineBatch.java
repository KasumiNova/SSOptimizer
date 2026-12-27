package github.kasuminova.ssoptimizer.common.render.engine;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import com.fs.graphics.util.RenderStateUtils;
import com.fs.starfarer.combat.entities.Engine.EngineGlowType;
import com.fs.starfarer.loading.specs.EngineSlot;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.entity.ModernRenderOutcome;
import github.kasuminova.ssoptimizer.common.render.entity.ModernSpriteGeometry;
import github.kasuminova.ssoptimizer.common.render.list.RetainedListManager;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CollectedBatch;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CoreGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.FrameInput;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.GlowGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.SlotInput;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripGroup;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.StripInstance;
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
    private static final ThreadLocal<EngineScratch> SCRATCH = ThreadLocal.withInitial(EngineScratch::new);

    private static final class EngineScratch {
        final ArrayList<SlotInput> slots = new ArrayList<>(16);
        final CollectedBatch batch = new CollectedBatch();
        final Vector2f posVec = new Vector2f();

        void clear() {
            slots.clear();
            batch.clear();
        }
    }

    private final boolean enabled;
    private volatile boolean buildingListLogged;
    private volatile boolean firstBatchLogged;

    private EngineBatch() {
        boolean enable = ShipEngineRenderToggle.isEnabled();
        this.enabled = enable;
        if (enable) {
            LOGGER.debug("[SSOptimizer] 引擎合批已启用，走渲染队列批处理通道");
        }
    }

    public static EngineBatch getInstance() {
        return INSTANCE;
    }

    public boolean tryRender(EngineBridge engine, float alphaScale) {
        if (!enabled) {
            return false;
        }
        if (RetainedListManager.isRecordingList()) {
            if (!buildingListLogged) {
                buildingListLogged = true;
                LOGGER.debug("[SSOptimizer] 检测到软件列表捕获，引擎渲染交回流式路径执行");
            }
            return false;
        }
        if (!GlDispatch.canSubmitOwnedDraw() || !EngineNativeExecutor.INSTANCE.canBeginRecording()) {
            return false;
        }
        BridgeSupport.recordLegacyTextureBlend(true, true, BlendFactor.SRC_ALPHA, BlendFactor.ONE, null);
        final BlendMode blend = BridgeSupport.resolveRecordingBlendMode(true);
        if (blend == null) {
            return false;
        }
        CollectedBatch batch = captureAndEncodeFrozen(engine, alphaScale);
        if (batch != null && !batch.isEmpty()) {
            logBatchStats(batch);
            EngineNativeExecutor.INSTANCE.submitBatch(batch, blend);
        }
        return true;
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

    /**
     * 线程安全只读入口：在工作线程将引擎尾焰以世界坐标直接编码进 {@code encoder}。
     * 仅读取已驻留纹理句柄，遇到冷纹理时返回 {@link ModernRenderOutcome#NEEDS_MAIN_FALLBACK}。
     */
    public ModernRenderOutcome tryEncodeWorldSpace(final EngineBridge engine,
                                                   final float alphaScale,
                                                   final float originX,
                                                   final float originY,
                                                   final long readyTexGen,
                                                   final CommandEncoder encoder) {
        if (!enabled || engine == null || alphaScale <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final EngineOwnerAccessor owner = (EngineOwnerAccessor) engine.ssoptimizer$getOwner();
        final List<EngineSlot> engineSlots = owner.ssoptimizer$getEngineLocations();
        if (engineSlots == null || engineSlots.isEmpty()) {
            return ModernRenderOutcome.SKIPPED;
        }
        final TextureObject primaryGlow = engine.ssoptimizer$getPrimaryGlowTexture();
        final TextureObject secondaryGlow = engine.ssoptimizer$getSecondaryGlowTexture();
        final TextureObject flame = engine.ssoptimizer$getFlameTexture();
        final Sprite glowSprite = engine.ssoptimizer$getGlowSprite();
        final TextureObject glowTexture = glowSprite == null ? null : glowSprite.getTexture();

        final int primaryId = peekEngineTexture(primaryGlow, readyTexGen);
        final int secondaryId = peekEngineTexture(secondaryGlow, readyTexGen);
        final int flameId = peekEngineTexture(flame, readyTexGen);
        final int glowId = peekEngineTexture(glowTexture, readyTexGen);
        if (primaryId == -2 || secondaryId == -2 || flameId == -2 || glowId == -2) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }

        final EngineScratch scratch = SCRATCH.get();
        scratch.clear();
        try {
            final CollectedBatch batch = collectBatch(
                    engine, owner, engineSlots, alphaScale, originX, originY,
                    primaryId, secondaryId, flameId, glowId, glowTexture, scratch);
            if (batch == null || batch.isEmpty()) {
                return ModernRenderOutcome.SKIPPED;
            }
            EngineNativeExecutor.encodeBatchInto(encoder, batch, BlendMode.ADDITIVE);
            return ModernRenderOutcome.ENCODED;
        } finally {
            scratch.clear();
        }
    }

    private static int peekEngineTexture(final TextureObject tex, final long readyTexGen) {
        if (tex == null) {
            return -1;
        }
        final int id = ModernSpriteGeometry.peekRawTextureId(tex, readyTexGen);
        return id > 0 ? id : -2;
    }

    private CollectedBatch captureAndEncodeFrozen(EngineBridge engine, float alphaScale) {
        EngineOwnerAccessor owner = (EngineOwnerAccessor) engine.ssoptimizer$getOwner();
        List<EngineSlot> engineSlots = owner.ssoptimizer$getEngineLocations();
        TextureObject primaryGlow = engine.ssoptimizer$getPrimaryGlowTexture();
        TextureObject secondaryGlow = engine.ssoptimizer$getSecondaryGlowTexture();
        TextureObject flame = engine.ssoptimizer$getFlameTexture();
        Sprite glowSprite = engine.ssoptimizer$getGlowSprite();
        TextureObject glowTexture = glowSprite == null ? null : glowSprite.getTexture();
        return collectBatch(
                engine, owner, engineSlots, alphaScale, 0.0f, 0.0f,
                primaryGlow == null ? -1 : primaryGlow.getTextureId(),
                secondaryGlow == null ? -1 : secondaryGlow.getTextureId(),
                flame == null ? -1 : flame.getTextureId(),
                glowTexture == null ? -1 : glowTexture.getTextureId(),
                glowTexture,
                null);
    }

    private CollectedBatch collectBatch(final EngineBridge engine,
                                        final EngineOwnerAccessor owner,
                                        final List<EngineSlot> engineSlots,
                                        final float alphaScale,
                                        final float originX,
                                        final float originY,
                                        final int primaryGlowId,
                                        final int secondaryGlowId,
                                        final int flameId,
                                        final int glowTexId,
                                        final TextureObject glowTexture,
                                        final EngineScratch scratch) {
        boolean fighter = owner.ssoptimizer$isFighter();

        boolean omegaMode = !engineSlots.isEmpty()
                && ((EngineSlotAccessor) engineSlots.get(0)).ssoptimizer$isOmegaMode();
        boolean withSpread = engineSlots.isEmpty()
                || ((EngineSlotAccessor) engineSlots.get(0)).ssoptimizer$isWithSpread();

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
                primaryGlowId,
                secondaryGlowId,
                flameId,
                glowTexId,
                glowTexture == null ? 1.0f : glowTexture.getUScale(),
                glowTexture == null ? 1.0f : glowTexture.getVScale());

        final List<SlotInput> slots = scratch != null ? scratch.slots : new ArrayList<>(engineSlots.size());
        final Vector2f posTmp = scratch != null ? scratch.posVec : new Vector2f();
        float facing = owner.ssoptimizer$getFacing();
        for (int i = 0, n = engineSlots.size(); i < n; i++) {
            EngineSlot slot = engineSlots.get(i);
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

            posTmp.set(0.0f, 0.0f);
            Vector2f position = slotAccessor.ssoptimizer$computePosition(posTmp, facing);
            slots.add(new SlotInput(
                    flameLevel, adjustedLevel,
                    state.ssoptimizer$getTexU(), state.ssoptimizer$getCoreRotation(),
                    state.ssoptimizer$getSpread(),
                    originX + position.x, originY + position.y,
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
        CollectedBatch batch = scratch != null ? scratch.batch : new CollectedBatch();
        EngineInstanceCollector.collect(frame, slots, batch);
        return batch;
    }

    private static Color snapshotColor(Color color) {
        return color.getClass() == Color.class ? color
                : new Color(color.getRed(), color.getGreen(), color.getBlue(), color.getAlpha());
    }
}

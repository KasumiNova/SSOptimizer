package github.kasuminova.flare2d.bridge.opengl.sprite;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.flare2d.bridge.opengl.batch.LegacyFixedFunctionDraw;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDriverProfile;
import github.kasuminova.flare2d.bridge.opengl.state.RenderExecutionState;
import github.kasuminova.flare2d.bridge.opengl.runtime.GlBridgeRuntime;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import github.kasuminova.ssoptimizer.util.buffer.ResizableDirectBuffer;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 渲染线程 Sprite GPU 后端：基于 Flare2D 双域状态跟踪器、声明式管线与持久化环形流缓冲，
 * 支持 2D 仿射矩阵折叠、16 纹理槽位 Instanced Shader 以及通用 VBO + 静态 Quad EBO 回退路径。
 */
public final class ModernSpriteBackend implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(ModernSpriteBackend.class);

    public enum SessionMode {
        NONE,
        INSTANCED,
        VBO
    }

    private static final int INSTANCED_MIN_BATCH = 3;
    private static final int INSTANCE_STRIDE = 48;
    private static final int VERTEX_STRIDE = 20;
    private static final int QUAD_STRIDE = VERTEX_STRIDE * 4;
    private static final int MAX_VBO_QUADS = 16383;
    private static final int MAX_INSTANCED_BATCH = 43690;
    private static final int INITIAL_STAGING_SPRITES = 4096;
    private static final long STATS_INTERVAL_NANOS = 10_000_000_000L;

    private static final String VERTEX_SHADER_SOURCE = """
            #version 330 compatibility
            layout(location = 0) in vec2 aOrigin;
            layout(location = 1) in vec2 aAxisU;
            layout(location = 2) in vec2 aAxisV;
            layout(location = 3) in vec4 aUvRect;
            layout(location = 4) in vec4 aColor;
            layout(location = 5) in float aTexSlot;

            out vec2 vUv;
            out vec4 vColor;
            flat out int vTexSlot;

            void main() {
                float s = float((gl_VertexID >> 1) & 1);
                float t = float(gl_VertexID & 1);
                vec2 worldPos = aOrigin + s * aAxisU + t * aAxisV;
                gl_Position = gl_ModelViewProjectionMatrix * vec4(worldPos, 0.0, 1.0);
                vUv = vec2(aUvRect.x + s * aUvRect.z, aUvRect.y + t * aUvRect.w);
                vColor = aColor;
                vTexSlot = int(aTexSlot + 0.5);
            }
            """;

    private static final VertexLayout SPRITE_INSTANCE_LAYOUT = VertexLayout.builder(INSTANCE_STRIDE)
            .floatAttribute(0, 2, 0, 1)
            .floatAttribute(1, 2, 8, 1)
            .floatAttribute(2, 2, 16, 1)
            .floatAttribute(3, 4, 24, 1)
            .attribute(4, 4, GL11.GL_UNSIGNED_BYTE, true, 40, 1)
            .floatAttribute(5, 1, 44, 1)
            .build();

    private static final BlendMode BLEND_ALPHA_INHERIT_EQ =
            BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    private static final BlendMode BLEND_ADDITIVE_INHERIT_EQ =
            BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE);

    private final boolean instancedConfigured = GlBridgeRuntime.isSpriteInstancedEnabled();

    private final FlareGlHost host;

    private final AtomicInteger contextEpoch = new AtomicInteger(1);
    private int initializedContextEpoch;

    private final SpriteMatrixStack matrixStack = new SpriteMatrixStack();
    private final SpriteBatchPlanner.PlanResult planResult = new SpriteBatchPlanner.PlanResult();
    private final float[] basisScratch = new float[6];
    private final int[] texSlotScratch = new int[SpriteBatchPlanner.MAX_TEXTURE_SLOTS];
    private final FloatBuffer matrixUploadBuf = DirectBufferPool.allocatePermanent(16 * Float.BYTES)
            .asFloatBuffer();
    private final StreamingRingBuffer.BufferWriter vboQuadWriter = this::expandPendingInstancesToQuads;

    private SpriteBatchPlanner planner = new SpriteBatchPlanner(16, MAX_INSTANCED_BATCH, MAX_VBO_QUADS);

    private RenderPipeline spriteInstancedPipeline;
    private RenderPipeline spriteAlphaTestPipeline;
    private int registeredSlotCount;

    private boolean useBaseInstance;
    private boolean instancedAvailable;
    private boolean alphaTestInstancedAvailable;
    private int maxTextureSlots = 1;
    private int quadEbo;

    private final ResizableDirectBuffer stagingOwner = new ResizableDirectBuffer();
    private ByteBuffer stagingBuffer = stagingOwner.ensureCapacity(INITIAL_STAGING_SPRITES * INSTANCE_STRIDE);
    private int stagingCapacitySprites = stagingBuffer.capacity() / INSTANCE_STRIDE;
    private int batchCount;
    private int pendingVboExpandCount;
    private byte lastR;
    private byte lastG;
    private byte lastB;
    private byte lastA;

    private SessionMode sessionMode = SessionMode.NONE;
    private int sessionVboBoundBuffer;
    private int sessionVboPrevClientActiveTex;
    private boolean sessionBlendKnown;
    private int sessionBlendSrc;
    private int sessionBlendDest;
    private boolean sessionVboTex0Known;
    private int sessionVboTex0;
    private boolean sessionHasLastBoundTex;
    private int sessionLastBoundTex;
    private boolean sessionHasColor;

    private int cachedBlendSrc = -1;
    private int cachedBlendDest = -1;
    private BlendMode cachedBlendMode;

    private long statSprites;
    private long statDrawCalls;
    private long statInstancedDraws;
    private long statInstancedSlots;
    private long statSmallBatchVboDraws;
    private long statVboDraws;
    private long statMatrixFolded;
    private int statVboReasonProg;
    private int statVboReasonPipe;
    private int statVboReasonMatMode;
    private int statVboReasonTexUnit;
    private int statVboReasonTexMat;
    private int statVboReasonAlpha;
    private int statVboReasonFog;
    private int statVboReasonTexEnv;
    private long nextStatsLogNanos;
    private boolean instancedFirstDrawLogged;

    public ModernSpriteBackend() {
        this(BridgeSupport.flareHost());
    }

    ModernSpriteBackend(final FlareGlHost host) {
        this.host = Objects.requireNonNull(host, "host");
    }

    public static boolean shouldDowngradeToSmallBatchVbo(final SpriteBatchPlanner.Mode plannedMode,
                                                         final boolean inInstancedSession,
                                                         final int slotCount,
                                                         final int count,
                                                         final int instancedMinBatch,
                                                         final boolean vboAvailable) {
        return plannedMode == SpriteBatchPlanner.Mode.INSTANCED
                && !inInstancedSession
                && vboAvailable
                && slotCount <= 1
                && count < instancedMinBatch
                && count <= MAX_VBO_QUADS;
    }

    public void signalContextRecreated() {
        contextEpoch.incrementAndGet();
    }

    public boolean hasPendingSprites() {
        return batchCount > 0;
    }

    public boolean isInSpriteSession() {
        return sessionMode != SessionMode.NONE;
    }

    public boolean hasPendingMatrixState() {
        return matrixStack.hasPendingState();
    }

    public boolean tryFoldPushMatrix(final RenderExecutionState state) {
        if (!state.canFold2dMatrix()) {
            return false;
        }
        if (matrixStack.tryPush()) {
            statMatrixFolded++;
            return true;
        }
        return false;
    }

    public boolean tryFoldPopMatrix(final RenderExecutionState state) {
        if (!state.canFold2dMatrix()) {
            return false;
        }
        if (matrixStack.tryPop()) {
            statMatrixFolded++;
            return true;
        }
        return false;
    }

    public boolean tryFoldTranslate(final RenderExecutionState state, final float x, final float y, final float z) {
        if (!state.canFold2dMatrix()) {
            return false;
        }
        if (matrixStack.tryTranslate2d(x, y, z)) {
            statMatrixFolded++;
            return true;
        }
        return false;
    }

    public boolean tryFoldRotate(final RenderExecutionState state, final float angleDeg,
                                 final float x, final float y, final float z) {
        if (!state.canFold2dMatrix()) {
            return false;
        }
        if (matrixStack.tryRotateZ(angleDeg, x, y, z)) {
            statMatrixFolded++;
            return true;
        }
        return false;
    }

    public boolean tryFoldScale(final RenderExecutionState state, final float sx, final float sy, final float sz) {
        if (!state.canFold2dMatrix()) {
            return false;
        }
        if (matrixStack.tryScale2d(sx, sy, sz)) {
            statMatrixFolded++;
            return true;
        }
        return false;
    }

    public void submitSprite(final RenderExecutionState state,
                             final boolean bindTexture, final boolean clamp, final int textureId,
                             final int rgba, final int blendSrc, final int blendDest,
                             final float x, final float y, final float width, final float height,
                             final float centerX, final float centerY, final float angleDeg,
                             final float u, final float v, final float texWidth, final float texHeight) {
        ensureInitialized();

        final boolean canUseInstanced = instancedAvailable
                && state.canUseInstancedShader()
                && (!state.isAlphaTestEnabled() || alphaTestInstancedAvailable);
        final SpriteBatchPlanner.Mode requestedMode = canUseInstanced
                ? SpriteBatchPlanner.Mode.INSTANCED
                : SpriteBatchPlanner.Mode.VBO;
        if (requestedMode == SpriteBatchPlanner.Mode.INSTANCED
                && state.availableTextureSlots(maxTextureSlots) < maxTextureSlots) {
            state.resolveUnknownTex2dBindingsIfNeeded(maxTextureSlots);
        }
        final int allowedSlots = state.availableTextureSlots(maxTextureSlots);

        planner.plan(requestedMode, allowedSlots, bindTexture, clamp, textureId, blendSrc, blendDest, planResult);
        if (planResult.flushBefore) {
            flushSprites(state, planResult.flushReason);
        }

        if (planResult.isolatedClamp) {
            drawClampedSingle(state, requestedMode, bindTexture, textureId, rgba, blendSrc, blendDest,
                    x, y, width, height, centerX, centerY, angleDeg, u, v, texWidth, texHeight);
            return;
        }

        final int slot = planner.accept(requestedMode, bindTexture, textureId, blendSrc, blendDest);
        appendSpriteInstance(slot, rgba, x, y, width, height, centerX, centerY, angleDeg,
                u, v, texWidth, texHeight);
    }

    private void drawClampedSingle(final RenderExecutionState state, final SpriteBatchPlanner.Mode mode,
                                   final boolean bindTexture, final int textureId,
                                   final int rgba, final int blendSrc, final int blendDest,
                                   final float x, final float y, final float width, final float height,
                                   final float centerX, final float centerY, final float angleDeg,
                                   final float u, final float v, final float texWidth, final float texHeight) {
        endSpriteSession(state);
        final GlBackend backend = host.backend();
        final boolean switchActiveUnit = state.isActiveTextureUnitBlocking();
        final int prevActiveUnit = switchActiveUnit ? backend.getInteger(GL13.GL_ACTIVE_TEXTURE) : GL13.GL_TEXTURE0;
        final boolean switchedActiveUnit = switchActiveUnit && prevActiveUnit != 0 && prevActiveUnit != GL13.GL_TEXTURE0;
        if (switchedActiveUnit) {
            backend.activeTexture(GL13.GL_TEXTURE0);
            state.onActiveTexture(GL13.GL_TEXTURE0);
        } else if (switchActiveUnit && prevActiveUnit == GL13.GL_TEXTURE0) {
            state.onActiveTexture(GL13.GL_TEXTURE0);
        }
        try {
            if (bindTexture) {
                backend.bindTexture2d(textureId);
                state.onTexture2dBoundUnit(0, textureId);
            }
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            try {
                final int slot = planner.accept(mode, bindTexture, textureId, blendSrc, blendDest);
                appendSpriteInstance(slot, rgba, x, y, width, height, centerX, centerY, angleDeg,
                        u, v, texWidth, texHeight);
                flushSprites(state, SpriteBatchPlanner.FlushReason.CLAMP);
            } finally {
                endSpriteSession(state);
                backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
                backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
            }
        } finally {
            if (switchedActiveUnit) {
                backend.activeTexture(prevActiveUnit);
                state.onActiveTexture(prevActiveUnit);
            }
        }
    }

    /** 统一按 48B 紧凑实例布局暂存，真正 flush 时再按批次规模和会话状态选择 Instanced 或 VBO。 */
    private void appendSpriteInstance(final int texSlot, final int rgba,
                                      final float x, final float y, final float width, final float height,
                                      final float centerX, final float centerY, final float angleDeg,
                                      final float u, final float v, final float texWidth, final float texHeight) {
        matrixStack.computeSpriteBasis(x, y, width, height, centerX, centerY, angleDeg, basisScratch);
        final float ox = basisScratch[0];
        final float oy = basisScratch[1];
        final float ux = basisScratch[2];
        final float uy = basisScratch[3];
        final float vx = basisScratch[4];
        final float vy = basisScratch[5];

        final byte r = (byte) (rgba >>> 24);
        final byte g = (byte) (rgba >>> 16);
        final byte b = (byte) (rgba >>> 8);
        final byte a = (byte) rgba;
        lastR = r;
        lastG = g;
        lastB = b;
        lastA = a;

        ensureStagingCapacity(batchCount + 1);
        final ByteBuffer dst = stagingBuffer;
        final int base = batchCount * INSTANCE_STRIDE;
        dst.putFloat(base, ox);
        dst.putFloat(base + 4, oy);
        dst.putFloat(base + 8, ux);
        dst.putFloat(base + 12, uy);
        dst.putFloat(base + 16, vx);
        dst.putFloat(base + 20, vy);
        dst.putFloat(base + 24, u);
        dst.putFloat(base + 28, v);
        dst.putFloat(base + 32, texWidth);
        dst.putFloat(base + 36, texHeight);
        dst.put(base + 40, r);
        dst.put(base + 41, g);
        dst.put(base + 42, b);
        dst.put(base + 43, a);
        dst.putFloat(base + 44, (float) texSlot);
        batchCount++;
    }

    private void expandPendingInstancesToQuads(final ByteBuffer dst, final int dstBase) {
        final ByteBuffer src = stagingBuffer;
        final int count = pendingVboExpandCount;
        for (int i = 0; i < count; i++) {
            final int sb = i * INSTANCE_STRIDE;
            final float ox = src.getFloat(sb);
            final float oy = src.getFloat(sb + 4);
            final float ux = src.getFloat(sb + 8);
            final float uy = src.getFloat(sb + 12);
            final float vx = src.getFloat(sb + 16);
            final float vy = src.getFloat(sb + 20);
            final float u0 = src.getFloat(sb + 24);
            final float v0 = src.getFloat(sb + 28);
            final float u1 = u0 + src.getFloat(sb + 32);
            final float v1 = v0 + src.getFloat(sb + 36);
            final byte r = src.get(sb + 40);
            final byte g = src.get(sb + 41);
            final byte b = src.get(sb + 42);
            final byte a = src.get(sb + 43);
            final int db = dstBase + i * QUAD_STRIDE;
            writeVertex(dst, db, ox, oy, u0, v0, r, g, b, a);
            writeVertex(dst, db + VERTEX_STRIDE, ox + vx, oy + vy, u0, v1, r, g, b, a);
            writeVertex(dst, db + VERTEX_STRIDE * 2, ox + ux + vx, oy + uy + vy, u1, v1, r, g, b, a);
            writeVertex(dst, db + VERTEX_STRIDE * 3, ox + ux, oy + uy, u1, v0, r, g, b, a);
        }
    }

    private static void writeVertex(final ByteBuffer dst, final int offset,
                                    final float x, final float y, final float u, final float v,
                                    final byte r, final byte g, final byte b, final byte a) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.put(offset + 16, r);
        dst.put(offset + 17, g);
        dst.put(offset + 18, b);
        dst.put(offset + 19, a);
    }

    public void flushSprites(final RenderExecutionState state, final SpriteBatchPlanner.FlushReason reason) {
        if (batchCount == 0) {
            return;
        }
        final int count = batchCount;
        final SpriteBatchPlanner.Mode plannedMode = planner.activeMode();
        final int slotCount = planner.slotCount();
        final boolean downgradeSmallVbo = shouldDowngradeToSmallBatchVbo(
                plannedMode,
                sessionMode == SessionMode.INSTANCED,
                slotCount,
                count,
                INSTANCED_MIN_BATCH,
                true);
        try {
            if (plannedMode == SpriteBatchPlanner.Mode.INSTANCED && !downgradeSmallVbo) {
                final int usedSlots = Math.max(1, slotCount);
                flushInstanced(state, count);
                statInstancedDraws++;
                statInstancedSlots += usedSlots;
            } else {
                if (downgradeSmallVbo) {
                    statSmallBatchVboDraws++;
                } else {
                    if (GlBridgeRuntime.isSpriteStatsEnabled() && instancedAvailable) {
                        recordVboFallbackReason(state);
                    }
                    statVboDraws++;
                }
                flushVboFromInstances(state, count);
            }
            statSprites += count;
            statDrawCalls++;
            maybeLogStats();
        } finally {
            batchCount = 0;
            planner.resetBatch();
        }
    }

    public void flushAndEndSession(final RenderExecutionState state, final SpriteBatchPlanner.FlushReason reason) {
        flushSprites(state, reason);
        endSpriteSession(state);
    }

    /**
     * 在更新自定义着色器 Uniform 前仅提交待绘制 Sprite，保留 VBO 会话以避免重复启停状态；
     * 若当前处于 Instanced 会话则结束会话以恢复固定管线，防止污染内部着色器 Uniform。
     */
    public void flushBeforeUniform(final RenderExecutionState state) {
        flushSprites(state, SpriteBatchPlanner.FlushReason.UNIFORM);
        if (sessionMode == SessionMode.INSTANCED) {
            endSpriteSession(state);
        }
    }

    public static boolean shouldPreserveSessionOnUniform(final SessionMode mode) {
        return mode == SessionMode.VBO || mode == SessionMode.NONE;
    }

    public void flushAndSyncMatrix(final RenderExecutionState state, final SpriteBatchPlanner.FlushReason reason) {
        flushAndEndSession(state, reason);
        syncMatrixStackToGl();
    }

    public void endSpriteSession(final RenderExecutionState state) {
        if (sessionMode == SessionMode.NONE) {
            return;
        }
        final SessionMode mode = sessionMode;
        sessionMode = SessionMode.NONE;
        final GlStateTracker tracker = host.stateTracker();
        try {
            if (mode == SessionMode.INSTANCED) {
                if (sessionHasLastBoundTex) {
                    state.onTexture2dBoundUnit(0, sessionLastBoundTex);
                }
                if (sessionBlendKnown) {
                    state.onBlendFunc(sessionBlendSrc, sessionBlendDest);
                    state.onDisable(GL11.GL_BLEND);
                }
                tracker.ensureLegacy();
            } else {
                LegacyFixedFunctionDraw.disableTexturedColorVertexArrays();
                if (sessionVboPrevClientActiveTex != 0) {
                    host.backend().clientActiveTexture(sessionVboPrevClientActiveTex);
                }
                state.onTexture2dEnabledUnit(0, true);
                if (sessionHasLastBoundTex) {
                    state.onTexture2dBoundUnit(0, sessionLastBoundTex);
                }
                if (sessionBlendKnown) {
                    state.onBlendFunc(sessionBlendSrc, sessionBlendDest);
                    state.onDisable(GL11.GL_BLEND);
                }
                tracker.ensureLegacy();
            }
            if (sessionHasColor) {
                LegacyFixedFunctionDraw.color4ub(lastR, lastG, lastB, lastA);
            }
        } finally {
            sessionVboBoundBuffer = 0;
            sessionVboPrevClientActiveTex = 0;
            sessionBlendKnown = false;
            sessionVboTex0Known = false;
            sessionHasLastBoundTex = false;
            sessionHasColor = false;
        }
    }

    private void beginInstancedSession(final RenderExecutionState state) {
        if (sessionMode == SessionMode.INSTANCED) {
            return;
        }
        if (sessionMode != SessionMode.NONE) {
            endSpriteSession(state);
        }
        sessionBlendKnown = false;
        sessionHasLastBoundTex = false;
        sessionHasColor = false;

        host.backend().enable(GL11.GL_TEXTURE_2D);
        state.onEnable(GL11.GL_TEXTURE_2D);
        sessionMode = SessionMode.INSTANCED;
    }

    private void beginVboSession(final RenderExecutionState state) {
        if (sessionMode == SessionMode.VBO) {
            return;
        }
        if (sessionMode != SessionMode.NONE) {
            endSpriteSession(state);
        }
        final GlBackend backend = host.backend();
        final GlStateTracker tracker = host.stateTracker();
        sessionVboBoundBuffer = 0;
        sessionVboPrevClientActiveTex = 0;
        sessionBlendKnown = false;
        sessionVboTex0Known = false;
        sessionHasLastBoundTex = false;
        sessionHasColor = false;

        tracker.setModernVao(0);
        tracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0);
        tracker.setModernTexture2dEnabled(0, true);
        final int prevClientActive = backend.getInteger(GL13.GL_CLIENT_ACTIVE_TEXTURE);
        if (prevClientActive != 0 && prevClientActive != GL13.GL_TEXTURE0) {
            backend.clientActiveTexture(GL13.GL_TEXTURE0);
            sessionVboPrevClientActiveTex = prevClientActive;
        }
        tracker.captureLegacyVao0ElementArrayBufferIfUnknown();
        backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, quadEbo);
        tracker.onModernVao0ElementArrayBufferBound(quadEbo);
        LegacyFixedFunctionDraw.enableTexturedColorVertexArrays();
        sessionMode = SessionMode.VBO;
    }

    public void syncMatrixStackToGl() {
        if (!matrixStack.hasPendingState()) {
            return;
        }
        final int depth = matrixStack.depth();
        for (int layer = 0; layer <= depth; layer++) {
            if (layer > 0) {
                LegacyFixedFunctionDraw.pushMatrix();
            }
            if (matrixStack.isLayerDirty(layer)) {
                matrixStack.writeLayerDelta4x4(layer, matrixUploadBuf);
                LegacyFixedFunctionDraw.multMatrix(matrixUploadBuf);
            }
        }
        matrixStack.reset();
    }

    private void flushInstanced(final RenderExecutionState state, final int count) {
        final int bytes = count * INSTANCE_STRIDE;
        final boolean bindTexture = planner.activeBindTexture();
        final int slotCount = planner.slotCount();

        if (!instancedFirstDrawLogged) {
            instancedFirstDrawLogged = true;
            LOGGER.debug("[SSOptimizer] Sprite Instanced Shader 首次批绘制生效（slots=" + slotCount
                    + ", instances=" + count + "）");
        }

        beginInstancedSession(state);

        final GlStateTracker tracker = host.stateTracker();
        final RenderPipeline pipeline = state.isAlphaTestEnabled()
                ? spriteAlphaTestPipeline
                : spriteInstancedPipeline;

        final StreamingRingBuffer sharedRing = host.streamingBuffer();
        tracker.captureLegacyArrayBufferIfUnknown();
        final RingSlice slice = sharedRing.upload(stagingBuffer, 0, bytes, INSTANCE_STRIDE);
        if (sharedRing.lastUploadBoundArrayBuffer()) {
            tracker.onModernArrayBufferBound(slice.bufferId());
        }

        final int blendSrc = planner.activeBlendSrc();
        final int blendDest = planner.activeBlendDest();
        sessionBlendSrc = blendSrc;
        sessionBlendDest = blendDest;
        sessionBlendKnown = true;

        final int texCount;
        if (bindTexture && slotCount > 0) {
            for (int slot = 0; slot < slotCount; slot++) {
                texSlotScratch[slot] = planner.slotTexture(slot);
            }
            texCount = slotCount;
            if (planner.hasLastBoundTexture()) {
                sessionLastBoundTex = planner.lastBoundTexture();
                sessionHasLastBoundTex = true;
            }
        } else if (!bindTexture && sessionHasLastBoundTex) {
            texSlotScratch[0] = sessionLastBoundTex;
            texCount = 1;
        } else {
            texCount = 0;
        }

        host.replaySession().submitInstanced(
                pipeline,
                slice,
                blendModeFor(blendSrc, blendDest),
                StencilMode.INHERIT,
                AlphaTestMode.INHERIT,
                texSlotScratch,
                texCount,
                count,
                useBaseInstance
        );
        sessionHasColor = true;
    }

    private void flushVboFromInstances(final RenderExecutionState state, final int count) {
        final int bytes = count * QUAD_STRIDE;
        final boolean bindTexture = planner.activeBindTexture();

        beginVboSession(state);

        final GlBackend backend = host.backend();
        final GlStateTracker tracker = host.stateTracker();

        if (bindTexture && planner.slotCount() > 0) {
            final int tex = planner.slotTexture(0);
            if (!sessionVboTex0Known || sessionVboTex0 != tex) {
                tracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0);
                tracker.captureLegacyTexture2dIfUnknown(0);
                backend.bindTexture2d(tex);
                tracker.onModernTexture2dBound(0, tex);
                sessionVboTex0 = tex;
                sessionVboTex0Known = true;
            }
            sessionLastBoundTex = tex;
            sessionHasLastBoundTex = true;
        }

        final int blendSrc = planner.activeBlendSrc();
        final int blendDest = planner.activeBlendDest();
        if (!sessionBlendKnown || sessionBlendSrc != blendSrc || sessionBlendDest != blendDest) {
            tracker.setModernBlend(blendModeFor(blendSrc, blendDest));
            sessionBlendSrc = blendSrc;
            sessionBlendDest = blendDest;
            sessionBlendKnown = true;
        }

        pendingVboExpandCount = count;
        final StreamingRingBuffer sharedRing = host.streamingBuffer();
        tracker.captureLegacyArrayBufferIfUnknown();
        final RingSlice slice = sharedRing.write(bytes, QUAD_STRIDE, vboQuadWriter);
        if (sharedRing.lastUploadBoundArrayBuffer()) {
            sessionVboBoundBuffer = slice.bufferId();
            tracker.onModernArrayBufferBound(slice.bufferId());
        } else if (sessionVboBoundBuffer != slice.bufferId()) {
            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, slice.bufferId());
            sessionVboBoundBuffer = slice.bufferId();
            tracker.onModernArrayBufferBound(slice.bufferId());
        }

        drawVboQuadsPointersOnly(count, slice.byteOffset());
        sessionHasColor = true;
    }

    private void drawVboQuadsPointersOnly(final int quadCount, final long baseOffset) {
        LegacyFixedFunctionDraw.setInterleavedPos2Uv2Color4Pointers(VERTEX_STRIDE, baseOffset);
        host.backend().drawElements(GL11.GL_TRIANGLES, quadCount * 6, GL11.GL_UNSIGNED_SHORT, 0L);
    }

    private BlendMode blendModeFor(final int src, final int dst) {
        if (src == GL11.GL_SRC_ALPHA && dst == GL11.GL_ONE_MINUS_SRC_ALPHA) {
            return BLEND_ALPHA_INHERIT_EQ;
        }
        if (src == GL11.GL_SRC_ALPHA && dst == GL11.GL_ONE) {
            return BLEND_ADDITIVE_INHERIT_EQ;
        }
        if (cachedBlendMode == null || cachedBlendSrc != src || cachedBlendDest != dst) {
            cachedBlendSrc = src;
            cachedBlendDest = dst;
            cachedBlendMode = BlendMode.ofInheritingEquation(src, dst);
        }
        return cachedBlendMode;
    }

    private void ensureInitialized() {
        final int epoch = contextEpoch.get() ^ (host.contextEpoch() * 31);
        if (initializedContextEpoch == epoch) {
            return;
        }
        resetHandles();
        initializeResources();
        initializedContextEpoch = epoch;
    }

    private void resetHandles() {
        quadEbo = 0;
        instancedAvailable = false;
        alphaTestInstancedAvailable = false;
        matrixStack.reset();
        planner.resetBatch();
        batchCount = 0;
        sessionMode = SessionMode.NONE;
        sessionVboBoundBuffer = 0;
        sessionVboPrevClientActiveTex = 0;
        sessionBlendKnown = false;
        sessionVboTex0Known = false;
        sessionHasLastBoundTex = false;
        sessionHasColor = false;
        instancedFirstDrawLogged = false;
    }

    private void initializeResources() {
        final GlCapabilitiesProfile caps = host.capabilities();
        BridgeSupport.executionState().configureStackLimits(
                caps.maxTextureStackDepth(),
                caps.maxAttribStackDepth());
        useBaseInstance = caps.baseInstance();
        maxTextureSlots = Math.min(SpriteBatchPlanner.MAX_TEXTURE_SLOTS, Math.max(1, caps.maxTextureImageUnits()));

        final GlDriverProfile driverProfile = BridgeSupport.driverProfile();
        final GlStateTracker tracker = host.stateTracker();
        try {
            initVboResources(tracker);

            if (instancedConfigured
                    && !driverProfile.avoidInstancedSpriteShader()
                    && caps.gl33()
                    && maxTextureSlots >= 8) {
                initInstancedResources(tracker);
            }
        } finally {
            tracker.ensureLegacy();
        }

        planner = new SpriteBatchPlanner(
                instancedAvailable ? maxTextureSlots : 1,
                MAX_INSTANCED_BATCH,
                MAX_VBO_QUADS);

        LOGGER.info("[SSOptimizer] Sprite 现代渲染管线已初始化：instanced=" + instancedAvailable
                + " (slots=" + maxTextureSlots + ", baseInstance=" + useBaseInstance
                + ", persistent=" + host.streamingBuffer().isPersistent() + ")"
                + ", vbo=true");
    }

    private void initVboResources(final GlStateTracker tracker) {
        quadEbo = host.sharedQuadEbo(MAX_VBO_QUADS);
        final StreamingRingBuffer sharedRing = host.streamingBuffer();
        tracker.captureLegacyArrayBufferIfUnknown();
        final int vboId = sharedRing.ensureInitialized();
        if (sharedRing.lastUploadBoundArrayBuffer()) {
            tracker.onModernArrayBufferBound(vboId);
        }
    }

    private void initInstancedResources(final GlStateTracker tracker) {
        ensurePipelinesRegistered(maxTextureSlots);
        final StreamingRingBuffer sharedRing = host.streamingBuffer();
        tracker.captureLegacyArrayBufferIfUnknown();
        final int vboId = sharedRing.ensureInitialized();
        if (sharedRing.lastUploadBoundArrayBuffer()) {
            tracker.onModernArrayBufferBound(vboId);
        }

        try {
            host.replaySession().preparePipeline(spriteInstancedPipeline, vboId, 0L);
            instancedAvailable = true;
        } catch (RuntimeException e) {
            LOGGER.error("[SSOptimizer] Sprite Instanced Shader 初始化失败，自动回退通用 VBO 后端", e);
            return;
        }

        try {
            host.replaySession().preparePipeline(spriteAlphaTestPipeline, vboId, 0L);
            alphaTestInstancedAvailable = true;
        } catch (RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Sprite AlphaTest Instanced Shader 初始化失败，AlphaTest 路径将回退 VBO 后端", e);
        }
    }

    private void ensurePipelinesRegistered(final int slotCount) {
        if (spriteInstancedPipeline != null && spriteAlphaTestPipeline != null && registeredSlotCount == slotCount) {
            return;
        }
        if (spriteInstancedPipeline != null) {
            host.unregisterPipeline(spriteInstancedPipeline);
            spriteInstancedPipeline = null;
        }
        if (spriteAlphaTestPipeline != null) {
            host.unregisterPipeline(spriteAlphaTestPipeline);
            spriteAlphaTestPipeline = null;
        }
        spriteInstancedPipeline = host.registerPipeline(buildSpritePipelineDescriptor(
                "sprite_instanced", slotCount, false));
        spriteAlphaTestPipeline = host.registerPipeline(buildSpritePipelineDescriptor(
                "sprite_instanced_alpha_test", slotCount, true));
        registeredSlotCount = slotCount;
    }

    private static RenderPipelineDescriptor buildSpritePipelineDescriptor(final String name,
                                                                          final int slotCount,
                                                                          final boolean discardZeroAlpha) {
        return RenderPipelineDescriptor.builder(name)
                .shader(ShaderSource.of(name, VERTEX_SHADER_SOURCE, buildFragmentShaderSource(slotCount, discardZeroAlpha)))
                .vertexLayout(SPRITE_INSTANCE_LAYOUT)
                .primitiveMode(GL11.GL_TRIANGLE_STRIP)
                .verticesPerInstance(4)
                .blendMode(BLEND_ALPHA_INHERIT_EQ)
                .dynamicBlend(true)
                .stencilMode(StencilMode.INHERIT)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .textureSlotCount(slotCount)
                .texSlotAttributeByteOffset(44)
                .build();
    }

    public static String buildFragmentShaderSource(final int slotCount) {
        return buildFragmentShaderSource(slotCount, false);
    }

    public static String buildFragmentShaderSource(final int slotCount, final boolean discardZeroAlpha) {
        final StringBuilder sb = new StringBuilder(512);
        sb.append("#version 330 compatibility\n");
        sb.append("uniform sampler2D uTextures[").append(slotCount).append("];\n");
        sb.append("in vec2 vUv;\n");
        sb.append("in vec4 vColor;\n");
        sb.append("flat in int vTexSlot;\n");
        sb.append("out vec4 fragColor;\n");
        sb.append("void main() {\n");
        sb.append("    vec4 texel;\n");
        sb.append("    switch (vTexSlot) {\n");
        for (int i = 0; i < slotCount; i++) {
            sb.append("        case ").append(i).append(": texel = texture(uTextures[").append(i).append("], vUv); break;\n");
        }
        sb.append("        default: texel = texture(uTextures[0], vUv); break;\n");
        sb.append("    }\n");
        if (discardZeroAlpha) {
            sb.append("    vec4 outColor = texel * vColor;\n");
            sb.append("    if (outColor.a == 0.0) discard;\n");
            sb.append("    fragColor = outColor;\n");
        } else {
            sb.append("    fragColor = texel * vColor;\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    @Override
    public void close() {
        stagingOwner.close();
        stagingBuffer = null;
        stagingCapacitySprites = 0;
        batchCount = 0;
    }

    private void ensureStagingCapacity(final int requiredSprites) {
        if (stagingBuffer != null && requiredSprites <= stagingCapacitySprites) {
            return;
        }
        int next = stagingCapacitySprites > 0 ? stagingCapacitySprites : INITIAL_STAGING_SPRITES;
        while (next < requiredSprites) {
            final int doubled = next << 1;
            next = doubled > next ? doubled : requiredSprites;
        }
        final int requiredBytes = Math.multiplyExact(next, INSTANCE_STRIDE);
        final int usedBytes = Math.multiplyExact(batchCount, INSTANCE_STRIDE);
        final ByteBuffer grown = stagingOwner.ensureCapacity(requiredBytes, usedBytes);
        grown.clear();
        stagingBuffer = grown;
        stagingCapacitySprites = grown.capacity() / INSTANCE_STRIDE;
    }

    private void recordVboFallbackReason(final RenderExecutionState state) {
        if (state.isProgramBlocking()) {
            statVboReasonProg++;
        }
        if (state.programPipeline() != 0) {
            statVboReasonPipe++;
        }
        if (state.isMatrixModeUnknown()) {
            statVboReasonMatMode++;
        }
        if (state.isActiveTextureUnitBlocking()) {
            statVboReasonTexUnit++;
        }
        if (!state.isTextureMatrixIdentity()) {
            statVboReasonTexMat++;
        }
        if (state.isAlphaTestBlockingInstanced()
                || (state.isAlphaTestEnabled() && !alphaTestInstancedAvailable)) {
            statVboReasonAlpha++;
        }
        if (state.isFogEnabled()) {
            statVboReasonFog++;
        }
        if (!state.isTexEnvDefault()) {
            statVboReasonTexEnv++;
        }
    }

    private void maybeLogStats() {
        if (!GlBridgeRuntime.isSpriteStatsEnabled()) {
            return;
        }
        final long now = System.nanoTime();
        if (nextStatsLogNanos == 0L) {
            nextStatsLogNanos = now + STATS_INTERVAL_NANOS;
            return;
        }
        if (now < nextStatsLogNanos) {
            return;
        }
        nextStatsLogNanos = now + STATS_INTERVAL_NANOS;
        final double avgBatch = statDrawCalls > 0 ? (double) statSprites / statDrawCalls : 0.0;
        final double instancedPct = statDrawCalls > 0 ? (100.0 * statInstancedDraws / statDrawCalls) : 0.0;
        final double avgSlots = statInstancedDraws > 0 ? (double) statInstancedSlots / statInstancedDraws : 0.0;
        final StringBuilder msg = new StringBuilder(256);
        msg.append(String.format(
                "[SSOptimizer] Sprite 现代管线统计（10s）：sprites=%d, draws=%d, avgBatch=%.1f, "
                        + "instanced=%d (%.1f%%, avgSlots=%.1f), smallVbo=%d, vbo=%d, matrixFolded=%d",
                statSprites, statDrawCalls, avgBatch,
                statInstancedDraws, instancedPct, avgSlots, statSmallBatchVboDraws, statVboDraws, statMatrixFolded));
        if (statVboDraws > 0) {
            msg.append(String.format(
                    ", vboReasons(prog=%d pipe=%d matMode=%d texUnit=%d texMat=%d alpha=%d fog=%d texEnv=%d)",
                    statVboReasonProg, statVboReasonPipe, statVboReasonMatMode, statVboReasonTexUnit,
                    statVboReasonTexMat, statVboReasonAlpha, statVboReasonFog, statVboReasonTexEnv));
        }
        LOGGER.info(msg.toString());
        statSprites = 0;
        statDrawCalls = 0;
        statInstancedDraws = 0;
        statInstancedSlots = 0;
        statSmallBatchVboDraws = 0;
        statVboDraws = 0;
        statMatrixFolded = 0;
        statVboReasonProg = 0;
        statVboReasonPipe = 0;
        statVboReasonMatMode = 0;
        statVboReasonTexUnit = 0;
        statVboReasonTexMat = 0;
        statVboReasonAlpha = 0;
        statVboReasonFog = 0;
        statVboReasonTexEnv = 0;
    }
}

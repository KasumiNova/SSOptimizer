package github.kasuminova.ssoptimizer.bridge.sprite;

import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.RenderExecutionState;
import github.kasuminova.ssoptimizer.bridge.memory.RingBufferAllocator;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.ARBBaseInstance;
import org.lwjgl.opengl.ARBBufferObject;
import org.lwjgl.opengl.ARBBufferStorage;
import org.lwjgl.opengl.ARBDrawInstanced;
import org.lwjgl.opengl.ARBInstancedArrays;
import org.lwjgl.opengl.ARBMapBufferRange;
import org.lwjgl.opengl.ARBSync;
import org.lwjgl.opengl.ARBVertexArrayObject;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GLContext;
import org.lwjgl.opengl.GLSync;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 渲染线程统一现代 Sprite GPU 后端：支持 2D 仿射矩阵折叠、持久化环形缓冲、
 * 16 纹理槽位 Instanced Shader 以及通用 VBO + 静态 Quad EBO 回退路径。
 */
public final class ModernSpriteBackend {
    private static final Logger LOGGER = Logger.getLogger(ModernSpriteBackend.class);

    public static final String INSTANCED_PROPERTY = "ssoptimizer.render.sprite.instanced";
    public static final String INSTANCED_MIN_BATCH_PROPERTY = "ssoptimizer.render.sprite.instancedMinBatch";
    public static final String MATRIX_FOLD_PROPERTY = "ssoptimizer.render.sprite.matrixfold";
    public static final String PERSISTENT_PROPERTY = "ssoptimizer.render.sprite.persistent";
    public static final String STATS_PROPERTY = "ssoptimizer.render.sprite.stats";

    public enum SessionMode {
        NONE,
        INSTANCED,
        VBO
    }

    private static final int INSTANCE_STRIDE = 48;
    private static final int VERTEX_STRIDE = 20;
    private static final int QUAD_STRIDE = VERTEX_STRIDE * 4;
    private static final int MAX_VBO_QUADS = 16384;
    private static final int MAX_INSTANCED_BATCH = 43690;
    private static final int RING_SEGMENTS = 3;
    private static final int INSTANCE_SEGMENT_BYTES = MAX_INSTANCED_BATCH * INSTANCE_STRIDE; // 2,097,120 B
    private static final int VBO_SEGMENT_BYTES = 26214 * QUAD_STRIDE; // 2,097,120 B
    private static final int INITIAL_STAGING_SPRITES = 4096;
    private static final long STATS_INTERVAL_NANOS = 10_000_000_000L;
    private static final long FENCE_WAIT_TIMEOUT_NANOS = 1_000_000_000L;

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

    private static volatile boolean statsEnabled = SsoConfig.getBoolean(SsoConfigSchema.LOG_SPRITE_STATS);

    static {
        SsoConfig.addChangeListener(cfg -> statsEnabled = cfg.getBoolean(SsoConfigSchema.LOG_SPRITE_STATS));
    }

    private final boolean instancedConfigured =
            SsoConfig.getBoolean(SsoConfigSchema.RENDER_SPRITE_INSTANCED);
    private final int instancedMinBatch =
            Math.max(1, Integer.getInteger(INSTANCED_MIN_BATCH_PROPERTY, 3));
    private final boolean matrixFoldConfigured =
            !"false".equalsIgnoreCase(System.getProperty(MATRIX_FOLD_PROPERTY, "true").trim());
    private final boolean persistentConfigured =
            !"false".equalsIgnoreCase(System.getProperty(PERSISTENT_PROPERTY, "true").trim());
    private final boolean traceBreaksEnabled = BridgeSupport.TRACE_BREAKS;

    private final AtomicInteger contextEpoch = new AtomicInteger(1);
    private int initializedContextEpoch;

    private final SpriteMatrixStack matrixStack = new SpriteMatrixStack();
    private final SpriteBatchPlanner.PlanResult planResult = new SpriteBatchPlanner.PlanResult();
    private final float[] basisScratch = new float[6];
    private final FloatBuffer matrixUploadBuf = ByteBuffer.allocateDirect(16 * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();

    private SpriteBatchPlanner planner = new SpriteBatchPlanner(16, MAX_INSTANCED_BATCH, MAX_VBO_QUADS);
    private final RingBufferAllocator<GLSync> instanceRing =
            new RingBufferAllocator<>(INSTANCE_SEGMENT_BYTES, RING_SEGMENTS, INSTANCE_STRIDE);
    private final RingBufferAllocator<GLSync> vboRing =
            new RingBufferAllocator<>(VBO_SEGMENT_BYTES, RING_SEGMENTS, QUAD_STRIDE);

    private boolean gl15Vbo;
    private boolean arbVbo;
    private boolean gl30Vao;
    private boolean arbVao;
    private boolean gl31Instanced;
    private boolean arbInstanced;
    private boolean gl33Divisor;
    private boolean arbDivisor;
    private boolean gl42BaseInstance;
    private boolean arbBaseInstance;
    private boolean gl44BufferStorage;
    private boolean arbBufferStorage;
    private boolean gl30MapRange;
    private boolean arbMapRange;
    private boolean gl32Sync;
    private boolean arbSync;

    private boolean vboAvailable;
    private boolean instancedAvailable;
    private boolean persistentInstanceActive;
    private boolean persistentVboActive;
    private int maxTextureSlots = 1;

    private int spriteProgram;
    private int spriteVao;
    private int instanceVbo;
    private ByteBuffer instanceMapped;

    private int quadVbo;
    private int quadEbo;
    private ByteBuffer vboMapped;

    private ByteBuffer stagingBuffer = ByteBuffer.allocateDirect(INITIAL_STAGING_SPRITES * INSTANCE_STRIDE)
            .order(ByteOrder.nativeOrder());
    private int stagingCapacitySprites = INITIAL_STAGING_SPRITES;
    private ByteBuffer vboExpandBuffer;
    private int vboExpandCapacitySprites;
    private int batchCount;
    private byte lastR;
    private byte lastG;
    private byte lastB;
    private byte lastA;

    private SessionMode sessionMode = SessionMode.NONE;
    private int savedPrevVao;
    private int savedPrevArrayBuffer;
    private int savedPrevVao0ElementBuffer;
    private boolean sessionTouchedArrayBuffer;
    private boolean sessionBlendKnown;
    private int sessionBlendSrc;
    private int sessionBlendDest;
    private boolean sessionTex0Known;
    private int sessionTex0;
    private int sessionMaxTouchedSlot;
    private boolean sessionHasLastBoundTex;
    private int sessionLastBoundTex;
    private boolean sessionHasColor;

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
    private final int[] flushReasonCounts = new int[SpriteBatchPlanner.FlushReason.values().length];
    private long nextStatsLogNanos;
    private boolean instancedFirstDrawLogged;

    public ModernSpriteBackend() {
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
        if (!matrixFoldConfigured || !state.canFold2dMatrix()) {
            return false;
        }
        if (matrixStack.tryPush()) {
            statMatrixFolded++;
            return true;
        }
        return false;
    }

    public boolean tryFoldPopMatrix(final RenderExecutionState state) {
        if (!matrixFoldConfigured || !state.canFold2dMatrix()) {
            return false;
        }
        if (matrixStack.tryPop()) {
            statMatrixFolded++;
            return true;
        }
        return false;
    }

    public boolean tryFoldTranslate(final RenderExecutionState state, final float x, final float y, final float z) {
        if (!matrixFoldConfigured || !state.canFold2dMatrix()) {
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
        if (!matrixFoldConfigured || !state.canFold2dMatrix()) {
            return false;
        }
        if (matrixStack.tryRotateZ(angleDeg, x, y, z)) {
            statMatrixFolded++;
            return true;
        }
        return false;
    }

    public boolean tryFoldScale(final RenderExecutionState state, final float sx, final float sy, final float sz) {
        if (!matrixFoldConfigured || !state.canFold2dMatrix()) {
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

        final SpriteBatchPlanner.Mode requestedMode = (instancedAvailable && state.canUseInstancedShader())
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
        if (bindTexture) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
            state.onBindTexture(GL11.GL_TEXTURE_2D, textureId);
        }
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        try {
            final int slot = planner.accept(mode, bindTexture, textureId, blendSrc, blendDest);
            appendSpriteInstance(slot, rgba, x, y, width, height, centerX, centerY, angleDeg,
                    u, v, texWidth, texHeight);
            flushSprites(state, SpriteBatchPlanner.FlushReason.CLAMP);
        } finally {
            endSpriteSession(state);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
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

    private void expandInstancesToQuads(final int count, final ByteBuffer dst, final int dstBase) {
        final ByteBuffer src = stagingBuffer;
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
                instancedMinBatch,
                vboAvailable);
        try {
            if (traceBreaksEnabled && reason != null) {
                flushReasonCounts[reason.ordinal()]++;
            }
            if (plannedMode == SpriteBatchPlanner.Mode.INSTANCED && !downgradeSmallVbo) {
                final int usedSlots = Math.max(1, slotCount);
                flushInstanced(state, count);
                statInstancedDraws++;
                statInstancedSlots += usedSlots;
            } else {
                if (downgradeSmallVbo) {
                    statSmallBatchVboDraws++;
                } else {
                    if (statsEnabled && instancedAvailable) {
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
        try {
            if (mode == SessionMode.INSTANCED) {
                GL20.glUseProgram(0);
                bindVertexArray(savedPrevVao);
                if (sessionTouchedArrayBuffer) {
                    bindBuffer(GL15.GL_ARRAY_BUFFER, savedPrevArrayBuffer);
                }
                if (sessionMaxTouchedSlot > 1) {
                    for (int slot = 1; slot < sessionMaxTouchedSlot; slot++) {
                        GL13.glActiveTexture(GL13.GL_TEXTURE0 + slot);
                        GL11.glBindTexture(GL11.GL_TEXTURE_2D, state.boundTex2d(slot));
                    }
                    GL13.glActiveTexture(GL13.GL_TEXTURE0);
                }
                if (sessionHasLastBoundTex) {
                    if (!sessionTex0Known || sessionTex0 != sessionLastBoundTex) {
                        GL11.glBindTexture(GL11.GL_TEXTURE_2D, sessionLastBoundTex);
                    }
                    state.onBindTexture(GL11.GL_TEXTURE_2D, sessionLastBoundTex);
                }
            } else {
                GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
                GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
                bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, savedPrevVao0ElementBuffer);
                bindBuffer(GL15.GL_ARRAY_BUFFER, savedPrevArrayBuffer);
                if (savedPrevVao != 0) {
                    bindVertexArray(savedPrevVao);
                }
                if (sessionHasLastBoundTex) {
                    state.onBindTexture(GL11.GL_TEXTURE_2D, sessionLastBoundTex);
                }
            }
            GL11.glDisable(GL11.GL_BLEND);
            if (sessionHasColor) {
                GL11.glColor4ub(lastR, lastG, lastB, lastA);
            }
        } finally {
            sessionTouchedArrayBuffer = false;
            sessionBlendKnown = false;
            sessionTex0Known = false;
            sessionMaxTouchedSlot = 0;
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
        savedPrevVao = state.boundVao();
        savedPrevArrayBuffer = BridgeSupport.executedArrayBufferBinding();
        sessionTouchedArrayBuffer = false;
        sessionBlendKnown = false;
        sessionTex0Known = false;
        sessionMaxTouchedSlot = 0;
        sessionHasLastBoundTex = false;
        sessionHasColor = false;

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        bindVertexArray(spriteVao);
        GL20.glUseProgram(spriteProgram);
        sessionMode = SessionMode.INSTANCED;
    }

    private void beginVboSession(final RenderExecutionState state) {
        if (sessionMode == SessionMode.VBO) {
            return;
        }
        if (sessionMode != SessionMode.NONE) {
            endSpriteSession(state);
        }
        savedPrevVao = state.boundVao();
        savedPrevArrayBuffer = BridgeSupport.executedArrayBufferBinding();
        savedPrevVao0ElementBuffer = state.vao0ElementArrayBufferBinding();
        sessionBlendKnown = false;
        sessionTex0Known = false;
        sessionHasLastBoundTex = false;
        sessionHasColor = false;

        if (savedPrevVao != 0) {
            bindVertexArray(0);
        }
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        bindBuffer(GL15.GL_ARRAY_BUFFER, quadVbo);
        bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, quadEbo);
        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
        sessionMode = SessionMode.VBO;
    }

    public void syncMatrixStackToGl() {
        if (!matrixStack.hasPendingState()) {
            return;
        }
        final int depth = matrixStack.depth();
        for (int layer = 0; layer <= depth; layer++) {
            if (layer > 0) {
                GL11.glPushMatrix();
            }
            if (matrixStack.isLayerDirty(layer)) {
                matrixStack.writeLayerDelta4x4(layer, matrixUploadBuf);
                GL11.glMultMatrix(matrixUploadBuf);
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

        final int blendSrc = planner.activeBlendSrc();
        final int blendDest = planner.activeBlendDest();
        if (!sessionBlendKnown || sessionBlendSrc != blendSrc || sessionBlendDest != blendDest) {
            GL11.glBlendFunc(blendSrc, blendDest);
            sessionBlendSrc = blendSrc;
            sessionBlendDest = blendDest;
            sessionBlendKnown = true;
        }

        if (bindTexture && slotCount > 0) {
            if (slotCount == 1) {
                final int tex0 = planner.slotTexture(0);
                if (!sessionTex0Known || sessionTex0 != tex0) {
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex0);
                    sessionTex0 = tex0;
                    sessionTex0Known = true;
                }
            } else {
                boolean unitDirty = false;
                try {
                    for (int slot = 0; slot < slotCount; slot++) {
                        final int tex = planner.slotTexture(slot);
                        if (slot == 0) {
                            if (!sessionTex0Known || sessionTex0 != tex) {
                                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                                sessionTex0 = tex;
                                sessionTex0Known = true;
                            }
                        } else {
                            GL13.glActiveTexture(GL13.GL_TEXTURE0 + slot);
                            unitDirty = true;
                            if (slot + 1 > sessionMaxTouchedSlot) {
                                sessionMaxTouchedSlot = slot + 1;
                            }
                            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                        }
                    }
                } finally {
                    if (unitDirty) {
                        GL13.glActiveTexture(GL13.GL_TEXTURE0);
                    }
                }
            }
            if (planner.hasLastBoundTexture()) {
                sessionLastBoundTex = planner.lastBoundTexture();
                sessionHasLastBoundTex = true;
            }
        } else if (!bindTexture && sessionHasLastBoundTex
                && (!sessionTex0Known || sessionTex0 != sessionLastBoundTex)) {
            // 同会话内 renderNoBind 必须采样前批最后一次逻辑绑定的纹理，而非停留在槽位 0 的旧纹理。
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, sessionLastBoundTex);
            sessionTex0 = sessionLastBoundTex;
            sessionTex0Known = true;
        }

        try {
            int byteOffset = 0;
            boolean usedPersistent = false;
            if (persistentInstanceActive && instanceMapped != null) {
                final int ringOffset = instanceRing.allocate(
                        bytes, this::createFence, this::waitAndDeleteFence);
                if (ringOffset != RingBufferAllocator.OVERFLOW) {
                    copyToMapped(stagingBuffer, bytes, instanceMapped, ringOffset);
                    byteOffset = ringOffset;
                    usedPersistent = true;
                }
            }

            if (!usedPersistent) {
                bindBuffer(GL15.GL_ARRAY_BUFFER, instanceVbo);
                sessionTouchedArrayBuffer = true;
                if (persistentInstanceActive) {
                    // 单批超出持久环单段时降级一次性暂存上传，不修改持久存储对象。
                    final int tempVbo = genBuffer();
                    try {
                        bindBuffer(GL15.GL_ARRAY_BUFFER, tempVbo);
                        stagingBuffer.position(0).limit(bytes);
                        bufferData(GL15.GL_ARRAY_BUFFER, stagingBuffer, GL15.GL_STREAM_DRAW);
                        configureInstanceAttribs(0L);
                        drawArraysInstanced(count);
                    } finally {
                        deleteBuffer(tempVbo);
                        bindBuffer(GL15.GL_ARRAY_BUFFER, instanceVbo);
                        configureInstanceAttribs(0L);
                    }
                    sessionHasColor = true;
                    return;
                }
                bufferDataNull(GL15.GL_ARRAY_BUFFER, bytes, GL15.GL_STREAM_DRAW);
                stagingBuffer.position(0).limit(bytes);
                bufferSubData(GL15.GL_ARRAY_BUFFER, 0L, stagingBuffer);
                configureInstanceAttribs(0L);
                drawArraysInstanced(count);
                sessionHasColor = true;
                return;
            }

            if (gl42BaseInstance || arbBaseInstance) {
                drawArraysInstancedBaseInstance(count, byteOffset / INSTANCE_STRIDE);
            } else {
                bindBuffer(GL15.GL_ARRAY_BUFFER, instanceVbo);
                sessionTouchedArrayBuffer = true;
                configureInstanceAttribs(byteOffset);
                drawArraysInstanced(count);
            }
            sessionHasColor = true;
        } finally {
            stagingBuffer.clear();
        }
    }

    private void flushVboFromInstances(final RenderExecutionState state, final int count) {
        final int bytes = count * QUAD_STRIDE;
        final boolean bindTexture = planner.activeBindTexture();

        if (!vboAvailable) {
            endSpriteSession(state);
            if (bindTexture && planner.slotCount() > 0) {
                final int tex = planner.slotTexture(0);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                state.onBindTexture(GL11.GL_TEXTURE_2D, tex);
            }
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(planner.activeBlendSrc(), planner.activeBlendDest());
            flushClientArraysFallback(count, BridgeSupport.executedArrayBufferBinding());
            return;
        }

        beginVboSession(state);

        if (bindTexture && planner.slotCount() > 0) {
            final int tex = planner.slotTexture(0);
            if (!sessionTex0Known || sessionTex0 != tex) {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                sessionTex0 = tex;
                sessionTex0Known = true;
            }
            sessionLastBoundTex = tex;
            sessionHasLastBoundTex = true;
        }

        final int blendSrc = planner.activeBlendSrc();
        final int blendDest = planner.activeBlendDest();
        if (!sessionBlendKnown || sessionBlendSrc != blendSrc || sessionBlendDest != blendDest) {
            GL11.glBlendFunc(blendSrc, blendDest);
            sessionBlendSrc = blendSrc;
            sessionBlendDest = blendDest;
            sessionBlendKnown = true;
        }

        try {
            if (persistentVboActive && vboMapped != null) {
                final int ringOffset = vboRing.allocate(
                        bytes, this::createFence, this::waitAndDeleteFence);
                if (ringOffset != RingBufferAllocator.OVERFLOW) {
                    expandInstancesToQuads(count, vboMapped, ringOffset);
                    drawVboQuadsPointersOnly(count, ringOffset);
                    sessionHasColor = true;
                    return;
                }
                final ByteBuffer expanded = ensureVboExpandCapacity(count);
                expandInstancesToQuads(count, expanded, 0);
                expanded.position(0).limit(bytes);
                final int tempVbo = genBuffer();
                try {
                    bindBuffer(GL15.GL_ARRAY_BUFFER, tempVbo);
                    bufferData(GL15.GL_ARRAY_BUFFER, expanded, GL15.GL_STREAM_DRAW);
                    drawVboQuadsPointersOnly(count, 0L);
                } finally {
                    deleteBuffer(tempVbo);
                    bindBuffer(GL15.GL_ARRAY_BUFFER, quadVbo);
                    expanded.clear();
                }
                sessionHasColor = true;
                return;
            }

            final ByteBuffer expanded = ensureVboExpandCapacity(count);
            expandInstancesToQuads(count, expanded, 0);
            expanded.position(0).limit(bytes);
            try {
                bufferDataNull(GL15.GL_ARRAY_BUFFER, bytes, GL15.GL_STREAM_DRAW);
                bufferSubData(GL15.GL_ARRAY_BUFFER, 0L, expanded);
                drawVboQuadsPointersOnly(count, 0L);
            } finally {
                expanded.clear();
            }
            sessionHasColor = true;
        } finally {
            stagingBuffer.clear();
        }
    }

    private void drawVboQuadsPointersOnly(final int quadCount, final long baseOffset) {
        GL11.glVertexPointer(2, GL11.GL_FLOAT, VERTEX_STRIDE, baseOffset);
        GL11.glTexCoordPointer(2, GL11.GL_FLOAT, VERTEX_STRIDE, baseOffset + 8L);
        GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, VERTEX_STRIDE, baseOffset + 16L);
        GL11.glDrawElements(GL11.GL_TRIANGLES, quadCount * 6, GL11.GL_UNSIGNED_SHORT, 0L);
    }

    private void flushClientArraysFallback(final int quadCount, final int prevArrayBuffer) {
        if (prevArrayBuffer != 0) {
            bindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        }
        final ByteBuffer expanded = ensureVboExpandCapacity(quadCount);
        expandInstancesToQuads(quadCount, expanded, 0);
        try {
            final int bytes = quadCount * QUAD_STRIDE;
            final ByteBuffer posView = expanded.duplicate().order(ByteOrder.nativeOrder());
            posView.position(0).limit(bytes);
            final ByteBuffer uvView = expanded.duplicate().order(ByteOrder.nativeOrder());
            uvView.position(8).limit(bytes);
            final ByteBuffer colView = expanded.duplicate().order(ByteOrder.nativeOrder());
            colView.position(16).limit(bytes);

            GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glVertexPointer(2, GL11.GL_FLOAT, VERTEX_STRIDE, posView);
            GL11.glTexCoordPointer(2, GL11.GL_FLOAT, VERTEX_STRIDE, uvView);
            GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, VERTEX_STRIDE, colView);
            GL11.glDrawArrays(GL11.GL_QUADS, 0, quadCount * 4);
        } finally {
            GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
            GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
            if (prevArrayBuffer != 0) {
                bindBuffer(GL15.GL_ARRAY_BUFFER, prevArrayBuffer);
            }
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glColor4ub(lastR, lastG, lastB, lastA);
            expanded.clear();
            stagingBuffer.clear();
        }
    }

    private void ensureInitialized() {
        final int epoch = contextEpoch.get();
        if (initializedContextEpoch == epoch) {
            return;
        }
        resetHandles();
        initializedContextEpoch = epoch;
        initializeResources();
    }

    private void resetHandles() {
        spriteProgram = 0;
        spriteVao = 0;
        instanceVbo = 0;
        instanceMapped = null;
        quadVbo = 0;
        quadEbo = 0;
        vboMapped = null;
        vboAvailable = false;
        instancedAvailable = false;
        persistentInstanceActive = false;
        persistentVboActive = false;
        instanceRing.reset();
        vboRing.reset();
        matrixStack.reset();
        planner.resetBatch();
        batchCount = 0;
        sessionMode = SessionMode.NONE;
        sessionTouchedArrayBuffer = false;
        sessionBlendKnown = false;
        sessionTex0Known = false;
        sessionMaxTouchedSlot = 0;
        sessionHasLastBoundTex = false;
        sessionHasColor = false;
        instancedFirstDrawLogged = false;
    }

    private void initializeResources() {
        final ContextCapabilities caps = GLContext.getCapabilities();
        BridgeSupport.executionState().configureStackLimits(
                GL11.glGetInteger(GL11.GL_MAX_TEXTURE_STACK_DEPTH),
                GL11.glGetInteger(GL11.GL_MAX_ATTRIB_STACK_DEPTH));
        gl15Vbo = caps.OpenGL15;
        arbVbo = caps.GL_ARB_vertex_buffer_object;
        gl30Vao = caps.OpenGL30;
        arbVao = caps.GL_ARB_vertex_array_object;
        gl31Instanced = caps.OpenGL31;
        arbInstanced = caps.GL_ARB_draw_instanced;
        gl33Divisor = caps.OpenGL33;
        arbDivisor = caps.GL_ARB_instanced_arrays;
        gl42BaseInstance = caps.OpenGL42;
        arbBaseInstance = caps.GL_ARB_base_instance;
        gl44BufferStorage = caps.OpenGL44;
        arbBufferStorage = caps.GL_ARB_buffer_storage;
        gl30MapRange = caps.OpenGL30;
        arbMapRange = caps.GL_ARB_map_buffer_range;
        gl32Sync = caps.OpenGL32;
        arbSync = caps.GL_ARB_sync;

        vboAvailable = gl15Vbo || arbVbo;
        final boolean persistentSupported = persistentConfigured
                && (gl44BufferStorage || arbBufferStorage)
                && (gl32Sync || arbSync)
                && (gl30MapRange || arbMapRange);

        final int prevVao = BridgeSupport.executionState().boundVao();
        final int prevArrayBuffer = BridgeSupport.executedArrayBufferBinding();
        final int prevVao0ElementBuffer = BridgeSupport.executionState().vao0ElementArrayBufferBinding();

        if (vboAvailable) {
            initVboResources(persistentSupported, prevVao, prevArrayBuffer, prevVao0ElementBuffer);
        }

        final boolean vaoSupported = gl30Vao || arbVao;
        final boolean instancedDrawSupported = gl31Instanced || arbInstanced;
        final boolean divisorSupported = gl33Divisor || arbDivisor;
        final int maxUnits = caps.OpenGL20
                ? GL11.glGetInteger(GL20.GL_MAX_TEXTURE_IMAGE_UNITS)
                : 1;
        maxTextureSlots = Math.min(SpriteBatchPlanner.MAX_TEXTURE_SLOTS, Math.max(1, maxUnits));

        if (instancedConfigured
                && vboAvailable
                && caps.OpenGL33
                && vaoSupported
                && instancedDrawSupported
                && divisorSupported
                && maxTextureSlots >= 8) {
            initInstancedResources(persistentSupported, prevVao, prevArrayBuffer);
        }

        planner = new SpriteBatchPlanner(
                instancedAvailable ? maxTextureSlots : 1,
                MAX_INSTANCED_BATCH,
                MAX_VBO_QUADS);

        LOGGER.debug("[SSOptimizer] Sprite 现代渲染管线已初始化：instanced=" + instancedAvailable
                + " (slots=" + maxTextureSlots + ", baseInstance=" + (gl42BaseInstance || arbBaseInstance)
                + ", persistent=" + persistentInstanceActive + ")"
                + ", vbo=" + vboAvailable + " (persistent=" + persistentVboActive + ")"
                + ", matrixFold=" + matrixFoldConfigured);
    }

    private void initVboResources(final boolean persistentSupported,
                                  final int prevVao, final int prevArrayBuffer, final int prevVao0ElementBuffer) {
        if (prevVao != 0) {
            bindVertexArray(0);
        }
        try {
            quadEbo = genBuffer();
            bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, quadEbo);
            final ByteBuffer idxBytes = ByteBuffer.allocateDirect(MAX_VBO_QUADS * 6 * Short.BYTES)
                    .order(ByteOrder.nativeOrder());
            final ShortBuffer idxBuf = idxBytes.asShortBuffer();
            for (int q = 0; q < MAX_VBO_QUADS; q++) {
                final short base = (short) (q * 4);
                idxBuf.put(base);
                idxBuf.put((short) (base + 1));
                idxBuf.put((short) (base + 2));
                idxBuf.put(base);
                idxBuf.put((short) (base + 2));
                idxBuf.put((short) (base + 3));
            }
            idxBytes.position(0).limit(MAX_VBO_QUADS * 6 * Short.BYTES);
            bufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, idxBytes, GL15.GL_STATIC_DRAW);

            quadVbo = genBuffer();
            bindBuffer(GL15.GL_ARRAY_BUFFER, quadVbo);
            if (persistentSupported) {
                vboMapped = allocatePersistentRing(GL15.GL_ARRAY_BUFFER, vboRing.totalBytes());
                persistentVboActive = vboMapped != null;
                if (!persistentVboActive) {
                    // glBufferStorage 创建的缓冲不可变，映射失败后必须销毁并重建可变 VBO 才能使用 glBufferData。
                    deleteBuffer(quadVbo);
                    quadVbo = genBuffer();
                    bindBuffer(GL15.GL_ARRAY_BUFFER, quadVbo);
                }
            }
            if (!persistentVboActive) {
                bufferDataNull(GL15.GL_ARRAY_BUFFER, INITIAL_STAGING_SPRITES * QUAD_STRIDE, GL15.GL_STREAM_DRAW);
            }
        } finally {
            bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, prevVao0ElementBuffer);
            bindBuffer(GL15.GL_ARRAY_BUFFER, prevArrayBuffer);
            if (prevVao != 0) {
                bindVertexArray(prevVao);
            }
        }
    }

    private void initInstancedResources(final boolean persistentSupported,
                                        final int prevVao, final int prevArrayBuffer) {
        final int program = compileSpriteShader(maxTextureSlots);
        if (program == 0) {
            LOGGER.error("[SSOptimizer] Sprite Instanced Shader 初始化失败，自动回退通用 VBO 后端");
            return;
        }
        spriteProgram = program;
        spriteVao = genVertexArray();
        instanceVbo = genBuffer();

        try {
            bindVertexArray(spriteVao);
            bindBuffer(GL15.GL_ARRAY_BUFFER, instanceVbo);
            if (persistentSupported) {
                instanceMapped = allocatePersistentRing(GL15.GL_ARRAY_BUFFER, instanceRing.totalBytes());
                persistentInstanceActive = instanceMapped != null;
                if (!persistentInstanceActive) {
                    deleteBuffer(instanceVbo);
                    instanceVbo = genBuffer();
                    bindBuffer(GL15.GL_ARRAY_BUFFER, instanceVbo);
                }
            }
            if (!persistentInstanceActive) {
                bufferDataNull(GL15.GL_ARRAY_BUFFER, INITIAL_STAGING_SPRITES * INSTANCE_STRIDE, GL15.GL_STREAM_DRAW);
            }
            configureInstanceAttribs(0L);
            for (int loc = 0; loc <= 5; loc++) {
                GL20.glEnableVertexAttribArray(loc);
                vertexAttribDivisor(loc, 1);
            }
            instancedAvailable = true;
        } finally {
            bindVertexArray(prevVao);
            bindBuffer(GL15.GL_ARRAY_BUFFER, prevArrayBuffer);
        }
    }

    private void configureInstanceAttribs(final long baseOffset) {
        GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, INSTANCE_STRIDE, baseOffset);
        GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, INSTANCE_STRIDE, baseOffset + 8L);
        GL20.glVertexAttribPointer(2, 2, GL11.GL_FLOAT, false, INSTANCE_STRIDE, baseOffset + 16L);
        GL20.glVertexAttribPointer(3, 4, GL11.GL_FLOAT, false, INSTANCE_STRIDE, baseOffset + 24L);
        GL20.glVertexAttribPointer(4, 4, GL11.GL_UNSIGNED_BYTE, true, INSTANCE_STRIDE, baseOffset + 40L);
        GL20.glVertexAttribPointer(5, 1, GL11.GL_FLOAT, false, INSTANCE_STRIDE, baseOffset + 44L);
    }

    private ByteBuffer allocatePersistentRing(final int target, final int totalBytes) {
        final int storageFlags = GL30.GL_MAP_WRITE_BIT | GL44.GL_MAP_PERSISTENT_BIT | GL44.GL_MAP_COHERENT_BIT;
        if (gl44BufferStorage) {
            GL44.glBufferStorage(target, totalBytes, storageFlags);
        } else {
            ARBBufferStorage.glBufferStorage(target, totalBytes, storageFlags);
        }
        final ByteBuffer mapped = gl30MapRange
                ? GL30.glMapBufferRange(target, 0L, totalBytes, storageFlags, null)
                : ARBMapBufferRange.glMapBufferRange(target, 0L, totalBytes, storageFlags, null);
        if (mapped == null) {
            LOGGER.warn("[SSOptimizer] glMapBufferRange 持久映射返回 null（bytes=" + totalBytes
                    + "），销毁不可变 VBO 并回退 glBufferData orphaning");
            return null;
        }
        return mapped.order(ByteOrder.nativeOrder());
    }

    private int compileSpriteShader(final int slotCount) {
        final String fragmentSource = buildFragmentShaderSource(slotCount);
        final int vs = compileShaderStage(GL20.GL_VERTEX_SHADER, VERTEX_SHADER_SOURCE);
        if (vs == 0) {
            return 0;
        }
        final int fs = compileShaderStage(GL20.GL_FRAGMENT_SHADER, fragmentSource);
        if (fs == 0) {
            GL20.glDeleteShader(vs);
            return 0;
        }
        final int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vs);
        GL20.glAttachShader(program, fs);
        GL20.glLinkProgram(program);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);

        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            final String log = GL20.glGetProgramInfoLog(program, 4096);
            LOGGER.error("[SSOptimizer] Sprite Instanced Shader 链接失败:\n" + log);
            GL20.glDeleteProgram(program);
            return 0;
        }

        final int prevProgram = BridgeSupport.executionState().activeProgram();
        GL20.glUseProgram(program);
        for (int i = 0; i < slotCount; i++) {
            final int loc = GL20.glGetUniformLocation(program, "uTextures[" + i + "]");
            if (loc >= 0) {
                GL20.glUniform1i(loc, i);
            }
        }
        GL20.glUseProgram(prevProgram);
        return program;
    }

    private static int compileShaderStage(final int type, final String source) {
        final int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            final String log = GL20.glGetShaderInfoLog(shader, 4096);
            LOGGER.error("[SSOptimizer] Sprite Shader 编译失败 (type=0x"
                    + Integer.toHexString(type) + "):\n" + log);
            GL20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    public static String buildFragmentShaderSource(final int slotCount) {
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
        sb.append("    fragColor = texel * vColor;\n");
        sb.append("}\n");
        return sb.toString();
    }

    private void ensureStagingCapacity(final int requiredSprites) {
        if (requiredSprites <= stagingCapacitySprites) {
            return;
        }
        int next = stagingCapacitySprites * 2;
        while (next < requiredSprites) {
            next *= 2;
        }
        final ByteBuffer grown = ByteBuffer.allocateDirect(next * INSTANCE_STRIDE).order(ByteOrder.nativeOrder());
        final int usedBytes = batchCount * INSTANCE_STRIDE;
        stagingBuffer.position(0).limit(usedBytes);
        grown.put(stagingBuffer);
        grown.clear();
        stagingBuffer = grown;
        stagingCapacitySprites = next;
    }

    private ByteBuffer ensureVboExpandCapacity(final int requiredSprites) {
        if (vboExpandBuffer != null && requiredSprites <= vboExpandCapacitySprites) {
            return vboExpandBuffer;
        }
        int next = Math.max(INITIAL_STAGING_SPRITES, vboExpandCapacitySprites * 2);
        while (next < requiredSprites) {
            next *= 2;
        }
        vboExpandBuffer = ByteBuffer.allocateDirect(next * QUAD_STRIDE).order(ByteOrder.nativeOrder());
        vboExpandCapacitySprites = next;
        return vboExpandBuffer;
    }

    private static void copyToMapped(final ByteBuffer src, final int bytes,
                                     final ByteBuffer mapped, final int mappedOffset) {
        src.position(0).limit(bytes);
        final ByteBuffer dst = mapped.duplicate();
        dst.position(mappedOffset).limit(mappedOffset + bytes);
        dst.put(src);
        src.clear();
    }

    private GLSync createFence() {
        return gl32Sync
                ? GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
                : ARBSync.glFenceSync(ARBSync.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    private void deleteFence(final GLSync fence) {
        if (fence == null) {
            return;
        }
        if (gl32Sync) {
            GL32.glDeleteSync(fence);
        } else {
            ARBSync.glDeleteSync(fence);
        }
    }

    private void waitAndDeleteFence(final GLSync fence) {
        if (fence == null) {
            return;
        }
        try {
            int result;
            if (gl32Sync) {
                result = GL32.glClientWaitSync(fence, GL32.GL_SYNC_FLUSH_COMMANDS_BIT, FENCE_WAIT_TIMEOUT_NANOS);
            } else {
                result = ARBSync.glClientWaitSync(fence, ARBSync.GL_SYNC_FLUSH_COMMANDS_BIT, FENCE_WAIT_TIMEOUT_NANOS);
            }
            if (result != GL32.GL_ALREADY_SIGNALED && result != GL32.GL_CONDITION_SATISFIED) {
                LOGGER.warn("[SSOptimizer] Sprite 持久环缓冲等待 GPU fence 返回非完成状态: 0x"
                        + Integer.toHexString(result));
            }
        } finally {
            deleteFence(fence);
        }
    }

    private int genBuffer() {
        return gl15Vbo ? GL15.glGenBuffers() : ARBBufferObject.glGenBuffersARB();
    }

    private void deleteBuffer(final int id) {
        if (gl15Vbo) {
            GL15.glDeleteBuffers(id);
        } else {
            ARBBufferObject.glDeleteBuffersARB(id);
        }
    }

    private void bindBuffer(final int target, final int id) {
        if (gl15Vbo) {
            GL15.glBindBuffer(target, id);
        } else {
            ARBBufferObject.glBindBufferARB(target, id);
        }
    }

    private void bufferData(final int target, final ByteBuffer data, final int usage) {
        if (gl15Vbo) {
            GL15.glBufferData(target, data, usage);
        } else {
            ARBBufferObject.glBufferDataARB(target, data, usage);
        }
    }

    private void bufferDataNull(final int target, final long size, final int usage) {
        if (gl15Vbo) {
            GL15.glBufferData(target, size, usage);
        } else {
            ARBBufferObject.glBufferDataARB(target, size, usage);
        }
    }

    private void bufferSubData(final int target, final long offset, final ByteBuffer data) {
        if (gl15Vbo) {
            GL15.glBufferSubData(target, offset, data);
        } else {
            ARBBufferObject.glBufferSubDataARB(target, offset, data);
        }
    }

    private int genVertexArray() {
        return gl30Vao ? GL30.glGenVertexArrays() : ARBVertexArrayObject.glGenVertexArrays();
    }

    private void bindVertexArray(final int vao) {
        if (gl30Vao) {
            GL30.glBindVertexArray(vao);
        } else if (arbVao) {
            ARBVertexArrayObject.glBindVertexArray(vao);
        }
    }

    private void vertexAttribDivisor(final int index, final int divisor) {
        if (gl33Divisor) {
            GL33.glVertexAttribDivisor(index, divisor);
        } else {
            ARBInstancedArrays.glVertexAttribDivisorARB(index, divisor);
        }
    }

    private void drawArraysInstanced(final int instanceCount) {
        if (gl31Instanced) {
            GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 4, instanceCount);
        } else {
            ARBDrawInstanced.glDrawArraysInstancedARB(GL11.GL_TRIANGLE_STRIP, 0, 4, instanceCount);
        }
    }

    private void drawArraysInstancedBaseInstance(final int instanceCount, final int baseInstance) {
        if (gl42BaseInstance) {
            GL42.glDrawArraysInstancedBaseInstance(GL11.GL_TRIANGLE_STRIP, 0, 4, instanceCount, baseInstance);
        } else {
            ARBBaseInstance.glDrawArraysInstancedBaseInstance(GL11.GL_TRIANGLE_STRIP, 0, 4, instanceCount, baseInstance);
        }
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
        if (state.isAlphaTestEnabled()) {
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
        if (!statsEnabled && !traceBreaksEnabled) {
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
        if (statsEnabled && statVboDraws > 0) {
            msg.append(String.format(
                    ", vboReasons(prog=%d pipe=%d matMode=%d texUnit=%d texMat=%d alpha=%d fog=%d texEnv=%d)",
                    statVboReasonProg, statVboReasonPipe, statVboReasonMatMode, statVboReasonTexUnit,
                    statVboReasonTexMat, statVboReasonAlpha, statVboReasonFog, statVboReasonTexEnv));
        }
        if (traceBreaksEnabled) {
            msg.append(String.format(
                    ", flushReasons(endOfBatch=%d opDraw=%d nonSpriteState=%d blend=%d bindTex=%d"
                            + " clamp=%d mode=%d slotFull=%d batchFull=%d matrixSync=%d uniform=%d)",
                    flushReasonCounts[SpriteBatchPlanner.FlushReason.END_OF_BATCH.ordinal()],
                    flushReasonCounts[SpriteBatchPlanner.FlushReason.OP_DRAW.ordinal()],
                    flushReasonCounts[SpriteBatchPlanner.FlushReason.NON_SPRITE_STATE.ordinal()],
                    flushReasonCounts[SpriteBatchPlanner.FlushReason.BLEND_CHANGE.ordinal()],
                    flushReasonCounts[SpriteBatchPlanner.FlushReason.BIND_TEX_CHANGE.ordinal()],
                    flushReasonCounts[SpriteBatchPlanner.FlushReason.CLAMP.ordinal()],
                    flushReasonCounts[SpriteBatchPlanner.FlushReason.MODE_SWITCH.ordinal()],
                    flushReasonCounts[SpriteBatchPlanner.FlushReason.SLOT_FULL.ordinal()],
                    flushReasonCounts[SpriteBatchPlanner.FlushReason.BATCH_FULL.ordinal()],
                    flushReasonCounts[SpriteBatchPlanner.FlushReason.MATRIX_SYNC.ordinal()],
                    flushReasonCounts[SpriteBatchPlanner.FlushReason.UNIFORM.ordinal()]));
            Arrays.fill(flushReasonCounts, 0);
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

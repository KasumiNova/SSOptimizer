package github.kasuminova.flare2d.bridge.opengl.sprite;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.bridge.opengl.batch.LegacyFixedFunctionDraw;
import github.kasuminova.flare2d.bridge.opengl.runtime.GlBridgeRuntime;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDriverProfile;
import github.kasuminova.flare2d.bridge.opengl.state.RenderExecutionState;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.RingSliceCursor;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import github.kasuminova.ssoptimizer.util.buffer.ResizableDirectBuffer;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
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
        QUAD_MULTI,
        VBO
    }

    private static final int INSTANCED_MIN_BATCH = 3;
    private static final int INSTANCE_STRIDE     = 48;
    private static final int VERTEX_STRIDE       = 20;
    private static final int QUAD_STRIDE         = VERTEX_STRIDE * 4;

    private static final int QUAD_MULTI_SLOTS         = 4;
    private static final int QUAD_MULTI_VERTEX_STRIDE = 24;
    private static final int QUAD_MULTI_QUAD_STRIDE   = QUAD_MULTI_VERTEX_STRIDE * 4;

    private static final int MAX_VBO_QUADS           = 16383;
    private static final int MAX_INSTANCED_BATCH     = 43690;
    private static final int INITIAL_STAGING_SPRITES = 4096;

    private static final int MAX_DEFERRED_VBO_QUADS   = 4096;
    private static final int MAX_DEFERRED_VBO_BATCHES = 256;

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

    private static final String QUAD_MULTI_VERTEX_SHADER_SOURCE = """
            #version 330 compatibility
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            layout(location = 2) in vec4 aColor;
            layout(location = 3) in float aTexSlot;

            out vec2 vUv;
            out vec4 vColor;
            flat out int vTexSlot;
            flat out int vBlendMode;

            void main() {
                gl_Position = gl_ModelViewProjectionMatrix * vec4(aPos, 0.0, 1.0);
                vUv = aUv;
                vColor = aColor;
                int raw = int(aTexSlot + 0.5);
                vTexSlot = raw & 15;
                vBlendMode = raw >> 4;
            }
            """;

    private static final String QUAD_MULTI_SAMPLE_FN = """
            vec4 sampleTex(int slot, vec2 uv) {
                if (slot < 2) {
                    return slot == 0 ? texture(uTextures[0], uv) : texture(uTextures[1], uv);
                }
                return slot == 2 ? texture(uTextures[2], uv) : texture(uTextures[3], uv);
            }
            """;

    private static final String QUAD_MULTI_FRAGMENT_SHADER_SOURCE = """
            #version 330 compatibility
            uniform sampler2D uTextures[4];

            in vec2 vUv;
            in vec4 vColor;
            flat in int vTexSlot;
            flat in int vBlendMode;

            out vec4 fragColor;

            """ + QUAD_MULTI_SAMPLE_FN + """
            void main() {
                vec4 c = sampleTex(vTexSlot, vUv) * vColor;
                if (vBlendMode == 0) {
                    fragColor = vec4(c.rgb * c.a, c.a);
                } else if (vBlendMode == 1) {
                    fragColor = vec4(c.rgb * c.a, 0.0);
                } else {
                    fragColor = c;
                }
            }
            """;

    private static final String QUAD_MULTI_ALPHA_TEST_FRAGMENT_SHADER_SOURCE = """
            #version 330 compatibility
            uniform sampler2D uTextures[4];

            in vec2 vUv;
            in vec4 vColor;
            flat in int vTexSlot;
            flat in int vBlendMode;

            out vec4 fragColor;

            """ + QUAD_MULTI_SAMPLE_FN + """
            void main() {
                vec4 c = sampleTex(vTexSlot, vUv) * vColor;
                if (c.a == 0.0) {
                    discard;
                }
                if (vBlendMode == 0) {
                    fragColor = vec4(c.rgb * c.a, c.a);
                } else if (vBlendMode == 1) {
                    fragColor = vec4(c.rgb * c.a, 0.0);
                } else {
                    fragColor = c;
                }
            }
            """;

    private static final VertexLayout QUAD_MULTI_VERTEX_LAYOUT = VertexLayout.builder(QUAD_MULTI_VERTEX_STRIDE)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .attribute(2, 4, GL11.GL_UNSIGNED_BYTE, true, 16, 0)
            .floatAttribute(3, 1, 20, 0)
            .build();

    private static final BlendMode BLEND_ALPHA_INHERIT_EQ         = BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    private static final BlendMode BLEND_ADDITIVE_INHERIT_EQ      = BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
    private static final BlendMode BLEND_PREMULTIPLIED_INHERIT_EQ = BlendMode.ofInheritingEquation(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);

    private final boolean instancedConfigured = GlBridgeRuntime.isSpriteInstancedEnabled();

    private final FlareGlHost host;

    private final AtomicInteger contextEpoch = new AtomicInteger(1);

    private int initializedContextEpoch;

    private final SpriteMatrixStack matrixStack     = new SpriteMatrixStack();
    private final FloatBuffer       matrixUploadBuf = DirectBufferPool.allocatePermanent(16 * Float.BYTES)
            .asFloatBuffer();

    private final SpriteBatchPlanner.PlanResult planResult = new SpriteBatchPlanner.PlanResult();

    private final float[] basisScratch   = new float[6];
    private final int[]   texSlotScratch = new int[SpriteBatchPlanner.MAX_TEXTURE_SLOTS];

    private final StreamingRingBuffer.BufferWriter vboQuadWriter   = this::expandPendingInstancesToQuads;
    private final StreamingRingBuffer.BufferWriter quadMultiWriter = this::expandPendingInstancesToSlottedQuads;

    private SpriteBatchPlanner planner = new SpriteBatchPlanner(16, MAX_INSTANCED_BATCH, MAX_VBO_QUADS);

    private @Nullable RenderPipeline spriteInstancedPipeline;
    private @Nullable RenderPipeline spriteAlphaTestPipeline;
    private @Nullable RenderPipeline spriteQuadMultiPipeline;
    private @Nullable RenderPipeline spriteQuadMultiAlphaTestPipeline;

    private int registeredSlotCount;

    private boolean useBaseInstance;
    private boolean useDrawElementsBaseVertex;
    private boolean instancedAvailable;
    private boolean alphaTestInstancedAvailable;
    private boolean quadMultiAvailable;
    private boolean quadMultiAlphaTestAvailable;
    private int     maxTextureSlots = 1;
    private int     quadEbo;

    private final ResizableDirectBuffer stagingOwner = new ResizableDirectBuffer();

    private @Nullable ByteBuffer stagingBuffer;

    private int stagingCapacitySprites;
    private int batchCount;
    private int pendingVboExpandCount;

    private byte lastR;
    private byte lastG;
    private byte lastB;
    private byte lastA;

    private SessionMode sessionMode = SessionMode.NONE;
    private int         sessionVboBoundBuffer;
    private int         sessionVboPointersVbo;
    private boolean     sessionBlendKnown;
    private int         sessionBlendSrc;
    private int         sessionBlendDest;
    private boolean     sessionVboTex0Known;
    private int         sessionVboTex0;
    private boolean     sessionHasLastBoundTex;
    private int         sessionLastBoundTex;
    private boolean     sessionHasColor;

    // 非持久流缓冲下的堆内 VBO 子批次暂存，将同会话内多个不同纹理/混合的 Sprite 合并为单次 glMapBufferRange 上传。
    private @Nullable ByteBuffer deferredVboQuadBuf;

    private final boolean[] deferredVboBindTex    = new boolean[MAX_DEFERRED_VBO_BATCHES];
    private final int[]     deferredVboTexId      = new int[MAX_DEFERRED_VBO_BATCHES];
    private final int[]     deferredVboBlendSrc   = new int[MAX_DEFERRED_VBO_BATCHES];
    private final int[]     deferredVboBlendDest  = new int[MAX_DEFERRED_VBO_BATCHES];
    private final int[]     deferredVboQuadCounts = new int[MAX_DEFERRED_VBO_BATCHES];

    private int deferredVboBatchCount;
    private int deferredVboTotalQuads;

    private final StreamingRingBuffer.BufferWriter deferredVboWriter = this::copyDeferredVboQuadsToGpu;

    // 非持久流缓冲下的堆内 QUAD_MULTI 子批次暂存，将多个 4 槽精灵批合并为单次 glMapBufferRange 上传。
    private @Nullable ByteBuffer deferredQuadMultiBuf;

    private final @Nullable RenderPipeline[] deferredQuadMultiPipelines = new RenderPipeline[MAX_DEFERRED_VBO_BATCHES];
    private final @Nullable BlendMode[]      deferredQuadMultiBlends    = new BlendMode[MAX_DEFERRED_VBO_BATCHES];

    private final int[]     deferredQuadMultiLastBlendSrc  = new int[MAX_DEFERRED_VBO_BATCHES];
    private final int[]     deferredQuadMultiLastBlendDest = new int[MAX_DEFERRED_VBO_BATCHES];
    private final int[]     deferredQuadMultiTexIds        = new int[MAX_DEFERRED_VBO_BATCHES * QUAD_MULTI_SLOTS];
    private final int[]     deferredQuadMultiTexCounts     = new int[MAX_DEFERRED_VBO_BATCHES];
    private final boolean[] deferredQuadMultiHasLastTex    = new boolean[MAX_DEFERRED_VBO_BATCHES];
    private final int[]     deferredQuadMultiLastTex       = new int[MAX_DEFERRED_VBO_BATCHES];
    private final int[]     deferredQuadMultiQuadCounts    = new int[MAX_DEFERRED_VBO_BATCHES];

    private int deferredQuadMultiBatchCount;
    private int deferredQuadMultiTotalQuads;

    private final StreamingRingBuffer.BufferWriter deferredQuadMultiWriter = this::copyDeferredQuadMultiQuadsToGpu;

    // 批级预展开预上传：在非持久 VBO 模式下将单个 VertexArrayBatch 内全部 OP_SPRITE 合并为单次 glMapBufferRange 上传。
    private static final int MAX_PRE_UPLOAD_BYTES = 1024 * 1024;

    private final SpriteMatrixStack simMatrixStack = new SpriteMatrixStack();

    private @Nullable ByteBuffer preUploadQuadBuf;
    private @Nullable RingSlice  preUploadedSlice;

    private int     preUploadWrittenCount;
    private boolean preUploadActive;
    private int     preUploadCursor;
    private int     preUploadBatchStart;

    private final StreamingRingBuffer.BufferWriter preUploadWriter = this::copyPreUploadedQuadsToGpu;

    private final RingSliceCursor renderThreadSliceCursor = new RingSliceCursor();

    private int cachedBlendSrc  = -1;
    private int cachedBlendDest = -1;

    private @Nullable BlendMode cachedBlendMode;

    private long    statSprites;
    private long    statDrawCalls;
    private long    statInstancedDraws;
    private long    statInstancedSlots;
    private long    statSmallBatchVboDraws;
    private long    statVboDraws;
    private long    statMatrixFolded;
    private int     statVboReasonProg;
    private int     statVboReasonPipe;
    private int     statVboReasonMatMode;
    private int     statVboReasonTexUnit;
    private int     statVboReasonTexMat;
    private int     statVboReasonAlpha;
    private int     statVboReasonFog;
    private int     statVboReasonTexEnv;
    private long    nextStatsLogNanos;
    private boolean instancedFirstDrawLogged;

    public ModernSpriteBackend() {
        this(BridgeSupport.flareHost());
    }

    ModernSpriteBackend(final FlareGlHost host) {
        this.host = Objects.requireNonNull(host, "host");
        final ByteBuffer initialStaging = stagingOwner.ensureCapacity(INITIAL_STAGING_SPRITES * INSTANCE_STRIDE);
        this.stagingBuffer = initialStaging;
        this.stagingCapacitySprites = initialStaging.capacity() / INSTANCE_STRIDE;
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
        endPreUploadBatch();
        contextEpoch.incrementAndGet();
    }

    public boolean hasPendingSprites() {
        return batchCount > 0 || deferredVboBatchCount > 0 || deferredQuadMultiBatchCount > 0;
    }

    public boolean isInSpriteSession() {
        return sessionMode != SessionMode.NONE;
    }

    public boolean hasPendingMatrixState() {
        return matrixStack.hasPendingState();
    }

    /**
     * 尝试启动当前批次的 Sprite 整批预展开（仅在非持久 VBO-only 模式下启用）。
     * 返回 {@code true} 时，调用方按顺序模拟矩阵并调用 {@link #stagePreUploadSprite}，
     * 完成后调用 {@link #commitPreUploadToGpu()} 一次性上传至环形 VBO。
     */
    public boolean beginPreUploadStaging(final int spriteCount) {
        if (spriteCount < 2) {
            return false;
        }
        ensureInitialized();
        if (instancedAvailable
                || quadMultiAvailable
                || host.streamingBuffer().isPersistent()
                || matrixStack.hasPendingState()
                || batchCount > 0
                || deferredVboBatchCount > 0) {
            return false;
        }
        final int maxBytes = Math.min(MAX_PRE_UPLOAD_BYTES,
                Math.max(65536, host.streamingBuffer().segmentSizeBytes() / 2));
        final long requiredBytes = (long) spriteCount * QUAD_STRIDE;
        if (requiredBytes <= 0L || requiredBytes > maxBytes) {
            return false;
        }
        ensurePreUploadQuadCapacity((int) requiredBytes);
        simMatrixStack.reset();
        preUploadWrittenCount = 0;
        preUploadedSlice = null;
        preUploadActive = false;
        preUploadCursor = 0;
        preUploadBatchStart = 0;
        return true;
    }

    public boolean simTryFoldPushMatrix(final boolean canFold) {
        return canFold && simMatrixStack.tryPush();
    }

    public boolean simTryFoldPopMatrix(final boolean canFold) {
        return canFold && simMatrixStack.tryPop();
    }

    public boolean simTryFoldTranslate(final boolean canFold, final float x, final float y, final float z) {
        return canFold && simMatrixStack.tryTranslate2d(x, y, z);
    }

    public boolean simTryFoldRotate(final boolean canFold, final float angleDeg,
                                    final float x, final float y, final float z) {
        return canFold && simMatrixStack.tryRotateZ(angleDeg, x, y, z);
    }

    public boolean simTryFoldScale(final boolean canFold, final float sx, final float sy, final float sz) {
        return canFold && simMatrixStack.tryScale2d(sx, sy, sz);
    }

    public void simResetMatrix() {
        simMatrixStack.reset();
    }

    public void stagePreUploadSprite(final int rgba,
                                     final float x, final float y, final float width, final float height,
                                     final float centerX, final float centerY, final float angleDeg,
                                     final float u, final float v, final float texWidth, final float texHeight) {
        simMatrixStack.computeSpriteBasis(x, y, width, height, centerX, centerY, angleDeg, basisScratch);
        final float ox = basisScratch[0];
        final float oy = basisScratch[1];
        final float ux = basisScratch[2];
        final float uy = basisScratch[3];
        final float vx = basisScratch[4];
        final float vy = basisScratch[5];
        final float u1 = u + texWidth;
        final float v1 = v + texHeight;
        final byte r = (byte) (rgba >>> 24);
        final byte g = (byte) (rgba >>> 16);
        final byte b = (byte) (rgba >>> 8);
        final byte a = (byte) rgba;
        final int db = preUploadWrittenCount * QUAD_STRIDE;
        final ByteBuffer preUploadBuf = Objects.requireNonNull(preUploadQuadBuf);
        writeVertex(preUploadBuf, db, ox, oy, u, v, r, g, b, a);
        writeVertex(preUploadBuf, db + VERTEX_STRIDE, ox + vx, oy + vy, u, v1, r, g, b, a);
        writeVertex(preUploadBuf, db + VERTEX_STRIDE * 2, ox + ux + vx, oy + uy + vy, u1, v1, r, g, b, a);
        writeVertex(preUploadBuf, db + VERTEX_STRIDE * 3, ox + ux, oy + uy, u1, v, r, g, b, a);
        preUploadWrittenCount++;
    }

    /**
     * 将已预展开的全部 Sprite 顶点一次性上传至共享流式 VBO，并在上传后立即还原兼容域缓冲绑定。
     */
    public void commitPreUploadToGpu() {
        if (preUploadWrittenCount <= 0) {
            endPreUploadBatch();
            return;
        }
        final GlStateTracker tracker = host.stateTracker();
        try {
            host.replaySession().ensureLegacy();
            tracker.captureLegacyArrayBufferIfUnknown();
            final StreamingRingBuffer sharedRing = host.streamingBuffer();
            final int totalBytes = preUploadWrittenCount * QUAD_STRIDE;
            final RingSlice slice = sharedRing.write(totalBytes, VERTEX_STRIDE, preUploadWriter);
            if (sharedRing.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(slice.bufferId());
                tracker.ensureLegacy();
            }
            preUploadedSlice = slice;
            preUploadCursor = 0;
            preUploadBatchStart = 0;
            preUploadActive = true;
        } catch (RuntimeException | Error failure) {
            endPreUploadBatch();
            throw failure;
        }
    }

    public void endPreUploadBatch() {
        preUploadActive = false;
        preUploadedSlice = null;
        preUploadCursor = 0;
        preUploadBatchStart = 0;
        preUploadWrittenCount = 0;
    }

    private void ensurePreUploadQuadCapacity(final int requiredBytes) {
        if (preUploadQuadBuf != null && preUploadQuadBuf.capacity() >= requiredBytes) {
            return;
        }
        int next = preUploadQuadBuf == null ? 64 * 1024 : preUploadQuadBuf.capacity();
        while (next < requiredBytes) {
            final int doubled = next << 1;
            next = doubled > next ? doubled : requiredBytes;
        }
        preUploadQuadBuf = ByteBuffer.allocate(next).order(ByteOrder.nativeOrder());
    }

    private void copyPreUploadedQuadsToGpu(final ByteBuffer dst, final int dstBase) {
        final int bytes = preUploadWrittenCount * QUAD_STRIDE;
        final ByteBuffer src = Objects.requireNonNull(preUploadQuadBuf);
        if (src.hasArray()) {
            dst.put(dstBase, src.array(), src.arrayOffset(), bytes);
        } else {
            dst.put(dstBase, src, 0, bytes);
        }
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
        final boolean canUseQuadMulti = !canUseInstanced
                && quadMultiAvailable
                && state.canUseInstancedShader()
                && (!state.isAlphaTestEnabled() || quadMultiAlphaTestAvailable);
        final SpriteBatchPlanner.Mode requestedMode;
        if (canUseInstanced) {
            requestedMode = SpriteBatchPlanner.Mode.INSTANCED;
        } else if (canUseQuadMulti) {
            requestedMode = SpriteBatchPlanner.Mode.QUAD_MULTI;
        } else {
            requestedMode = SpriteBatchPlanner.Mode.VBO;
        }
        final int targetSlots = requestedMode == SpriteBatchPlanner.Mode.QUAD_MULTI
                ? QUAD_MULTI_SLOTS
                : maxTextureSlots;
        if (requestedMode != SpriteBatchPlanner.Mode.VBO
                && state.availableTextureSlots(targetSlots) < targetSlots) {
            state.resolveUnknownTex2dBindingsIfNeeded(targetSlots);
        }
        final int allowedSlots = state.availableTextureSlots(targetSlots);

        planner.plan(requestedMode, allowedSlots, bindTexture, clamp, textureId, blendSrc, blendDest, planResult);
        if (planResult.flushBefore) {
            flushSpritesInternal(state, planResult.flushReason, !planResult.isolatedClamp);
        }

        if (planResult.isolatedClamp) {
            drawClampedSingle(state, requestedMode, bindTexture, textureId, rgba, blendSrc, blendDest,
                    x, y, width, height, centerX, centerY, angleDeg, u, v, texWidth, texHeight);
            return;
        }

        final int slot = planner.accept(requestedMode, bindTexture, textureId, blendSrc, blendDest);
        final int encodedSlot = requestedMode == SpriteBatchPlanner.Mode.QUAD_MULTI
                ? encodeQuadMultiSlot(slot, blendSrc, blendDest)
                : slot;
        appendSpriteInstance(encodedSlot, rgba, x, y, width, height, centerX, centerY, angleDeg,
                u, v, texWidth, texHeight);
    }

    static int encodeQuadMultiSlot(final int slot, final int blendSrc, final int blendDest) {
        if (blendSrc == GL11.GL_SRC_ALPHA && blendDest == GL11.GL_ONE_MINUS_SRC_ALPHA) {
            return slot;
        }
        if (blendSrc == GL11.GL_SRC_ALPHA && blendDest == GL11.GL_ONE) {
            return slot | 16;
        }
        return slot | 32;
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
                final int encodedSlot = mode == SpriteBatchPlanner.Mode.QUAD_MULTI
                        ? encodeQuadMultiSlot(slot, blendSrc, blendDest)
                        : slot;
                appendSpriteInstance(encodedSlot, rgba, x, y, width, height, centerX, centerY, angleDeg,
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

    /**
     * 统一按 48B 紧凑实例布局暂存，真正 flush 时再按批次规模和会话状态选择 Instanced 或 VBO。
     */
    private void appendSpriteInstance(final int texSlot, final int rgba,
                                      final float x, final float y, final float width, final float height,
                                      final float centerX, final float centerY, final float angleDeg,
                                      final float u, final float v, final float texWidth, final float texHeight) {
        final byte r = (byte) (rgba >>> 24);
        final byte g = (byte) (rgba >>> 16);
        final byte b = (byte) (rgba >>> 8);
        final byte a = (byte) rgba;
        lastR = r;
        lastG = g;
        lastB = b;
        lastA = a;

        if (preUploadActive) {
            if (batchCount == 0) {
                preUploadBatchStart = preUploadCursor;
            }
            preUploadCursor++;
            batchCount++;
            return;
        }

        matrixStack.computeSpriteBasis(x, y, width, height, centerX, centerY, angleDeg, basisScratch);
        final float ox = basisScratch[0];
        final float oy = basisScratch[1];
        final float ux = basisScratch[2];
        final float uy = basisScratch[3];
        final float vx = basisScratch[4];
        final float vy = basisScratch[5];

        ensureStagingCapacity(batchCount + 1);
        final ByteBuffer dst = Objects.requireNonNull(stagingBuffer);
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
        final ByteBuffer src = Objects.requireNonNull(stagingBuffer);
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

    private void expandPendingInstancesToSlottedQuads(final ByteBuffer dst, final int dstBase) {
        final ByteBuffer src = Objects.requireNonNull(stagingBuffer);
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
            final float slotMode = src.getFloat(sb + 44);
            final int db = dstBase + i * QUAD_MULTI_QUAD_STRIDE;
            writeSlottedVertex(dst, db, ox, oy, u0, v0, r, g, b, a, slotMode);
            writeSlottedVertex(dst, db + QUAD_MULTI_VERTEX_STRIDE, ox + vx, oy + vy, u0, v1, r, g, b, a, slotMode);
            writeSlottedVertex(dst, db + QUAD_MULTI_VERTEX_STRIDE * 2, ox + ux + vx, oy + uy + vy, u1, v1, r, g, b, a, slotMode);
            writeSlottedVertex(dst, db + QUAD_MULTI_VERTEX_STRIDE * 3, ox + ux, oy + uy, u1, v0, r, g, b, a, slotMode);
        }
    }

    private static void writeSlottedVertex(final ByteBuffer dst, final int offset,
                                           final float x, final float y, final float u, final float v,
                                           final byte r, final byte g, final byte b, final byte a,
                                           final float slotMode) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.put(offset + 16, r);
        dst.put(offset + 17, g);
        dst.put(offset + 18, b);
        dst.put(offset + 19, a);
        dst.putFloat(offset + 20, slotMode);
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
        flushSpritesInternal(state, reason, false);
    }

    private void flushSpritesInternal(final RenderExecutionState state,
                                      final SpriteBatchPlanner.@Nullable FlushReason reason,
                                      final boolean allowDeferVbo) {
        if (batchCount == 0) {
            if (!allowDeferVbo) {
                if (deferredVboBatchCount > 0) {
                    commitDeferredVboBatches(state);
                }
                if (deferredQuadMultiBatchCount > 0) {
                    commitDeferredQuadMultiBatches(state);
                }
            }
            return;
        }
        final int count = batchCount;
        final SpriteBatchPlanner.Mode plannedMode = planner.activeMode();
        final int slotCount = planner.slotCount();
        final boolean downgradeSmallVbo = shouldDowngradeToSmallBatchVbo(
                plannedMode,
                sessionMode == SessionMode.INSTANCED && deferredVboBatchCount == 0 && deferredQuadMultiBatchCount == 0,
                slotCount,
                count,
                INSTANCED_MIN_BATCH,
                true);
        try {
            if (plannedMode == SpriteBatchPlanner.Mode.INSTANCED && !downgradeSmallVbo) {
                if (deferredVboBatchCount > 0) {
                    commitDeferredVboBatches(state);
                }
                if (deferredQuadMultiBatchCount > 0) {
                    commitDeferredQuadMultiBatches(state);
                }
                final int usedSlots = Math.max(1, slotCount);
                flushInstanced(state, count);
                statInstancedDraws++;
                statInstancedSlots += usedSlots;
            } else if (plannedMode == SpriteBatchPlanner.Mode.QUAD_MULTI) {
                if (deferredVboBatchCount > 0) {
                    commitDeferredVboBatches(state);
                }
                final int usedSlots = Math.max(1, slotCount);
                if (allowDeferVbo && shouldDeferVboBatch(count)) {
                    enqueueDeferredQuadMultiBatch(state, count);
                } else if (deferredQuadMultiBatchCount > 0) {
                    if (deferredQuadMultiBatchCount < MAX_DEFERRED_VBO_BATCHES
                            && deferredQuadMultiTotalQuads + count <= MAX_DEFERRED_VBO_QUADS) {
                        enqueueDeferredQuadMultiBatch(state, count);
                        commitDeferredQuadMultiBatches(state);
                    } else {
                        commitDeferredQuadMultiBatches(state);
                        flushQuadMulti(state, count);
                    }
                } else {
                    flushQuadMulti(state, count);
                }
                statInstancedDraws++;
                statInstancedSlots += usedSlots;
            } else {
                if (deferredQuadMultiBatchCount > 0) {
                    commitDeferredQuadMultiBatches(state);
                }
                if (downgradeSmallVbo) {
                    statSmallBatchVboDraws++;
                } else {
                    if (GlBridgeRuntime.isSpriteStatsEnabled() && instancedAvailable) {
                        recordVboFallbackReason(state);
                    }
                    statVboDraws++;
                }
                if (preUploadActive) {
                    drawPreUploadedVboRange(state, preUploadBatchStart, count);
                } else if (allowDeferVbo && shouldDeferVboBatch(count)) {
                    enqueueDeferredVboBatch(state, count);
                } else if (deferredVboBatchCount > 0) {
                    if (deferredVboBatchCount < MAX_DEFERRED_VBO_BATCHES
                            && deferredVboTotalQuads + count <= MAX_DEFERRED_VBO_QUADS) {
                        enqueueDeferredVboBatch(state, count);
                        commitDeferredVboBatches(state);
                    } else {
                        commitDeferredVboBatches(state);
                        flushVboFromInstances(state, count);
                    }
                } else {
                    flushVboFromInstances(state, count);
                }
            }
            statSprites += count;
            statDrawCalls++;
            maybeLogStats();
        } finally {
            batchCount = 0;
            planner.resetBatch();
        }
    }

    private boolean shouldDeferVboBatch(final int count) {
        return count <= MAX_DEFERRED_VBO_QUADS && !host.streamingBuffer().isPersistent();
    }

    private void enqueueDeferredVboBatch(final RenderExecutionState state, final int count) {
        if (deferredVboBatchCount >= MAX_DEFERRED_VBO_BATCHES
                || deferredVboTotalQuads + count > MAX_DEFERRED_VBO_QUADS) {
            commitDeferredVboBatches(state);
        }
        final int neededBytes = Math.multiplyExact(deferredVboTotalQuads + count, QUAD_STRIDE);
        ensureDeferredVboQuadCapacity(neededBytes);
        final int dstBase = deferredVboTotalQuads * QUAD_STRIDE;
        pendingVboExpandCount = count;
        expandPendingInstancesToQuads(Objects.requireNonNull(deferredVboQuadBuf), dstBase);

        final int idx = deferredVboBatchCount++;
        final boolean bindTexture = planner.activeBindTexture();
        deferredVboBindTex[idx] = bindTexture && planner.slotCount() > 0;
        deferredVboTexId[idx] = deferredVboBindTex[idx] ? planner.slotTexture(0) : 0;
        deferredVboBlendSrc[idx] = planner.activeBlendSrc();
        deferredVboBlendDest[idx] = planner.activeBlendDest();
        deferredVboQuadCounts[idx] = count;
        deferredVboTotalQuads += count;

        if (deferredVboBatchCount >= MAX_DEFERRED_VBO_BATCHES
                || deferredVboTotalQuads >= MAX_DEFERRED_VBO_QUADS) {
            commitDeferredVboBatches(state);
        }
    }

    private void ensureDeferredVboQuadCapacity(final int requiredBytes) {
        if (deferredVboQuadBuf != null && deferredVboQuadBuf.capacity() >= requiredBytes) {
            return;
        }
        int next = deferredVboQuadBuf == null ? 64 * 1024 : deferredVboQuadBuf.capacity();
        while (next < requiredBytes) {
            final int doubled = next << 1;
            next = doubled > next ? doubled : requiredBytes;
        }
        final ByteBuffer grown = ByteBuffer.allocate(next).order(ByteOrder.nativeOrder());
        final int usedBytes = deferredVboTotalQuads * QUAD_STRIDE;
        if (deferredVboQuadBuf != null && usedBytes > 0) {
            grown.put(0, deferredVboQuadBuf, 0, usedBytes);
        }
        deferredVboQuadBuf = grown;
    }

    private void drawPreUploadedVboRange(final RenderExecutionState state,
                                         final int startSprite,
                                         final int count) {
        beginVboSession(state);

        final GlBackend backend = host.backend();
        final GlStateTracker tracker = host.stateTracker();
        final boolean bindTexture = planner.activeBindTexture();
        if (bindTexture && planner.slotCount() > 0) {
            applyVboSessionTexture(backend, tracker, planner.slotTexture(0));
        }
        applyVboSessionBlend(tracker, planner.activeBlendSrc(), planner.activeBlendDest());

        final RingSlice slice = Objects.requireNonNull(preUploadedSlice);
        final int bufferId = slice.bufferId();
        if (sessionVboBoundBuffer != bufferId) {
            tracker.captureLegacyArrayBufferIfUnknown();
            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
            tracker.onModernArrayBufferBound(bufferId);
            sessionVboBoundBuffer = bufferId;
        }
        if (useDrawElementsBaseVertex && slice.byteOffset() == (long) slice.baseElement() * VERTEX_STRIDE) {
            if (sessionVboPointersVbo != bufferId) {
                LegacyFixedFunctionDraw.setInterleavedPos2Uv2Color4Pointers(VERTEX_STRIDE, 0L);
                sessionVboPointersVbo = bufferId;
            }
            backend.drawElementsBaseVertex(
                    GL11.GL_TRIANGLES,
                    count * 6,
                    GL11.GL_UNSIGNED_SHORT,
                    0L,
                    slice.baseElement() + startSprite * 4);
        } else {
            drawVboQuadsPointersOnly(count, slice.byteOffset() + (long) startSprite * QUAD_STRIDE);
        }
        sessionHasColor = true;
    }

    private void copyDeferredVboQuadsToGpu(final ByteBuffer dst, final int dstBase) {
        final int bytes = deferredVboTotalQuads * QUAD_STRIDE;
        final ByteBuffer src = Objects.requireNonNull(deferredVboQuadBuf);
        if (src.hasArray()) {
            dst.put(dstBase, src.array(), src.arrayOffset(), bytes);
        } else {
            dst.put(dstBase, src, 0, bytes);
        }
    }

    private void commitDeferredVboBatches(final RenderExecutionState state) {
        if (deferredVboBatchCount == 0) {
            return;
        }
        final int subCount = deferredVboBatchCount;
        final int totalQuads = deferredVboTotalQuads;
        try {
            beginVboSession(state);

            final GlBackend backend = host.backend();
            final GlStateTracker tracker = host.stateTracker();
            final StreamingRingBuffer sharedRing = host.streamingBuffer();
            final int totalBytes = totalQuads * QUAD_STRIDE;
            tracker.captureLegacyArrayBufferIfUnknown();
            final RingSliceCursor chunkSlice = renderThreadSliceCursor;
            sharedRing.write(totalBytes, VERTEX_STRIDE, deferredVboWriter, chunkSlice);
            ensureVboBufferBoundForSession(backend, tracker, sharedRing, chunkSlice.bufferId());

            final boolean baseVertexReady = useDrawElementsBaseVertex
                    && chunkSlice.byteOffset() == (long) chunkSlice.baseElement() * VERTEX_STRIDE;
            if (baseVertexReady && sessionVboPointersVbo != chunkSlice.bufferId()) {
                LegacyFixedFunctionDraw.setInterleavedPos2Uv2Color4Pointers(VERTEX_STRIDE, 0L);
                sessionVboPointersVbo = chunkSlice.bufferId();
            }

            int quadOffset = 0;
            for (int i = 0; i < subCount; i++) {
                if (deferredVboBindTex[i]) {
                    applyVboSessionTexture(backend, tracker, deferredVboTexId[i]);
                }
                applyVboSessionBlend(tracker, deferredVboBlendSrc[i], deferredVboBlendDest[i]);
                final int subQuads = deferredVboQuadCounts[i];
                if (baseVertexReady) {
                    backend.drawElementsBaseVertex(
                            GL11.GL_TRIANGLES,
                            subQuads * 6,
                            GL11.GL_UNSIGNED_SHORT,
                            0L,
                            chunkSlice.baseElement() + quadOffset * 4);
                } else {
                    drawVboQuadsPointersOnly(subQuads, chunkSlice.byteOffset() + (long) quadOffset * QUAD_STRIDE);
                }
                sessionHasColor = true;
                quadOffset += subQuads;
            }
        } finally {
            deferredVboBatchCount = 0;
            deferredVboTotalQuads = 0;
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
        if (sessionMode == SessionMode.INSTANCED || sessionMode == SessionMode.QUAD_MULTI) {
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
        if (deferredVboBatchCount > 0) {
            commitDeferredVboBatches(state);
        }
        if (deferredQuadMultiBatchCount > 0) {
            commitDeferredQuadMultiBatches(state);
        }
        if (sessionMode == SessionMode.NONE) {
            return;
        }
        final SessionMode mode = sessionMode;
        sessionMode = SessionMode.NONE;
        final GlStateTracker tracker = host.stateTracker();
        try {
            if (mode == SessionMode.INSTANCED || mode == SessionMode.QUAD_MULTI) {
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
            sessionVboPointersVbo = 0;
            sessionBlendKnown = false;
            sessionVboTex0Known = false;
            sessionHasLastBoundTex = false;
            sessionHasColor = false;
        }
    }

    private void beginInstancedSession(final RenderExecutionState state) {
        beginShaderSession(state, SessionMode.INSTANCED);
    }

    private void beginShaderSession(final RenderExecutionState state, final SessionMode targetMode) {
        if (sessionMode == targetMode) {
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
        sessionMode = targetMode;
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
        sessionVboPointersVbo = 0;
        sessionBlendKnown = false;
        sessionVboTex0Known = false;
        sessionHasLastBoundTex = false;
        sessionHasColor = false;

        tracker.setModernVao(0);
        tracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0);
        tracker.setModernTexture2dEnabled(0, true);
        tracker.setModernClientActiveTextureUnit(GL13.GL_TEXTURE0);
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
        final RenderPipeline pipeline = Objects.requireNonNull(state.isAlphaTestEnabled()
                ? spriteAlphaTestPipeline
                : spriteInstancedPipeline);

        final StreamingRingBuffer sharedRing = host.streamingBuffer();
        tracker.captureLegacyArrayBufferIfUnknown();
        final RingSlice slice = sharedRing.upload(Objects.requireNonNull(stagingBuffer), 0, bytes, INSTANCE_STRIDE);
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
                useBaseInstance);
        sessionHasColor = true;
    }

    private void flushQuadMulti(final RenderExecutionState state, final int count) {
        final int bytes = count * QUAD_MULTI_QUAD_STRIDE;
        final boolean bindTexture = planner.activeBindTexture();
        final int slotCount = planner.slotCount();

        beginShaderSession(state, SessionMode.QUAD_MULTI);

        final GlStateTracker tracker = host.stateTracker();
        final RenderPipeline pipeline = Objects.requireNonNull(state.isAlphaTestEnabled()
                ? spriteQuadMultiAlphaTestPipeline
                : spriteQuadMultiPipeline);

        pendingVboExpandCount = count;
        final StreamingRingBuffer sharedRing = host.streamingBuffer();
        tracker.captureLegacyArrayBufferIfUnknown();
        final RingSliceCursor slice = renderThreadSliceCursor;
        sharedRing.write(bytes, QUAD_MULTI_VERTEX_STRIDE, quadMultiWriter, slice);
        if (sharedRing.lastUploadBoundArrayBuffer()) {
            tracker.onModernArrayBufferBound(slice.bufferId());
        }

        final BlendMode effectiveBlend;
        if (planner.activeMergedAlphaAdd()) {
            effectiveBlend = BLEND_PREMULTIPLIED_INHERIT_EQ;
        } else {
            effectiveBlend = blendModeFor(planner.activeBlendSrc(), planner.activeBlendDest());
        }
        // 回写最后一条精灵的原始混合因子以与录制侧 StateDedup 保持一致，退出现代域时由 ensureLegacy 恢复底层 GL 状态。
        sessionBlendSrc = planner.lastBlendSrc();
        sessionBlendDest = planner.lastBlendDest();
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

        host.replaySession().submitIndexed(
                pipeline,
                slice,
                quadEbo,
                count * 6,
                GL11.GL_UNSIGNED_SHORT,
                0L,
                0,
                useDrawElementsBaseVertex,
                effectiveBlend,
                StencilMode.INHERIT,
                AlphaTestMode.DISABLED,
                texSlotScratch,
                texCount);
        sessionHasColor = true;
    }

    private void enqueueDeferredQuadMultiBatch(final RenderExecutionState state, final int count) {
        if (deferredQuadMultiBatchCount >= MAX_DEFERRED_VBO_BATCHES
                || deferredQuadMultiTotalQuads + count > MAX_DEFERRED_VBO_QUADS) {
            commitDeferredQuadMultiBatches(state);
        }
        final int neededBytes = Math.multiplyExact(deferredQuadMultiTotalQuads + count, QUAD_MULTI_QUAD_STRIDE);
        ensureDeferredQuadMultiCapacity(neededBytes);
        final int dstBase = deferredQuadMultiTotalQuads * QUAD_MULTI_QUAD_STRIDE;
        pendingVboExpandCount = count;
        expandPendingInstancesToSlottedQuads(Objects.requireNonNull(deferredQuadMultiBuf), dstBase);

        final int idx = deferredQuadMultiBatchCount++;
        deferredQuadMultiPipelines[idx] = state.isAlphaTestEnabled()
                ? spriteQuadMultiAlphaTestPipeline
                : spriteQuadMultiPipeline;
        deferredQuadMultiBlends[idx] = planner.activeMergedAlphaAdd()
                ? BLEND_PREMULTIPLIED_INHERIT_EQ
                : blendModeFor(planner.activeBlendSrc(), planner.activeBlendDest());
        deferredQuadMultiLastBlendSrc[idx] = planner.lastBlendSrc();
        deferredQuadMultiLastBlendDest[idx] = planner.lastBlendDest();

        final boolean bindTexture = planner.activeBindTexture();
        final int slotCount = planner.slotCount();
        final int texBase = idx * QUAD_MULTI_SLOTS;
        final boolean prevHasLastTex = idx > 0 ? deferredQuadMultiHasLastTex[idx - 1] : sessionHasLastBoundTex;
        final int prevLastTex = idx > 0 ? deferredQuadMultiLastTex[idx - 1] : sessionLastBoundTex;
        if (bindTexture && slotCount > 0) {
            for (int s = 0; s < slotCount; s++) {
                deferredQuadMultiTexIds[texBase + s] = planner.slotTexture(s);
            }
            deferredQuadMultiTexCounts[idx] = slotCount;
            if (planner.hasLastBoundTexture()) {
                deferredQuadMultiHasLastTex[idx] = true;
                deferredQuadMultiLastTex[idx] = planner.lastBoundTexture();
            } else {
                deferredQuadMultiHasLastTex[idx] = prevHasLastTex;
                deferredQuadMultiLastTex[idx] = prevLastTex;
            }
        } else if (!bindTexture && prevHasLastTex) {
            deferredQuadMultiTexIds[texBase] = prevLastTex;
            deferredQuadMultiTexCounts[idx] = 1;
            deferredQuadMultiHasLastTex[idx] = true;
            deferredQuadMultiLastTex[idx] = prevLastTex;
        } else {
            deferredQuadMultiTexCounts[idx] = 0;
            deferredQuadMultiHasLastTex[idx] = prevHasLastTex;
            deferredQuadMultiLastTex[idx] = prevLastTex;
        }

        deferredQuadMultiQuadCounts[idx] = count;
        deferredQuadMultiTotalQuads += count;

        if (deferredQuadMultiBatchCount >= MAX_DEFERRED_VBO_BATCHES
                || deferredQuadMultiTotalQuads >= MAX_DEFERRED_VBO_QUADS) {
            commitDeferredQuadMultiBatches(state);
        }
    }

    private void ensureDeferredQuadMultiCapacity(final int requiredBytes) {
        if (deferredQuadMultiBuf != null && deferredQuadMultiBuf.capacity() >= requiredBytes) {
            return;
        }
        int next = deferredQuadMultiBuf == null ? 64 * 1024 : deferredQuadMultiBuf.capacity();
        while (next < requiredBytes) {
            final int doubled = next << 1;
            next = doubled > next ? doubled : requiredBytes;
        }
        final ByteBuffer grown = ByteBuffer.allocate(next).order(ByteOrder.nativeOrder());
        final int usedBytes = deferredQuadMultiTotalQuads * QUAD_MULTI_QUAD_STRIDE;
        if (deferredQuadMultiBuf != null && usedBytes > 0) {
            grown.put(0, deferredQuadMultiBuf, 0, usedBytes);
        }
        deferredQuadMultiBuf = grown;
    }

    private void copyDeferredQuadMultiQuadsToGpu(final ByteBuffer dst, final int dstBase) {
        final int bytes = deferredQuadMultiTotalQuads * QUAD_MULTI_QUAD_STRIDE;
        final ByteBuffer src = Objects.requireNonNull(deferredQuadMultiBuf);
        if (src.hasArray()) {
            dst.put(dstBase, src.array(), src.arrayOffset(), bytes);
        } else {
            dst.put(dstBase, src, 0, bytes);
        }
    }

    private void commitDeferredQuadMultiBatches(final RenderExecutionState state) {
        if (deferredQuadMultiBatchCount == 0) {
            return;
        }
        final int subCount = deferredQuadMultiBatchCount;
        final int totalQuads = deferredQuadMultiTotalQuads;
        try {
            beginShaderSession(state, SessionMode.QUAD_MULTI);

            final GlStateTracker tracker = host.stateTracker();
            final StreamingRingBuffer sharedRing = host.streamingBuffer();
            final int totalBytes = totalQuads * QUAD_MULTI_QUAD_STRIDE;
            tracker.captureLegacyArrayBufferIfUnknown();
            final RingSliceCursor chunkSlice = renderThreadSliceCursor;
            sharedRing.write(totalBytes, QUAD_MULTI_VERTEX_STRIDE, deferredQuadMultiWriter, chunkSlice);
            if (sharedRing.lastUploadBoundArrayBuffer()) {
                tracker.onModernArrayBufferBound(chunkSlice.bufferId());
            }

            int quadOffset = 0;
            for (int i = 0; i < subCount; i++) {
                final int subQuads = deferredQuadMultiQuadCounts[i];
                final int texCount = deferredQuadMultiTexCounts[i];
                final int texBase = i * QUAD_MULTI_SLOTS;
                for (int s = 0; s < texCount; s++) {
                    texSlotScratch[s] = deferredQuadMultiTexIds[texBase + s];
                }
                sessionBlendSrc = deferredQuadMultiLastBlendSrc[i];
                sessionBlendDest = deferredQuadMultiLastBlendDest[i];
                sessionBlendKnown = true;
                if (deferredQuadMultiHasLastTex[i]) {
                    sessionLastBoundTex = deferredQuadMultiLastTex[i];
                    sessionHasLastBoundTex = true;
                }
                host.replaySession().submitIndexed(
                        Objects.requireNonNull(deferredQuadMultiPipelines[i]),
                        chunkSlice,
                        quadEbo,
                        subQuads * 6,
                        GL11.GL_UNSIGNED_SHORT,
                        0L,
                        quadOffset * 4,
                        useDrawElementsBaseVertex,
                        Objects.requireNonNull(deferredQuadMultiBlends[i]),
                        StencilMode.INHERIT,
                        AlphaTestMode.DISABLED,
                        texSlotScratch,
                        texCount);
                sessionHasColor = true;
                quadOffset += subQuads;
            }
        } finally {
            Arrays.fill(deferredQuadMultiPipelines, 0, subCount, null);
            Arrays.fill(deferredQuadMultiBlends, 0, subCount, null);
            deferredQuadMultiBatchCount = 0;
            deferredQuadMultiTotalQuads = 0;
        }
    }

    private void flushVboFromInstances(final RenderExecutionState state, final int count) {
        final int bytes = count * QUAD_STRIDE;
        final boolean bindTexture = planner.activeBindTexture();

        beginVboSession(state);

        final GlBackend backend = host.backend();
        final GlStateTracker tracker = host.stateTracker();

        if (bindTexture && planner.slotCount() > 0) {
            applyVboSessionTexture(backend, tracker, planner.slotTexture(0));
        }

        applyVboSessionBlend(tracker, planner.activeBlendSrc(), planner.activeBlendDest());

        pendingVboExpandCount = count;
        final StreamingRingBuffer sharedRing = host.streamingBuffer();
        tracker.captureLegacyArrayBufferIfUnknown();
        final RingSliceCursor slice = renderThreadSliceCursor;
        sharedRing.write(bytes, VERTEX_STRIDE, vboQuadWriter, slice);
        ensureVboBufferBoundForSession(backend, tracker, sharedRing, slice.bufferId());

        if (useDrawElementsBaseVertex && slice.byteOffset() == (long) slice.baseElement() * VERTEX_STRIDE) {
            if (sessionVboPointersVbo != slice.bufferId()) {
                LegacyFixedFunctionDraw.setInterleavedPos2Uv2Color4Pointers(VERTEX_STRIDE, 0L);
                sessionVboPointersVbo = slice.bufferId();
            }
            backend.drawElementsBaseVertex(GL11.GL_TRIANGLES, count * 6, GL11.GL_UNSIGNED_SHORT, 0L, slice.baseElement());
        } else {
            drawVboQuadsPointersOnly(count, slice.byteOffset());
        }
        sessionHasColor = true;
    }

    private void applyVboSessionTexture(final GlBackend backend, final GlStateTracker tracker, final int tex) {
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

    private void applyVboSessionBlend(final GlStateTracker tracker, final int blendSrc, final int blendDest) {
        if (!sessionBlendKnown || sessionBlendSrc != blendSrc || sessionBlendDest != blendDest) {
            tracker.setModernBlend(blendModeFor(blendSrc, blendDest));
            sessionBlendSrc = blendSrc;
            sessionBlendDest = blendDest;
            sessionBlendKnown = true;
        }
    }

    private void ensureVboBufferBoundForSession(final GlBackend backend,
                                                final GlStateTracker tracker,
                                                final StreamingRingBuffer sharedRing,
                                                final int bufferId) {
        if (sharedRing.lastUploadBoundArrayBuffer()) {
            sessionVboBoundBuffer = bufferId;
            tracker.onModernArrayBufferBound(bufferId);
        } else if (sessionVboBoundBuffer != bufferId) {
            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
            sessionVboBoundBuffer = bufferId;
            tracker.onModernArrayBufferBound(bufferId);
        }
    }

    private void drawVboQuadsPointersOnly(final int quadCount, final long baseOffset) {
        sessionVboPointersVbo = 0;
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
        quadMultiAvailable = false;
        quadMultiAlphaTestAvailable = false;
        matrixStack.reset();
        planner.resetBatch();
        batchCount = 0;
        deferredVboBatchCount = 0;
        deferredVboTotalQuads = 0;
        Arrays.fill(deferredQuadMultiPipelines, 0, deferredQuadMultiBatchCount, null);
        Arrays.fill(deferredQuadMultiBlends, 0, deferredQuadMultiBatchCount, null);
        deferredQuadMultiBatchCount = 0;
        deferredQuadMultiTotalQuads = 0;
        sessionMode = SessionMode.NONE;
        sessionVboBoundBuffer = 0;
        sessionVboPointersVbo = 0;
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
        useDrawElementsBaseVertex = caps.drawElementsBaseVertex();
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
            } else if (instancedConfigured
                    && driverProfile.avoidInstancedSpriteShader()
                    && caps.gl33()
                    && maxTextureSlots >= QUAD_MULTI_SLOTS
                    && useDrawElementsBaseVertex) {
                initQuadMultiResources(tracker);
            }
        } finally {
            tracker.ensureLegacy();
        }

        final int activeMultiSlots = instancedAvailable
                ? maxTextureSlots
                : (quadMultiAvailable ? QUAD_MULTI_SLOTS : 1);
        planner = new SpriteBatchPlanner(
                activeMultiSlots,
                MAX_INSTANCED_BATCH,
                MAX_VBO_QUADS);

        LOGGER.info("[SSOptimizer] Sprite 现代渲染管线已初始化：instanced=" + instancedAvailable
                + ", quadMulti4=" + quadMultiAvailable
                + " (slots=" + activeMultiSlots + ", baseInstance=" + useBaseInstance
                + ", persistent=" + host.streamingBuffer().isPersistent() + ")"
                + ", vbo=true");
    }

    private void initQuadMultiResources(final GlStateTracker tracker) {
        ensureQuadMultiPipelinesRegistered();
        final StreamingRingBuffer sharedRing = host.streamingBuffer();
        tracker.captureLegacyArrayBufferIfUnknown();
        final int vboId = sharedRing.ensureInitialized();
        if (sharedRing.lastUploadBoundArrayBuffer()) {
            tracker.onModernArrayBufferBound(vboId);
        }

        try {
            host.replaySession().preparePipeline(Objects.requireNonNull(spriteQuadMultiPipeline), vboId, 0L);
            quadMultiAvailable = true;
        } catch (RuntimeException e) {
            LOGGER.error("[SSOptimizer] Sprite 4 槽 Quad 着色器初始化失败，自动回退通用 VBO 后端", e);
            return;
        }

        try {
            host.replaySession().preparePipeline(Objects.requireNonNull(spriteQuadMultiAlphaTestPipeline), vboId, 0L);
            quadMultiAlphaTestAvailable = true;
        } catch (RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Sprite 4 槽 AlphaTest 着色器初始化失败，AlphaTest 路径将回退 VBO 后端", e);
        }
    }

    private void ensureQuadMultiPipelinesRegistered() {
        if (spriteQuadMultiPipeline != null && spriteQuadMultiAlphaTestPipeline != null) {
            return;
        }
        spriteQuadMultiPipeline = host.registerPipeline(buildQuadMultiPipelineDescriptor(
                "sprite_quad_multi4", false));
        spriteQuadMultiAlphaTestPipeline = host.registerPipeline(buildQuadMultiPipelineDescriptor(
                "sprite_quad_multi4_alpha_test", true));
    }

    private static RenderPipelineDescriptor buildQuadMultiPipelineDescriptor(final String name,
                                                                             final boolean discardZeroAlpha) {
        return RenderPipelineDescriptor.builder(name)
                .shader(ShaderSource.of(
                        name,
                        QUAD_MULTI_VERTEX_SHADER_SOURCE,
                        discardZeroAlpha ? QUAD_MULTI_ALPHA_TEST_FRAGMENT_SHADER_SOURCE : QUAD_MULTI_FRAGMENT_SHADER_SOURCE))
                .vertexLayout(QUAD_MULTI_VERTEX_LAYOUT)
                .primitiveMode(GL11.GL_TRIANGLES)
                .blendMode(BLEND_PREMULTIPLIED_INHERIT_EQ)
                .dynamicBlend(true)
                .stencilMode(StencilMode.INHERIT)
                .alphaTestMode(AlphaTestMode.DISABLED)
                .textureSlotCount(QUAD_MULTI_SLOTS)
                .texSlotAttributeByteOffset(20)
                .build();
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
            host.replaySession().preparePipeline(Objects.requireNonNull(spriteInstancedPipeline), vboId, 0L);
            instancedAvailable = true;
        } catch (RuntimeException e) {
            LOGGER.error("[SSOptimizer] Sprite Instanced Shader 初始化失败，自动回退通用 VBO 后端", e);
            return;
        }

        try {
            host.replaySession().preparePipeline(Objects.requireNonNull(spriteAlphaTestPipeline), vboId, 0L);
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
        deferredVboQuadBuf = null;
        deferredVboBatchCount = 0;
        deferredVboTotalQuads = 0;
        deferredQuadMultiBuf = null;
        Arrays.fill(deferredQuadMultiPipelines, 0, deferredQuadMultiBatchCount, null);
        Arrays.fill(deferredQuadMultiBlends, 0, deferredQuadMultiBatchCount, null);
        deferredQuadMultiBatchCount = 0;
        deferredQuadMultiTotalQuads = 0;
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

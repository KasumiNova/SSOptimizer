package github.kasuminova.ssoglib.render.direct;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.ssoglib.pipeline.MrtFrameBatch;
import github.kasuminova.ssoglib.pipeline.MrtFrameData;
import github.kasuminova.ssoglib.pipeline.SlotBatchPlanner;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.apache.log4j.Logger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBBaseInstance;
import org.lwjgl.opengl.ARBBindlessTexture;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;

/**
 * 位于 transformerExclusions 内的原生 OpenGL 现代 MRT 渲染器。
 * 所有含 GL 调用的方法必须仅由 {@link RenderThreadExecutor} 调度到真实 GL 上下文线程上执行。
 */
public final class DirectMrtRenderer {
    private static final Logger LOGGER = Logger.getLogger(DirectMrtRenderer.class);

    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);
    private static final int INSTANCE_STRIDE = 80;
    private static final int RING_SEGMENTS = 3;
    private static final int MAX_RING_INSTANCES = 16384;
    private static final int RING_SEGMENT_BYTES = MAX_RING_INSTANCES * INSTANCE_STRIDE;
    private static final int INITIAL_BINDLESS_SCRATCH = 2048;
    private static final int INITIAL_SSBO_HANDLES = 512;
    private static final int INITIAL_STENCIL_FLOATS = 4096;
    private static final int MAX_BINDLESS_FRAME_HANDLES = 65534;

    private static final int SAVED_ATTRIB_MASK = GL11.GL_VIEWPORT_BIT
            | GL11.GL_COLOR_BUFFER_BIT
            | GL11.GL_ENABLE_BIT
            | GL11.GL_SCISSOR_BIT
            | GL11.GL_TEXTURE_BIT
            | GL11.GL_STENCIL_BUFFER_BIT;
    private static final int FIXED_FUNCTION_TEXTURE_UNITS = 8;

    private final RenderThreadExecutor executor;
    private final MrtFrameData.Pool framePool;
    private final MrtFrameBatch.Pool batchPool;
    private final GlStateTracker stateTracker;
    private final GlBackend fallbackBackend;
    private final StreamingRingBuffer instanceRingBuffer;
    private GlCapabilitiesProfile fallbackCapabilities;

    private final IntBuffer drawBuffers3;
    private final IntBuffer viewportScratch = BufferUtils.createIntBuffer(4);
    private final FloatBuffer clearColorScratch = BufferUtils.createFloatBuffer(4);
    private final int[] texSlotScratch = new int[GlStateTracker.MAX_TRACKED_TEX_UNITS];
    private final SlotBatchPlanner slotPlanner = new SlotBatchPlanner();
    private final BindlessHandleCache bindlessCache = new BindlessHandleCache();
    private final BindlessHandleCache.FrameIndexTable frameHandles = new BindlessHandleCache.FrameIndexTable();

    private ByteBuffer ssboStagingBuffer = ByteBuffer
            .allocateDirect(INITIAL_SSBO_HANDLES * Long.BYTES)
            .order(ByteOrder.nativeOrder());
    private int ssboCapacityHandles = INITIAL_SSBO_HANDLES;
    private int ssboGpuCapacityHandles;

    private ByteBuffer stencilStagingBuffer = ByteBuffer
            .allocateDirect(INITIAL_STENCIL_FLOATS * Float.BYTES)
            .order(ByteOrder.nativeOrder());
    private int stencilStagingCapacityFloats = INITIAL_STENCIL_FLOATS;

    private int[] bindlessLoScratch = new int[INITIAL_BINDLESS_SCRATCH];
    private int[] bindlessHiScratch = new int[INITIAL_BINDLESS_SCRATCH];
    private int[] partBindlessOffsetScratch = new int[16];
    private final int[] boundSlots = new int[SlotBatchPlanner.MAX_SUPPORTED_SLOTS];
    private int frameMaxTouchedSlot;

    private MrtFrameData pendingWriteData;
    private int pendingWriteStart;
    private int pendingWriteCount;
    private int pendingWriteLocalOffset;
    private int[] pendingWriteLoArr;
    private int[] pendingWriteHiArr;

    private final StreamingRingBuffer.BufferWriter slottedInstanceWriter =
            (dst, dstOffset) -> writeSlottedInstances(
                    pendingWriteData, pendingWriteStart, pendingWriteCount, pendingWriteLocalOffset, dst, dstOffset);
    private final StreamingRingBuffer.BufferWriter indexedInstanceWriter =
            (dst, dstOffset) -> writeIndexedInstances(
                    pendingWriteData, pendingWriteStart, pendingWriteCount,
                    pendingWriteLoArr, pendingWriteHiArr, pendingWriteLocalOffset, dst, dstOffset);

    private int cachedBlendSrc = -1;
    private int cachedBlendDst = -1;
    private BlendMode cachedBlendMode;

    private boolean frameStencilParamsSaved;
    private int prevStencilMask;
    private int prevStencilFunc;
    private int prevStencilRef;
    private int prevStencilValueMask;
    private int prevStencilFail;
    private int prevStencilDepthFail;
    private int prevStencilPass;
    private int prevClearStencil;

    private boolean frameSsboBound;
    private int prevGenericSsbo;

    private boolean ready;
    private int fboId;
    private int stencilRbId;
    private int vaoId;

    private int stencilProgram;
    private int uStencilOrtho = -1;
    private int uStencilShipXform = -1;
    private int stencilVaoId;
    private int stencilVboId;
    private int stencilVboCapacityFloats;
    private int stencilVboCursorFloats;

    private int slottedProgram;
    private int uSlottedOrtho = -1;
    private int maxTextureSlots = 16;

    private int bindlessProgram;
    private int uBindlessOrtho = -1;
    private int ssboId;
    private int ssboBindingSlot = -1;
    private boolean bindlessActive;

    private boolean gl42BaseInstance;
    private boolean arbBaseInstance;
    private boolean persistentRingActive;
    private boolean ssboSupported;

    private AutoCloseable hostDeleteSubscription;
    private AutoCloseable localDeleteSubscription;

    public DirectMrtRenderer(RenderThreadExecutor executor,
                             MrtFrameData.Pool framePool,
                             MrtFrameBatch.Pool batchPool) {
        this(executor, framePool, batchPool, GlibRuntimeBridge.flareDevice());
    }

    public DirectMrtRenderer(RenderThreadExecutor executor,
                             MrtFrameData.Pool framePool,
                             MrtFrameBatch.Pool batchPool,
                             FlareDevice flareDevice) {
        this.executor = executor;
        this.framePool = framePool;
        this.batchPool = batchPool;
        if (flareDevice != null) {
            this.stateTracker = flareDevice.stateTracker();
            this.fallbackBackend = null;
            this.instanceRingBuffer = StreamingRingBuffer.create(
                    flareDevice.backend(),
                    flareDevice::capabilities,
                    RING_SEGMENT_BYTES * RING_SEGMENTS,
                    RING_SEGMENTS);
        } else {
            this.stateTracker = null;
            this.fallbackBackend = GlBackend.lwjgl3();
            this.instanceRingBuffer = StreamingRingBuffer.create(
                    fallbackBackend,
                    this::fallbackCapabilities,
                    RING_SEGMENT_BYTES * RING_SEGMENTS,
                    RING_SEGMENTS);
        }
        this.drawBuffers3 = BufferUtils.createIntBuffer(3);
        this.drawBuffers3.put(GL30.GL_COLOR_ATTACHMENT0);
        this.drawBuffers3.put(GL30.GL_COLOR_ATTACHMENT1);
        this.drawBuffers3.put(GL30.GL_COLOR_ATTACHMENT2);
        this.drawBuffers3.flip();
    }

    public boolean initialize(int materialTex, int normalTex, int surfaceTex, int width, int height) {
        destroy();
        if (materialTex <= 0 || normalTex <= 0 || surfaceTex <= 0 || width <= 0 || height <= 0) {
            return false;
        }
        ContextCapabilities caps = GLContext.getCapabilities();
        if (caps == null || !caps.OpenGL33) {
            LOGGER.warn("[SSO-GraphicsLib] OpenGL 版本低于 3.3，无法启用现代 MRT 管线，将退回 GraphicsLib 原版渲染路径");
            return false;
        }
        int maxDrawBuffers = GL11.glGetInteger(GL20.GL_MAX_DRAW_BUFFERS);
        if (maxDrawBuffers < 3) {
            LOGGER.warn("[SSO-GraphicsLib] 显卡 GL_MAX_DRAW_BUFFERS=" + maxDrawBuffers + " 小于 3，无法启用现代 MRT 管线");
            return false;
        }

        gl42BaseInstance = caps.OpenGL42;
        arbBaseInstance = caps.GL_ARB_base_instance;
        ssboSupported = caps.OpenGL43 || caps.GL_ARB_shader_storage_buffer_object;

        boolean useTracker = stateTracker != null;
        int prevDrawFbo = 0;
        int prevReadFbo = 0;
        int prevActiveTex = GL13.GL_TEXTURE0;
        int prevTex0 = 0;
        int prevSsbo = 0;
        if (useTracker) {
            prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            prevActiveTex = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            if (prevActiveTex != GL13.GL_TEXTURE0) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
            }
            prevTex0 = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            if (ssboSupported) {
                prevSsbo = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
            }
        }

        try {
            // 将 GraphicsLib 原始 normalTex 转为标准 RGBA8 单级纹理，防止旧 RGB8 mipmap 引起 FBO 不完整。
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, normalTex);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height,
                    0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

            if (!initFramebuffer(materialTex, normalTex, surfaceTex, width, height)) {
                destroy();
                return false;
            }

            int maxTexUnits = GL11.glGetInteger(GL20.GL_MAX_TEXTURE_IMAGE_UNITS);
            maxTextureSlots = maxTexUnits >= 32 ? 32 : Math.max(8, Math.min(16, maxTexUnits));

            slottedProgram = DirectGlUtil.compileAndLinkProgram(
                    LOGGER,
                    DirectMrtShaders.INSTANCED_VERT,
                    DirectMrtShaders.buildSlottedFrag(maxTextureSlots),
                    "MRT_DIRECT_SLOTTED_" + maxTextureSlots,
                    "oMaterial", "oNormal", "oSurface");
            if (slottedProgram == 0) {
                destroy();
                return false;
            }
            GL20.glUseProgram(slottedProgram);
            for (int i = 0; i < maxTextureSlots; i++) {
                GL20.glUniform1i(GL20.glGetUniformLocation(slottedProgram, "uTex" + i), i);
            }
            uSlottedOrtho = GL20.glGetUniformLocation(slottedProgram, "uOrtho");
            GL20.glUseProgram(0);

            if (!initStencilObjects()) {
                destroy();
                return false;
            }

            initVertexObjects();
            tryInitBindless(caps);

            ready = true;
            return true;
        } catch (RuntimeException | Error failure) {
            LOGGER.warn("[SSO-GraphicsLib] 现代 MRT 管线初始化异常，将退回 GraphicsLib 原版渲染路径", failure);
            destroy();
            return false;
        } finally {
            if (useTracker) {
                if (ssboSupported) {
                    GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, prevSsbo);
                }
                restoreFramebuffer(prevDrawFbo, prevReadFbo);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex0);
                if (prevActiveTex != GL13.GL_TEXTURE0) {
                    GL13.glActiveTexture(prevActiveTex);
                }
                stateTracker.invalidateModernBindings();
                stateTracker.ensureLegacy();
            } else {
                GL20.glUseProgram(0);
                GL30.glBindVertexArray(0);
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                if (ssboSupported) {
                    GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
                }
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
            }
        }
    }

    public boolean isReady() {
        return ready && fboId != 0 && slottedProgram != 0 && stencilProgram != 0;
    }

    public int fboId() {
        return fboId;
    }

    public boolean isBindlessActive() {
        return bindlessActive;
    }

    public int ssboBindingSlot() {
        return ssboBindingSlot;
    }

    public int maxTextureSlots() {
        return maxTextureSlots;
    }

    public boolean isPersistentRingActive() {
        return persistentRingActive;
    }

    public String modeSummary() {
        return "direct-instanced(bindless=" + bindlessActive
                + ", ssboSlot=" + ssboBindingSlot
                + ", maxSlots=" + maxTextureSlots
                + ", persistentRing=" + persistentRingActive
                + ", flareTracker=" + (stateTracker != null) + ")";
    }

    public void renderBatchAndRecycle(MrtFrameBatch batch) {
        if (batch == null) {
            return;
        }
        boolean useTracker = stateTracker != null;
        boolean stateEntered = false;
        boolean pushedAttrib = false;
        boolean fboSaved = false;
        int prevDrawFbo = 0;
        int prevReadFbo = 0;
        boolean viewportSaved = false;
        int prevVpX = 0;
        int prevVpY = 0;
        int prevVpW = 0;
        int prevVpH = 0;
        boolean disabledDepthTest = false;
        boolean disabledScissorTest = false;
        boolean disabledCullFace = false;
        boolean clearColorSaved = false;
        float prevClearR = 0.0f;
        float prevClearG = 0.0f;
        float prevClearB = 0.0f;
        float prevClearA = 0.0f;
        boolean colorMaskModified = false;
        frameMaxTouchedSlot = 0;
        frameStencilParamsSaved = false;
        frameSsboBound = false;
        prevGenericSsbo = 0;
        try {
            if (!ready || (batch.isEmpty() && !batch.clearBeforeRender())) {
                return;
            }
            stateEntered = true;
            if (useTracker) {
                prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
                prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
                fboSaved = true;

                viewportScratch.clear();
                GL11.glGetInteger(GL11.GL_VIEWPORT, viewportScratch);
                prevVpX = viewportScratch.get(0);
                prevVpY = viewportScratch.get(1);
                prevVpW = viewportScratch.get(2);
                prevVpH = viewportScratch.get(3);
                viewportSaved = true;
            } else {
                GL11.glPushAttrib(SAVED_ATTRIB_MASK);
                pushedAttrib = true;
            }

            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
            GL20.glDrawBuffers(drawBuffers3);
            GL11.glViewport(0, 0, batch.viewportWidth(), batch.viewportHeight());
            if (useTracker) {
                if (GL11.glIsEnabled(GL11.GL_DEPTH_TEST)) {
                    GL11.glDisable(GL11.GL_DEPTH_TEST);
                    disabledDepthTest = true;
                }
                if (GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)) {
                    GL11.glDisable(GL11.GL_SCISSOR_TEST);
                    disabledScissorTest = true;
                }
                if (GL11.glIsEnabled(GL11.GL_CULL_FACE)) {
                    GL11.glDisable(GL11.GL_CULL_FACE);
                    disabledCullFace = true;
                }
            } else {
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                GL11.glDisable(GL11.GL_STENCIL_TEST);
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
                GL11.glDisable(GL11.GL_CULL_FACE);
                GL11.glEnable(GL11.GL_BLEND);
            }
            GL30.glColorMaski(0, true, true, true, true);
            GL30.glColorMaski(1, true, true, true, true);
            GL30.glColorMaski(2, true, true, true, true);
            colorMaskModified = true;

            if (batch.clearBeforeRender()) {
                if (useTracker) {
                    clearColorScratch.clear();
                    GL11.glGetFloat(GL11.GL_COLOR_CLEAR_VALUE, clearColorScratch);
                    prevClearR = clearColorScratch.get(0);
                    prevClearG = clearColorScratch.get(1);
                    prevClearB = clearColorScratch.get(2);
                    prevClearA = clearColorScratch.get(3);
                    clearColorSaved = true;
                }
                GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            }

            if (!batch.isEmpty()) {
                renderBatchParts(batch, useTracker);
            }
        } catch (RuntimeException | Error failure) {
            LOGGER.error("[SSO-GraphicsLib] 现代 MRT 管线渲染帧异常", failure);
            throw failure;
        } finally {
            try {
                if (stateEntered) {
                    if (useTracker) {
                        restoreTrackedGlState(
                                fboSaved, prevDrawFbo, prevReadFbo,
                                viewportSaved, prevVpX, prevVpY, prevVpW, prevVpH,
                                disabledDepthTest, disabledScissorTest, disabledCullFace,
                                clearColorSaved, prevClearR, prevClearG, prevClearB, prevClearA,
                                colorMaskModified);
                    } else {
                        restoreFallbackGlState(pushedAttrib);
                    }
                }
            } finally {
                batch.recyclePartsAndReset(framePool);
                if (batchPool != null) {
                    batchPool.recycle(batch);
                }
            }
        }
    }

    public void destroy() {
        ready = false;
        fallbackCapabilities = null;
        closeQuietly(hostDeleteSubscription);
        hostDeleteSubscription = null;
        closeQuietly(localDeleteSubscription);
        localDeleteSubscription = null;

        if (bindlessActive) {
            bindlessCache.clearAll(handle -> {
                try {
                    ARBBindlessTexture.glMakeTextureHandleNonResidentARB(handle);
                } catch (RuntimeException | Error failure) {
                    LOGGER.warn("[SSO-GraphicsLib] 销毁时释放 Bindless 常驻句柄失败", failure);
                }
            });
        } else {
            bindlessCache.clearAll(handle -> { });
        }
        bindlessActive = false;
        ssboBindingSlot = -1;
        ssboGpuCapacityHandles = 0;

        boolean hadInstanceRingBuffer = instanceRingBuffer.bufferId() != 0;
        instanceRingBuffer.close();
        persistentRingActive = false;

        if (slottedProgram != 0) {
            GL20.glDeleteProgram(slottedProgram);
            slottedProgram = 0;
        }
        uSlottedOrtho = -1;
        if (bindlessProgram != 0) {
            GL20.glDeleteProgram(bindlessProgram);
            bindlessProgram = 0;
        }
        uBindlessOrtho = -1;
        if (stencilProgram != 0) {
            GL20.glDeleteProgram(stencilProgram);
            stencilProgram = 0;
        }
        uStencilOrtho = -1;
        uStencilShipXform = -1;
        if (stencilVaoId != 0) {
            GL30.glDeleteVertexArrays(stencilVaoId);
            stencilVaoId = 0;
        }
        if (stencilVboId != 0) {
            GL15.glDeleteBuffers(stencilVboId);
            stencilVboId = 0;
        }
        stencilVboCapacityFloats = 0;
        stencilVboCursorFloats = 0;

        if (vaoId != 0) {
            GL30.glDeleteVertexArrays(vaoId);
            vaoId = 0;
        }
        if (ssboId != 0) {
            GL15.glDeleteBuffers(ssboId);
            ssboId = 0;
        }
        if (fboId != 0) {
            GL30.glDeleteFramebuffers(fboId);
            fboId = 0;
        }
        if (stencilRbId != 0) {
            GL30.glDeleteRenderbuffers(stencilRbId);
            stencilRbId = 0;
        }
        if (stateTracker != null && hadInstanceRingBuffer) {
            stateTracker.onModernArrayBufferBound(0);
            stateTracker.ensureLegacy();
        }
    }

    private GlCapabilitiesProfile fallbackCapabilities() {
        if (fallbackCapabilities == null) {
            fallbackCapabilities = fallbackBackend.probeCapabilities();
        }
        return fallbackCapabilities;
    }

    private boolean initFramebuffer(int materialTex, int normalTex, int surfaceTex, int width, int height) {
        stencilRbId = GL30.glGenRenderbuffers();
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, stencilRbId);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL30.GL_STENCIL_INDEX8, width, height);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0);

        fboId = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, materialTex, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT1, GL11.GL_TEXTURE_2D, normalTex, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT2, GL11.GL_TEXTURE_2D, surfaceTex, 0);
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_STENCIL_ATTACHMENT, GL30.GL_RENDERBUFFER, stencilRbId);
        GL20.glDrawBuffers(drawBuffers3);

        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            LOGGER.warn("[SSO-GraphicsLib] 现代 MRT FBO 完整性校验失败: status=0x" + Integer.toHexString(status));
            return false;
        }
        return true;
    }

    private boolean initStencilObjects() {
        stencilProgram = DirectGlUtil.compileAndLinkProgram(
                LOGGER,
                DirectMrtShaders.STENCIL_VERT,
                DirectMrtShaders.STENCIL_FRAG,
                "MRT_DIRECT_STENCIL");
        if (stencilProgram == 0) {
            return false;
        }
        uStencilOrtho = GL20.glGetUniformLocation(stencilProgram, "uOrtho");
        uStencilShipXform = GL20.glGetUniformLocation(stencilProgram, "uShipXform");

        stencilVaoId = GL30.glGenVertexArrays();
        stencilVboId = GL15.glGenBuffers();
        stencilVboCapacityFloats = INITIAL_STENCIL_FLOATS;
        stencilVboCursorFloats = 0;

        GL30.glBindVertexArray(stencilVaoId);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, stencilVboId);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) stencilVboCapacityFloats * Float.BYTES, GL15.GL_STREAM_DRAW);
        GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, 2 * Float.BYTES, 0L);
        GL20.glEnableVertexAttribArray(0);
        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        return true;
    }

    private void initVertexObjects() {
        vaoId = GL30.glGenVertexArrays();
        int vboId = instanceRingBuffer.ensureInitialized();
        persistentRingActive = instanceRingBuffer.isPersistent();

        GL30.glBindVertexArray(vaoId);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vboId);

        configureInstanceAttribs(0L);
        for (int loc = 0; loc <= 5; loc++) {
            GL20.glEnableVertexAttribArray(loc);
            GL33.glVertexAttribDivisor(loc, 1);
        }

        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
    }

    private void tryInitBindless(ContextCapabilities caps) {
        if (Boolean.getBoolean("ssoptimizer.glib.disableBindless")
                || "false".equalsIgnoreCase(System.getProperty("ssoptimizer.glib.bindless"))) {
            return;
        }
        if (!caps.GL_ARB_bindless_texture || !ssboSupported) {
            return;
        }
        boolean hasBindingQualifier = caps.OpenGL43 || caps.OpenGL42 || caps.GL_ARB_shading_language_420pack;
        if (!hasBindingQualifier) {
            return;
        }
        int maxSsboBindings = GL11.glGetInteger(GL43.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS);
        if (maxSsboBindings < 2) {
            LOGGER.warn("[SSO-GraphicsLib] GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS=" + maxSsboBindings
                    + " 不足 2，跳过 Bindless 路径");
            return;
        }

        int slot = maxSsboBindings - 1;
        int prog = DirectGlUtil.compileAndLinkProgram(
                LOGGER,
                DirectMrtShaders.INSTANCED_VERT,
                DirectMrtShaders.buildBindlessFrag(caps.OpenGL43, caps.OpenGL42, slot),
                "MRT_DIRECT_BINDLESS",
                "oMaterial", "oNormal", "oSurface");
        if (prog == 0) {
            LOGGER.warn("[SSO-GraphicsLib] Bindless 着色器编译或链接失败，回退多槽位 Instanced 路径");
            return;
        }

        uBindlessOrtho = GL20.glGetUniformLocation(prog, "uOrtho");
        bindlessProgram = prog;
        ssboBindingSlot = slot;
        ssboId = GL15.glGenBuffers();
        ssboGpuCapacityHandles = INITIAL_SSBO_HANDLES;
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, ssboId);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) ssboGpuCapacityHandles * Long.BYTES, GL15.GL_STREAM_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);

        hostDeleteSubscription = executor.registerTextureDeleteListener(this::onTextureDeletingOnGlThread);
        if (!executor.isRenderThreadEnabled()) {
            localDeleteSubscription = GlibRuntimeBridge.registerLocalTextureDeleteListener(this::onTextureDeletingOnGlThread);
        }
        bindlessActive = true;
    }

    private void onTextureDeletingOnGlThread(int textureId) {
        if (!bindlessActive || textureId <= 0) {
            return;
        }
        long handle = bindlessCache.remove(textureId);
        if (handle != 0L) {
            try {
                ARBBindlessTexture.glMakeTextureHandleNonResidentARB(handle);
            } catch (RuntimeException | Error failure) {
                LOGGER.warn("[SSO-GraphicsLib] 纹理删除前释放 Bindless 句柄失败: textureId=" + textureId, failure);
            }
        }
    }

    private void renderBatchParts(MrtFrameBatch batch, boolean useTracker) {
        float orthoX = batch.llx();
        float orthoY = batch.lly();
        float orthoScaleX = 2.0f / batch.visibleWidth();
        float orthoScaleY = 2.0f / batch.visibleHeight();

        int partCount = batch.partCount();
        boolean wholeFrameBindless = bindlessActive
                && tryPrepareBindlessBatch(batch, batch.totalInstanceCount());
        if (wholeFrameBindless) {
            saveGenericSsboIfNeeded(useTracker);
            // 同帧因 MapObjectAPI 二次提交时先孤立旧 SSBO，避免覆盖 GPU 尚未读完的句柄表。
            uploadSsboHandles(!batch.clearBeforeRender());
            GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, ssboBindingSlot, ssboId);
        }

        if (!useTracker) {
            GL30.glBindVertexArray(vaoId);
        }
        Arrays.fill(boundSlots, -1);

        int activeProgram = 0;
        boolean bindlessOrthoUploaded = false;
        boolean slottedOrthoUploaded = false;
        boolean stencilOrthoUploaded = false;
        boolean stencilClearedOnce = false;
        int nextStencilRef = 1;
        int currentBlendSrc = -1;
        int currentBlendDst = -1;
        boolean currentWriteNormSurf = true;

        for (int p = 0; p < partCount; p++) {
            MrtFrameData data = batch.part(p);
            if (data == null || data.isEmpty()) {
                continue;
            }
            int partBaseOffset = wholeFrameBindless ? partBindlessOffsetScratch[p] : 0;
            int segCount = data.segmentCount();
            for (int s = 0; s < segCount; s++) {
                int start = data.segStart(s);
                int count = data.segCount(s);
                if (count <= 0) {
                    continue;
                }

                int stencilIdx = data.segStencilIndex(s);
                boolean writeNormSurf = data.segWriteNormSurf(s);
                int blendSrc = data.segBlendSrc(s);
                int blendDst = data.segBlendDst(s);

                if (stencilIdx >= 0) {
                    float[] tris = data.stencilTrisXy(stencilIdx);
                    if (tris == null || tris.length < 6) {
                        continue;
                    }
                    if (useTracker) {
                        saveStencilParamsIfNeeded();
                    }
                    if (!stencilClearedOnce || nextStencilRef > 255) {
                        GL11.glStencilMask(0xFF);
                        GL11.glClearStencil(0);
                        GL11.glClear(GL11.GL_STENCIL_BUFFER_BIT);
                        stencilClearedOnce = true;
                        nextStencilRef = 1;
                    }
                    int ref = nextStencilRef++;

                    if (useTracker) {
                        stateTracker.enterModern(
                                stencilProgram,
                                stencilVaoId,
                                BlendMode.DISABLED,
                                StencilMode.ENABLED,
                                AlphaTestMode.INHERIT,
                                null,
                                0);
                    } else {
                        GL11.glEnable(GL11.GL_STENCIL_TEST);
                    }
                    try {
                        if (!useTracker) {
                            GL11.glDisable(GL11.GL_BLEND);
                            if (activeProgram != stencilProgram) {
                                GL20.glUseProgram(stencilProgram);
                                activeProgram = stencilProgram;
                            }
                        }
                        if (!stencilOrthoUploaded) {
                            GL20.glUniform4f(uStencilOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                            stencilOrthoUploaded = true;
                        }
                        GL30.glColorMaski(0, false, false, false, false);
                        GL30.glColorMaski(1, false, false, false, false);
                        GL30.glColorMaski(2, false, false, false, false);
                        GL11.glStencilMask(0xFF);
                        GL11.glStencilFunc(GL11.GL_ALWAYS, ref, 0xFF);
                        GL11.glStencilOp(GL11.GL_REPLACE, GL11.GL_REPLACE, GL11.GL_REPLACE);

                        float rad = data.stencilShipFacingRad(stencilIdx);
                        GL20.glUniform4f(uStencilShipXform,
                                data.stencilShipX(stencilIdx),
                                data.stencilShipY(stencilIdx),
                                (float) Math.cos(rad),
                                (float) Math.sin(rad));
                        drawStencilTriangles(tris, useTracker);

                        GL11.glStencilMask(0);
                        GL11.glStencilFunc(GL11.GL_EQUAL, ref, 0xFF);
                        GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
                        GL30.glColorMaski(0, true, true, true, true);
                        GL30.glColorMaski(1, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                        GL30.glColorMaski(2, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                        currentWriteNormSurf = writeNormSurf;
                        if (!useTracker) {
                            GL11.glEnable(GL11.GL_BLEND);
                            GL30.glBindVertexArray(vaoId);
                            if (blendSrc != currentBlendSrc || blendDst != currentBlendDst) {
                                GL11.glBlendFunc(blendSrc, blendDst);
                                currentBlendSrc = blendSrc;
                                currentBlendDst = blendDst;
                            }
                        }

                        if (wholeFrameBindless) {
                            if (useTracker) {
                                stateTracker.enterModern(
                                        bindlessProgram, vaoId, resolveBlendMode(blendSrc, blendDst),
                                        StencilMode.ENABLED, AlphaTestMode.INHERIT, null, 0);
                            } else if (activeProgram != bindlessProgram) {
                                GL20.glUseProgram(bindlessProgram);
                                activeProgram = bindlessProgram;
                            }
                            if (!bindlessOrthoUploaded) {
                                GL20.glUniform4f(uBindlessOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                                bindlessOrthoUploaded = true;
                            }
                            drawChunkedRange(data, start, count, bindlessLoScratch, bindlessHiScratch, partBaseOffset + start);
                        } else if (bindlessActive && tryPrepareBindlessRange(data, start, count)) {
                            if (useTracker) {
                                stateTracker.enterModern(
                                        bindlessProgram, vaoId, resolveBlendMode(blendSrc, blendDst),
                                        StencilMode.ENABLED, AlphaTestMode.INHERIT, null, 0);
                            } else if (activeProgram != bindlessProgram) {
                                GL20.glUseProgram(bindlessProgram);
                                activeProgram = bindlessProgram;
                            }
                            if (!bindlessOrthoUploaded) {
                                GL20.glUniform4f(uBindlessOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                                bindlessOrthoUploaded = true;
                            }
                            saveGenericSsboIfNeeded(useTracker);
                            uploadSsboHandles(true);
                            GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, ssboBindingSlot, ssboId);
                            drawChunkedRange(data, start, count, bindlessLoScratch, bindlessHiScratch, 0);
                        } else {
                            if (useTracker) {
                                slottedOrthoUploaded = drawSlottedSegmentTracked(
                                        data, start, count, resolveBlendMode(blendSrc, blendDst),
                                        StencilMode.ENABLED,
                                        orthoX, orthoY, orthoScaleX, orthoScaleY, slottedOrthoUploaded);
                            } else {
                                if (activeProgram != slottedProgram) {
                                    GL20.glUseProgram(slottedProgram);
                                    activeProgram = slottedProgram;
                                }
                                if (!slottedOrthoUploaded) {
                                    GL20.glUniform4f(uSlottedOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                                    slottedOrthoUploaded = true;
                                }
                                drawSlottedSegmentFallback(data, start, count);
                            }
                        }
                    } finally {
                        if (!useTracker) {
                            GL11.glDisable(GL11.GL_STENCIL_TEST);
                            GL11.glStencilMask(0xFF);
                            GL11.glStencilFunc(GL11.GL_ALWAYS, 0, 0xFF);
                            GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
                        }
                    }
                    continue;
                }

                if (writeNormSurf != currentWriteNormSurf) {
                    GL30.glColorMaski(1, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                    GL30.glColorMaski(2, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                    currentWriteNormSurf = writeNormSurf;
                }

                if (!useTracker && (blendSrc != currentBlendSrc || blendDst != currentBlendDst)) {
                    GL11.glBlendFunc(blendSrc, blendDst);
                    currentBlendSrc = blendSrc;
                    currentBlendDst = blendDst;
                }

                if (wholeFrameBindless) {
                    if (useTracker) {
                        stateTracker.enterModern(
                                bindlessProgram, vaoId, resolveBlendMode(blendSrc, blendDst),
                                StencilMode.DISABLED, AlphaTestMode.INHERIT, null, 0);
                    } else if (activeProgram != bindlessProgram) {
                        GL20.glUseProgram(bindlessProgram);
                        activeProgram = bindlessProgram;
                    }
                    if (!bindlessOrthoUploaded) {
                        GL20.glUniform4f(uBindlessOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                        bindlessOrthoUploaded = true;
                    }
                    drawChunkedRange(data, start, count, bindlessLoScratch, bindlessHiScratch, partBaseOffset + start);
                } else if (bindlessActive && tryPrepareBindlessRange(data, start, count)) {
                    if (useTracker) {
                        stateTracker.enterModern(
                                bindlessProgram, vaoId, resolveBlendMode(blendSrc, blendDst),
                                StencilMode.DISABLED, AlphaTestMode.INHERIT, null, 0);
                    } else if (activeProgram != bindlessProgram) {
                        GL20.glUseProgram(bindlessProgram);
                        activeProgram = bindlessProgram;
                    }
                    if (!bindlessOrthoUploaded) {
                        GL20.glUniform4f(uBindlessOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                        bindlessOrthoUploaded = true;
                    }
                    saveGenericSsboIfNeeded(useTracker);
                    uploadSsboHandles(true);
                    GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, ssboBindingSlot, ssboId);
                    drawChunkedRange(data, start, count, bindlessLoScratch, bindlessHiScratch, 0);
                } else {
                    if (useTracker) {
                        slottedOrthoUploaded = drawSlottedSegmentTracked(
                                data, start, count, resolveBlendMode(blendSrc, blendDst),
                                StencilMode.DISABLED,
                                orthoX, orthoY, orthoScaleX, orthoScaleY, slottedOrthoUploaded);
                    } else {
                        if (activeProgram != slottedProgram) {
                            GL20.glUseProgram(slottedProgram);
                            activeProgram = slottedProgram;
                        }
                        if (!slottedOrthoUploaded) {
                            GL20.glUniform4f(uSlottedOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                            slottedOrthoUploaded = true;
                        }
                        drawSlottedSegmentFallback(data, start, count);
                    }
                }
            }
        }
    }

    private void drawStencilTriangles(float[] tris, boolean useTracker) {
        int floatCount = tris.length;
        int vertexCount = floatCount / 2;
        ensureStencilStagingCapacity(floatCount);

        ByteBuffer dst = stencilStagingBuffer;
        dst.clear();
        for (int i = 0; i < floatCount; i++) {
            dst.putFloat(i * Float.BYTES, tris[i]);
        }
        int bytes = floatCount * Float.BYTES;
        dst.position(0).limit(bytes);

        if (!useTracker) {
            GL30.glBindVertexArray(stencilVaoId);
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, stencilVboId);
        if (useTracker) {
            stateTracker.onModernArrayBufferBound(stencilVboId);
        }

        // 追加流式上传：剩余空间不足时先孤立旧缓冲区并按需扩容，避免覆盖 GPU 正在读取的顶点。
        if (stencilVboCursorFloats + floatCount > stencilVboCapacityFloats) {
            if (floatCount > stencilVboCapacityFloats) {
                int next = Math.max(INITIAL_STENCIL_FLOATS, stencilVboCapacityFloats);
                while (next < floatCount) {
                    next *= 2;
                }
                stencilVboCapacityFloats = next;
            }
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) stencilVboCapacityFloats * Float.BYTES, GL15.GL_STREAM_DRAW);
            stencilVboCursorFloats = 0;
        }

        int firstVertex = stencilVboCursorFloats / 2;
        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, (long) stencilVboCursorFloats * Float.BYTES, dst);
        dst.clear();
        stencilVboCursorFloats += floatCount;

        GL11.glDrawArrays(GL11.GL_TRIANGLES, firstVertex, vertexCount);
    }

    private boolean tryPrepareBindlessBatch(MrtFrameBatch batch, int totalInstances) {
        if (totalInstances <= 0) {
            return false;
        }
        int partCount = batch.partCount();
        ensureBindlessScratchCapacity(totalInstances);
        if (partCount > partBindlessOffsetScratch.length) {
            int next = partBindlessOffsetScratch.length;
            while (next < partCount) {
                next <<= 1;
            }
            partBindlessOffsetScratch = new int[next];
        }
        frameHandles.reset();
        int cursor = 0;
        for (int p = 0; p < partCount; p++) {
            partBindlessOffsetScratch[p] = cursor;
            MrtFrameData data = batch.part(p);
            if (data == null || data.isEmpty()) {
                continue;
            }
            int count = data.instanceCount();
            if (!appendBindlessRange(data, 0, count, cursor)) {
                return false;
            }
            cursor += count;
        }
        return frameHandles.count() > 0;
    }

    private boolean tryPrepareBindlessRange(MrtFrameData data, int rangeStart, int rangeCount) {
        ensureBindlessScratchCapacity(rangeCount);
        frameHandles.reset();
        return appendBindlessRange(data, rangeStart, rangeCount, 0) && frameHandles.count() > 0;
    }

    private boolean appendBindlessRange(MrtFrameData data, int rangeStart, int rangeCount, int dstBaseOffset) {
        for (int local = 0; local < rangeCount; local++) {
            int i = rangeStart + local;
            int idx0 = resolveBindlessIndex(data.baseTex(i));
            if (idx0 < 0) {
                return false;
            }
            int idx1 = SlotBatchPlanner.ABSENT_INDEX;
            int t1 = data.matTex(i);
            if (t1 > 0) {
                idx1 = resolveBindlessIndex(t1);
                if (idx1 < 0) {
                    return false;
                }
            }
            int idx2 = SlotBatchPlanner.ABSENT_INDEX;
            int t2 = data.normTex(i);
            if (t2 > 0) {
                idx2 = resolveBindlessIndex(t2);
                if (idx2 < 0) {
                    return false;
                }
            }
            int idx3 = SlotBatchPlanner.ABSENT_INDEX;
            int t3 = data.surfTex(i);
            if (t3 > 0) {
                idx3 = resolveBindlessIndex(t3);
                if (idx3 < 0) {
                    return false;
                }
            }
            bindlessLoScratch[dstBaseOffset + local] = SlotBatchPlanner.packIndexPair(idx0, idx1);
            bindlessHiScratch[dstBaseOffset + local] = SlotBatchPlanner.packIndexPair(idx2, idx3);
        }
        return true;
    }

    private int resolveBindlessIndex(int textureId) {
        if (textureId <= 0 || executor.isTexturePendingUpgrade(textureId)) {
            return -1;
        }
        int existing = frameHandles.getIndex(textureId);
        if (existing >= 0) {
            return existing;
        }
        if (frameHandles.count() >= MAX_BINDLESS_FRAME_HANDLES) {
            return -1;
        }
        long handle = bindlessCache.get(textureId);
        if (handle == 0L) {
            handle = ARBBindlessTexture.glGetTextureHandleARB(textureId);
            if (handle == 0L) {
                return -1;
            }
            ARBBindlessTexture.glMakeTextureHandleResidentARB(handle);
            bindlessCache.put(textureId, handle);
        }
        return frameHandles.add(textureId, handle);
    }

    private void uploadSsboHandles(boolean orphanOnReuse) {
        int count = frameHandles.count();
        ensureSsboCapacity(count);
        long[] handles = frameHandles.handlesArray();
        ByteBuffer dst = ssboStagingBuffer;
        dst.clear();
        for (int i = 0; i < count; i++) {
            dst.putLong(i * Long.BYTES, handles[i]);
        }
        int bytes = count * Long.BYTES;
        dst.position(0).limit(bytes);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, ssboId);
        if (count > ssboGpuCapacityHandles) {
            ssboGpuCapacityHandles = ssboCapacityHandles;
            GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) ssboGpuCapacityHandles * Long.BYTES, GL15.GL_STREAM_DRAW);
            GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, dst);
        } else if (orphanOnReuse) {
            GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) ssboGpuCapacityHandles * Long.BYTES, GL15.GL_STREAM_DRAW);
            GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, dst);
        } else {
            GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, dst);
        }
        dst.clear();
    }

    private boolean drawSlottedSegmentTracked(MrtFrameData data, int segStart, int segCount,
                                              BlendMode blendMode, StencilMode stencilMode,
                                              float orthoX, float orthoY, float orthoScaleX, float orthoScaleY,
                                              boolean slottedOrthoUploaded) {
        slotPlanner.plan(data, segStart, segCount, maxTextureSlots, MAX_RING_INSTANCES);
        int batches = slotPlanner.batchCount();
        for (int b = 0; b < batches; b++) {
            int slotCount = slotPlanner.batchSlotCount(b);
            if (slotCount > frameMaxTouchedSlot) {
                frameMaxTouchedSlot = slotCount;
            }
            int trackedCount = Math.min(slotCount, GlStateTracker.MAX_TRACKED_TEX_UNITS);
            resolveUnknownLegacyTex2dUnits(trackedCount);
            for (int slot = 0; slot < trackedCount; slot++) {
                texSlotScratch[slot] = slotPlanner.batchSlotTexture(b, slot);
            }
            stateTracker.enterModern(
                    slottedProgram,
                    vaoId,
                    blendMode,
                    stencilMode,
                    AlphaTestMode.INHERIT,
                    texSlotScratch,
                    trackedCount);
            if (!slottedOrthoUploaded) {
                GL20.glUniform4f(uSlottedOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                slottedOrthoUploaded = true;
            }
            if (slotCount > GlStateTracker.MAX_TRACKED_TEX_UNITS) {
                bindHighTextureSlotsPreservingActiveUnit(b, slotCount);
            }

            int batchStart = slotPlanner.batchStart(b);
            int batchLen = slotPlanner.batchLength(b);
            int localOffset = batchStart - segStart;
            uploadAndDrawSlottedBatch(data, batchStart, batchLen, localOffset);
        }
        return slottedOrthoUploaded;
    }

    private void resolveUnknownLegacyTex2dUnits(int unitCount) {
        boolean anyUnknown = false;
        for (int unit = 0; unit < unitCount; unit++) {
            if (!stateTracker.isLegacyTexture2dKnown(unit)) {
                anyUnknown = true;
                break;
            }
        }
        if (!anyUnknown) {
            return;
        }
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        try {
            for (int unit = 0; unit < unitCount; unit++) {
                if (!stateTracker.isLegacyTexture2dKnown(unit)) {
                    GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                    int binding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
                    stateTracker.onLegacyBindTexture2dUnit(unit, binding);
                }
            }
        } finally {
            GL13.glActiveTexture(prevActive);
        }
    }

    private void bindHighTextureSlotsPreservingActiveUnit(int batchIndex, int slotCount) {
        boolean anyChanged = false;
        for (int slot = GlStateTracker.MAX_TRACKED_TEX_UNITS; slot < slotCount; slot++) {
            if (boundSlots[slot] != slotPlanner.batchSlotTexture(batchIndex, slot)) {
                anyChanged = true;
                break;
            }
        }
        if (!anyChanged) {
            return;
        }
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        try {
            for (int slot = GlStateTracker.MAX_TRACKED_TEX_UNITS; slot < slotCount; slot++) {
                int texId = slotPlanner.batchSlotTexture(batchIndex, slot);
                if (boundSlots[slot] != texId) {
                    GL13.glActiveTexture(GL13.GL_TEXTURE0 + slot);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
                    boundSlots[slot] = texId;
                }
            }
        } finally {
            GL13.glActiveTexture(prevActive);
        }
    }

    private void drawSlottedSegmentFallback(MrtFrameData data, int segStart, int segCount) {
        slotPlanner.plan(data, segStart, segCount, maxTextureSlots, MAX_RING_INSTANCES);
        int batches = slotPlanner.batchCount();
        for (int b = 0; b < batches; b++) {
            int slotCount = slotPlanner.batchSlotCount(b);
            if (slotCount > frameMaxTouchedSlot) {
                frameMaxTouchedSlot = slotCount;
            }
            boolean touchedNonZero = false;
            for (int slot = 0; slot < slotCount; slot++) {
                int texId = slotPlanner.batchSlotTexture(b, slot);
                if (boundSlots[slot] != texId) {
                    GL13.glActiveTexture(GL13.GL_TEXTURE0 + slot);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
                    boundSlots[slot] = texId;
                    if (slot != 0) {
                        touchedNonZero = true;
                    }
                }
            }
            if (touchedNonZero) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
            }

            int batchStart = slotPlanner.batchStart(b);
            int batchLen = slotPlanner.batchLength(b);
            int localOffset = batchStart - segStart;
            uploadAndDrawSlottedBatch(data, batchStart, batchLen, localOffset);
        }
    }

    private void uploadAndDrawSlottedBatch(MrtFrameData data, int start, int count, int localOffset) {
        int bytes = count * INSTANCE_STRIDE;
        pendingWriteData = data;
        pendingWriteStart = start;
        pendingWriteCount = count;
        pendingWriteLocalOffset = localOffset;
        RingSlice slice = null;
        try {
            slice = instanceRingBuffer.write(bytes, INSTANCE_STRIDE, slottedInstanceWriter);
        } finally {
            pendingWriteData = null;
            if (stateTracker != null && instanceRingBuffer.lastUploadBoundArrayBuffer()) {
                final int boundVbo = slice != null ? slice.bufferId() : instanceRingBuffer.bufferId();
                if (boundVbo != 0) {
                    stateTracker.onModernArrayBufferBound(boundVbo);
                } else {
                    stateTracker.invalidateModernVao0Buffers();
                }
            }
        }
        drawInstancedSlice(count, slice);
    }

    private void drawChunkedRange(MrtFrameData data, int segStart, int segCount,
                                  int[] loArr, int[] hiArr, int baseLocalOffset) {
        int remaining = segCount;
        int curStart = segStart;
        int curLocal = baseLocalOffset;
        while (remaining > 0) {
            int chunk = Math.min(remaining, MAX_RING_INSTANCES);
            int bytes = chunk * INSTANCE_STRIDE;
            pendingWriteData = data;
            pendingWriteStart = curStart;
            pendingWriteCount = chunk;
            pendingWriteLocalOffset = curLocal;
            pendingWriteLoArr = loArr;
            pendingWriteHiArr = hiArr;
            RingSlice slice = null;
            try {
                slice = instanceRingBuffer.write(bytes, INSTANCE_STRIDE, indexedInstanceWriter);
            } finally {
                pendingWriteData = null;
                pendingWriteLoArr = null;
                pendingWriteHiArr = null;
                if (stateTracker != null && instanceRingBuffer.lastUploadBoundArrayBuffer()) {
                    final int boundVbo = slice != null ? slice.bufferId() : instanceRingBuffer.bufferId();
                    if (boundVbo != 0) {
                        stateTracker.onModernArrayBufferBound(boundVbo);
                    } else {
                        stateTracker.invalidateModernVao0Buffers();
                    }
                }
            }
            drawInstancedSlice(chunk, slice);
            curStart += chunk;
            curLocal += chunk;
            remaining -= chunk;
        }
    }

    private void writeSlottedInstances(MrtFrameData data, int start, int count, int localOffset,
                                       ByteBuffer dst, int baseByteOffset) {
        for (int k = 0; k < count; k++) {
            int idx = start + k;
            int local = localOffset + k;
            writeInstanceRecord(data, idx, slotPlanner.packedLo(local), slotPlanner.packedHi(local),
                    dst, baseByteOffset + k * INSTANCE_STRIDE);
        }
    }

    private static void writeIndexedInstances(MrtFrameData data, int start, int count,
                                              int[] loArr, int[] hiArr, int localOffset,
                                              ByteBuffer dst, int baseByteOffset) {
        for (int k = 0; k < count; k++) {
            int idx = start + k;
            int local = localOffset + k;
            writeInstanceRecord(data, idx, loArr[local], hiArr[local],
                    dst, baseByteOffset + k * INSTANCE_STRIDE);
        }
    }

    private static void writeInstanceRecord(MrtFrameData data, int idx, int packedLo, int packedHi,
                                            ByteBuffer dst, int off) {
        dst.putFloat(off, data.pivotX(idx));
        dst.putFloat(off + 4, data.pivotY(idx));
        dst.putFloat(off + 8, data.width(idx));
        dst.putFloat(off + 12, data.height(idx));

        dst.putFloat(off + 16, data.centerX(idx));
        dst.putFloat(off + 20, data.centerY(idx));
        dst.putFloat(off + 24, data.spriteAngleDeg(idx) * DEG_TO_RAD);
        dst.putFloat(off + 28, data.normAngleDeg(idx) * DEG_TO_RAD);

        dst.putFloat(off + 32, data.texX(idx));
        dst.putFloat(off + 36, data.texY(idx));
        dst.putFloat(off + 40, data.texW(idx));
        dst.putFloat(off + 44, data.texH(idx));

        dst.putInt(off + 48, data.packedMatRgba(idx));
        dst.putFloat(off + 52, data.oneMinusFlatness(idx));
        dst.putFloat(off + 56, data.normSurfAlpha(idx));
        dst.putInt(off + 60, packedLo);
        dst.putInt(off + 64, packedHi);
    }

    private void drawInstancedSlice(int count, RingSlice slice) {
        if (slice.persistent()) {
            if (gl42BaseInstance || arbBaseInstance) {
                if (gl42BaseInstance) {
                    GL42.glDrawArraysInstancedBaseInstance(GL11.GL_TRIANGLE_STRIP, 0, 4, count, slice.baseElement());
                } else {
                    ARBBaseInstance.glDrawArraysInstancedBaseInstance(GL11.GL_TRIANGLE_STRIP, 0, 4, count, slice.baseElement());
                }
            } else {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, slice.bufferId());
                if (stateTracker != null) {
                    stateTracker.onModernArrayBufferBound(slice.bufferId());
                }
                configureInstanceAttribs(slice.byteOffset());
                GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 4, count);
            }
        } else {
            GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 4, count);
        }
    }

    private static void configureInstanceAttribs(long baseOffset) {
        GL20.glVertexAttribPointer(0, 4, GL11.GL_FLOAT, false, INSTANCE_STRIDE, baseOffset);
        GL20.glVertexAttribPointer(1, 4, GL11.GL_FLOAT, false, INSTANCE_STRIDE, baseOffset + 16L);
        GL20.glVertexAttribPointer(2, 4, GL11.GL_FLOAT, false, INSTANCE_STRIDE, baseOffset + 32L);
        GL20.glVertexAttribPointer(3, 4, GL11.GL_UNSIGNED_BYTE, true, INSTANCE_STRIDE, baseOffset + 48L);
        GL20.glVertexAttribPointer(4, 2, GL11.GL_FLOAT, false, INSTANCE_STRIDE, baseOffset + 52L);
        GL30.glVertexAttribIPointer(5, 2, GL11.GL_UNSIGNED_INT, INSTANCE_STRIDE, baseOffset + 60L);
    }

    private BlendMode resolveBlendMode(int blendSrc, int blendDst) {
        if (blendSrc == GL11.GL_SRC_ALPHA && blendDst == GL11.GL_ONE_MINUS_SRC_ALPHA) {
            return BlendMode.ALPHA;
        }
        if (blendSrc == GL11.GL_SRC_ALPHA && blendDst == GL11.GL_ONE) {
            return BlendMode.ADDITIVE;
        }
        if (blendSrc == GL11.GL_ONE && blendDst == GL11.GL_ONE_MINUS_SRC_ALPHA) {
            return BlendMode.PREMULTIPLIED_ALPHA;
        }
        if (cachedBlendMode != null && cachedBlendSrc == blendSrc && cachedBlendDst == blendDst) {
            return cachedBlendMode;
        }
        cachedBlendSrc = blendSrc;
        cachedBlendDst = blendDst;
        cachedBlendMode = BlendMode.of(blendSrc, blendDst);
        return cachedBlendMode;
    }

    private void saveStencilParamsIfNeeded() {
        if (frameStencilParamsSaved) {
            return;
        }
        prevStencilMask = GL11.glGetInteger(GL11.GL_STENCIL_WRITEMASK);
        prevStencilFunc = GL11.glGetInteger(GL11.GL_STENCIL_FUNC);
        prevStencilRef = GL11.glGetInteger(GL11.GL_STENCIL_REF);
        prevStencilValueMask = GL11.glGetInteger(GL11.GL_STENCIL_VALUE_MASK);
        prevStencilFail = GL11.glGetInteger(GL11.GL_STENCIL_FAIL);
        prevStencilDepthFail = GL11.glGetInteger(GL11.GL_STENCIL_PASS_DEPTH_FAIL);
        prevStencilPass = GL11.glGetInteger(GL11.GL_STENCIL_PASS_DEPTH_PASS);
        prevClearStencil = GL11.glGetInteger(GL11.GL_STENCIL_CLEAR_VALUE);
        frameStencilParamsSaved = true;
    }

    private void saveGenericSsboIfNeeded(boolean useTracker) {
        if (frameSsboBound) {
            return;
        }
        if (useTracker) {
            prevGenericSsbo = GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
        }
        frameSsboBound = true;
    }

    private void restoreTrackedGlState(boolean fboSaved, int prevDrawFbo, int prevReadFbo,
                                       boolean viewportSaved, int prevVpX, int prevVpY, int prevVpW, int prevVpH,
                                       boolean disabledDepthTest, boolean disabledScissorTest, boolean disabledCullFace,
                                       boolean clearColorSaved, float prevClearR, float prevClearG,
                                       float prevClearB, float prevClearA,
                                       boolean colorMaskModified) {
        if (frameSsboBound && ssboSupported) {
            if (ssboBindingSlot >= 0) {
                GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, ssboBindingSlot, 0);
            }
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, prevGenericSsbo);
        }
        if (frameStencilParamsSaved) {
            GL11.glStencilMask(prevStencilMask);
            GL11.glStencilFunc(prevStencilFunc, prevStencilRef, prevStencilValueMask);
            GL11.glStencilOp(prevStencilFail, prevStencilDepthFail, prevStencilPass);
            GL11.glClearStencil(prevClearStencil);
        }
        if (clearColorSaved) {
            GL11.glClearColor(prevClearR, prevClearG, prevClearB, prevClearA);
        }
        if (disabledDepthTest) {
            GL11.glEnable(GL11.GL_DEPTH_TEST);
        }
        if (disabledScissorTest) {
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
        }
        if (disabledCullFace) {
            GL11.glEnable(GL11.GL_CULL_FACE);
        }
        if (viewportSaved) {
            GL11.glViewport(prevVpX, prevVpY, prevVpW, prevVpH);
        }
        if (fboSaved) {
            restoreFramebuffer(prevDrawFbo, prevReadFbo);
        }
        if (colorMaskModified) {
            // 将 0..2 号缓冲掩码统一置为全 false 并通知跟踪器，使 ensureLegacy 按真实兼容域掩码统一还原所有绘制缓冲。
            GL30.glColorMaski(0, false, false, false, false);
            GL30.glColorMaski(1, false, false, false, false);
            GL30.glColorMaski(2, false, false, false, false);
            stateTracker.onModernColorMaskChanged(false, false, false, false);
        }
        stateTracker.ensureLegacy();
        unbindHighTextureUnitsAfterTracker();
    }

    private void unbindHighTextureUnitsAfterTracker() {
        if (frameMaxTouchedSlot <= GlStateTracker.MAX_TRACKED_TEX_UNITS) {
            frameMaxTouchedSlot = 0;
            return;
        }
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        try {
            for (int slot = GlStateTracker.MAX_TRACKED_TEX_UNITS; slot < frameMaxTouchedSlot; slot++) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + slot);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            }
        } finally {
            GL13.glActiveTexture(prevActive);
            frameMaxTouchedSlot = 0;
        }
    }

    private void restoreFallbackGlState(boolean pushedAttrib) {
        unbindHighTextureUnitsFallback();
        GL20.glUseProgram(0);
        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        if (ssboSupported) {
            if (ssboBindingSlot >= 0) {
                GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, ssboBindingSlot, 0);
            }
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        }
        GL30.glColorMaski(0, true, true, true, true);
        GL30.glColorMaski(1, true, true, true, true);
        GL30.glColorMaski(2, true, true, true, true);
        GL11.glStencilMask(0xFF);
        GL11.glStencilFunc(GL11.GL_ALWAYS, 0, 0xFF);
        GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
        GL11.glDisable(GL11.GL_STENCIL_TEST);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        if (pushedAttrib) {
            GL11.glPopAttrib();
        }
    }

    private void unbindHighTextureUnitsFallback() {
        if (frameMaxTouchedSlot <= FIXED_FUNCTION_TEXTURE_UNITS) {
            frameMaxTouchedSlot = 0;
            return;
        }
        for (int slot = FIXED_FUNCTION_TEXTURE_UNITS; slot < frameMaxTouchedSlot; slot++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + slot);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        }
        frameMaxTouchedSlot = 0;
    }

    private static void restoreFramebuffer(int drawFbo, int readFbo) {
        if (drawFbo == readFbo) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, drawFbo);
        } else {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
        }
    }

    private void ensureBindlessScratchCapacity(int requiredInstances) {
        if (requiredInstances <= bindlessLoScratch.length) {
            return;
        }
        int next = bindlessLoScratch.length * 2;
        while (next < requiredInstances) {
            next *= 2;
        }
        bindlessLoScratch = new int[next];
        bindlessHiScratch = new int[next];
    }

    private void ensureSsboCapacity(int requiredHandles) {
        if (requiredHandles <= ssboCapacityHandles) {
            return;
        }
        int next = ssboCapacityHandles * 2;
        while (next < requiredHandles) {
            next *= 2;
        }
        ssboStagingBuffer = ByteBuffer.allocateDirect(next * Long.BYTES).order(ByteOrder.nativeOrder());
        ssboCapacityHandles = next;
    }

    private void ensureStencilStagingCapacity(int requiredFloats) {
        if (requiredFloats <= stencilStagingCapacityFloats) {
            return;
        }
        int next = stencilStagingCapacityFloats * 2;
        while (next < requiredFloats) {
            next *= 2;
        }
        stencilStagingBuffer = ByteBuffer.allocateDirect(next * Float.BYTES).order(ByteOrder.nativeOrder());
        stencilStagingCapacityFloats = next;
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception failure) {
            LOGGER.warn("[SSO-GraphicsLib] 注销纹理删除监听器失败", failure);
        }
    }
}

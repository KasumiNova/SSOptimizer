package github.kasuminova.ssoglib.render.direct;

import github.kasuminova.ssoglib.pipeline.MrtFrameData;
import github.kasuminova.ssoglib.pipeline.MrtRingAllocator;
import github.kasuminova.ssoglib.pipeline.SlotBatchPlanner;
import github.kasuminova.ssoglib.render.GlibRuntimeBridge;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.apache.log4j.Logger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBBaseInstance;
import org.lwjgl.opengl.ARBBindlessTexture;
import org.lwjgl.opengl.ARBBufferStorage;
import org.lwjgl.opengl.ARBMapBufferRange;
import org.lwjgl.opengl.ARBSync;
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
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GLContext;
import org.lwjgl.opengl.GLSync;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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
    private static final int INITIAL_STAGING_INSTANCES = 2048;
    private static final int INITIAL_SSBO_HANDLES = 512;
    private static final int INITIAL_STENCIL_FLOATS = 4096;
    private static final int MAX_BINDLESS_FRAME_HANDLES = 65534;
    private static final long FENCE_WAIT_TIMEOUT_NANOS = 1_000_000_000L;

    private static final int SAVED_ATTRIB_MASK = GL11.GL_VIEWPORT_BIT
            | GL11.GL_COLOR_BUFFER_BIT
            | GL11.GL_ENABLE_BIT
            | GL11.GL_SCISSOR_BIT
            | GL11.GL_TEXTURE_BIT
            | GL11.GL_STENCIL_BUFFER_BIT;
    private static final int FIXED_FUNCTION_TEXTURE_UNITS = 8;

    private final RenderThreadExecutor executor;
    private final MrtFrameData.Pool framePool;

    private final IntBuffer drawBuffers3;
    private final SlotBatchPlanner slotPlanner = new SlotBatchPlanner();
    private final MrtRingAllocator<GLSync> instanceRing =
            new MrtRingAllocator<>(RING_SEGMENT_BYTES, RING_SEGMENTS, INSTANCE_STRIDE);
    private final BindlessHandleCache bindlessCache = new BindlessHandleCache();
    private final BindlessHandleCache.FrameIndexTable frameHandles = new BindlessHandleCache.FrameIndexTable();

    private ByteBuffer stagingBuffer = ByteBuffer
            .allocateDirect(INITIAL_STAGING_INSTANCES * INSTANCE_STRIDE)
            .order(ByteOrder.nativeOrder());
    private int stagingCapacityInstances = INITIAL_STAGING_INSTANCES;

    private ByteBuffer ssboStagingBuffer = ByteBuffer
            .allocateDirect(INITIAL_SSBO_HANDLES * Long.BYTES)
            .order(ByteOrder.nativeOrder());
    private int ssboCapacityHandles = INITIAL_SSBO_HANDLES;
    private int ssboGpuCapacityHandles;

    private ByteBuffer stencilStagingBuffer = ByteBuffer
            .allocateDirect(INITIAL_STENCIL_FLOATS * Float.BYTES)
            .order(ByteOrder.nativeOrder());
    private int stencilStagingCapacityFloats = INITIAL_STENCIL_FLOATS;

    private int[] bindlessLoScratch = new int[INITIAL_STAGING_INSTANCES];
    private int[] bindlessHiScratch = new int[INITIAL_STAGING_INSTANCES];
    private final int[] boundSlots = new int[SlotBatchPlanner.MAX_SUPPORTED_SLOTS];
    private int frameMaxTouchedSlot;

    private boolean ready;
    private int fboId;
    private int stencilRbId;
    private int vaoId;
    private int instanceVboId;
    private ByteBuffer instanceMapped;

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
    private boolean gl44BufferStorage;
    private boolean arbBufferStorage;
    private boolean gl30MapRange;
    private boolean arbMapRange;
    private boolean gl32Sync;
    private boolean arbSync;
    private boolean persistentRingActive;
    private boolean ssboSupported;

    private AutoCloseable hostDeleteSubscription;
    private AutoCloseable localDeleteSubscription;

    public DirectMrtRenderer(RenderThreadExecutor executor, MrtFrameData.Pool framePool) {
        this.executor = executor;
        this.framePool = framePool;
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
            LOGGER.warn("[SSO-GraphicsLib] OpenGL 版本低于 3.3，回退兼容 MRT 渲染路径");
            return false;
        }
        int maxDrawBuffers = GL11.glGetInteger(GL20.GL_MAX_DRAW_BUFFERS);
        if (maxDrawBuffers < 3) {
            LOGGER.warn("[SSO-GraphicsLib] 显卡 GL_MAX_DRAW_BUFFERS=" + maxDrawBuffers + " 小于 3，无法启用现代 MRT 管线");
            return false;
        }

        gl42BaseInstance = caps.OpenGL42;
        arbBaseInstance = caps.GL_ARB_base_instance;
        gl44BufferStorage = caps.OpenGL44;
        arbBufferStorage = caps.GL_ARB_buffer_storage;
        gl30MapRange = caps.OpenGL30;
        arbMapRange = caps.GL_ARB_map_buffer_range;
        gl32Sync = caps.OpenGL32;
        arbSync = caps.GL_ARB_sync;
        ssboSupported = caps.OpenGL43 || caps.GL_ARB_shader_storage_buffer_object;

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

            slottedProgram = compileMrtProgram(
                    DirectMrtShaders.INSTANCED_VERT,
                    DirectMrtShaders.buildSlottedFrag(maxTextureSlots),
                    "MRT_DIRECT_SLOTTED_" + maxTextureSlots);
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
            LOGGER.warn("[SSO-GraphicsLib] 现代 MRT 管线初始化异常，回退兼容路径", failure);
            destroy();
            return false;
        } finally {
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
                + ", persistentRing=" + persistentRingActive + ")";
    }

    public void renderFrameAndRecycle(MrtFrameData data) {
        if (data == null) {
            return;
        }
        boolean pushedAttrib = false;
        frameMaxTouchedSlot = 0;
        try {
            if (!ready || (data.isEmpty() && !data.clearBeforeRender())) {
                return;
            }
            GL11.glPushAttrib(SAVED_ATTRIB_MASK);
            pushedAttrib = true;

            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboId);
            GL20.glDrawBuffers(drawBuffers3);
            GL11.glViewport(0, 0, data.viewportWidth(), data.viewportHeight());
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_BLEND);
            GL30.glColorMaski(0, true, true, true, true);
            GL30.glColorMaski(1, true, true, true, true);
            GL30.glColorMaski(2, true, true, true, true);

            if (data.clearBeforeRender()) {
                GL11.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            }

            if (!data.isEmpty()) {
                renderSegments(data);
            }
        } catch (RuntimeException | Error failure) {
            LOGGER.error("[SSO-GraphicsLib] 现代 MRT 管线渲染帧异常", failure);
            throw failure;
        } finally {
            restoreFullGlState(pushedAttrib);
            framePool.recycle(data);
        }
    }

    public void destroy() {
        ready = false;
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

        instanceRing.clearFences(this::deleteFence);
        persistentRingActive = false;
        instanceMapped = null;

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
        if (instanceVboId != 0) {
            GL15.glDeleteBuffers(instanceVboId);
            instanceVboId = 0;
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
        stencilProgram = compileSimpleProgram(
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
        instanceVboId = GL15.glGenBuffers();

        GL30.glBindVertexArray(vaoId);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceVboId);

        boolean persistentSupported = (gl44BufferStorage || arbBufferStorage)
                && (gl32Sync || arbSync)
                && (gl30MapRange || arbMapRange);
        if (persistentSupported) {
            instanceMapped = allocatePersistentRing(GL15.GL_ARRAY_BUFFER, instanceRing.totalBytes());
            persistentRingActive = instanceMapped != null;
            if (!persistentRingActive) {
                GL15.glDeleteBuffers(instanceVboId);
                instanceVboId = GL15.glGenBuffers();
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceVboId);
            }
        }
        if (!persistentRingActive) {
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, (long) INITIAL_STAGING_INSTANCES * INSTANCE_STRIDE, GL15.GL_STREAM_DRAW);
        }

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
        int prog = compileMrtProgram(
                DirectMrtShaders.INSTANCED_VERT,
                DirectMrtShaders.buildBindlessFrag(caps.OpenGL43, caps.OpenGL42, slot),
                "MRT_DIRECT_BINDLESS");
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

    private void renderSegments(MrtFrameData data) {
        float orthoX = data.llx();
        float orthoY = data.lly();
        float orthoScaleX = 2.0f / data.visibleWidth();
        float orthoScaleY = 2.0f / data.visibleHeight();

        boolean wholeFrameBindless = bindlessActive && tryPrepareBindlessRange(data, 0, data.instanceCount());
        if (wholeFrameBindless) {
            // 同帧因 MapObjectAPI 二次提交时先孤立旧 SSBO，避免覆盖 GPU 尚未读完的句柄表。
            uploadSsboHandles(!data.clearBeforeRender());
            GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, ssboBindingSlot, ssboId);
        }

        GL30.glBindVertexArray(vaoId);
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

        int segCount = data.segmentCount();
        for (int s = 0; s < segCount; s++) {
            int start = data.segStart(s);
            int count = data.segCount(s);
            if (count <= 0) {
                continue;
            }

            int stencilIdx = data.segStencilIndex(s);
            boolean writeNormSurf = data.segWriteNormSurf(s);

            if (stencilIdx >= 0) {
                float[] tris = data.stencilTrisXy(stencilIdx);
                if (tris == null || tris.length < 6) {
                    continue;
                }
                if (!stencilClearedOnce || nextStencilRef > 255) {
                    GL11.glStencilMask(0xFF);
                    GL11.glClearStencil(0);
                    GL11.glClear(GL11.GL_STENCIL_BUFFER_BIT);
                    stencilClearedOnce = true;
                    nextStencilRef = 1;
                }
                int ref = nextStencilRef++;

                GL11.glEnable(GL11.GL_STENCIL_TEST);
                GL11.glDisable(GL11.GL_BLEND);
                GL30.glColorMaski(0, false, false, false, false);
                GL30.glColorMaski(1, false, false, false, false);
                GL30.glColorMaski(2, false, false, false, false);
                GL11.glStencilMask(0xFF);
                GL11.glStencilFunc(GL11.GL_ALWAYS, ref, 0xFF);
                GL11.glStencilOp(GL11.GL_REPLACE, GL11.GL_REPLACE, GL11.GL_REPLACE);

                if (activeProgram != stencilProgram) {
                    GL20.glUseProgram(stencilProgram);
                    activeProgram = stencilProgram;
                    if (!stencilOrthoUploaded) {
                        GL20.glUniform4f(uStencilOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                        stencilOrthoUploaded = true;
                    }
                }
                float rad = data.stencilShipFacingRad(stencilIdx);
                GL20.glUniform4f(uStencilShipXform,
                        data.stencilShipX(stencilIdx),
                        data.stencilShipY(stencilIdx),
                        (float) Math.cos(rad),
                        (float) Math.sin(rad));
                drawStencilTriangles(tris);

                GL11.glStencilMask(0);
                GL11.glStencilFunc(GL11.GL_EQUAL, ref, 0xFF);
                GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
                GL11.glEnable(GL11.GL_BLEND);
                GL30.glColorMaski(0, true, true, true, true);
                GL30.glColorMaski(1, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                GL30.glColorMaski(2, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                currentWriteNormSurf = writeNormSurf;
                GL30.glBindVertexArray(vaoId);
            } else if (writeNormSurf != currentWriteNormSurf) {
                GL30.glColorMaski(1, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                GL30.glColorMaski(2, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                currentWriteNormSurf = writeNormSurf;
            }

            int blendSrc = data.segBlendSrc(s);
            int blendDst = data.segBlendDst(s);
            if (blendSrc != currentBlendSrc || blendDst != currentBlendDst) {
                GL11.glBlendFunc(blendSrc, blendDst);
                currentBlendSrc = blendSrc;
                currentBlendDst = blendDst;
            }

            if (wholeFrameBindless) {
                if (activeProgram != bindlessProgram) {
                    GL20.glUseProgram(bindlessProgram);
                    activeProgram = bindlessProgram;
                    if (!bindlessOrthoUploaded) {
                        GL20.glUniform4f(uBindlessOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                        bindlessOrthoUploaded = true;
                    }
                }
                drawChunkedRange(data, start, count, bindlessLoScratch, bindlessHiScratch, start);
            } else if (bindlessActive && tryPrepareBindlessRange(data, start, count)) {
                if (activeProgram != bindlessProgram) {
                    GL20.glUseProgram(bindlessProgram);
                    activeProgram = bindlessProgram;
                    if (!bindlessOrthoUploaded) {
                        GL20.glUniform4f(uBindlessOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                        bindlessOrthoUploaded = true;
                    }
                }
                uploadSsboHandles(true);
                GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, ssboBindingSlot, ssboId);
                drawChunkedRange(data, start, count, bindlessLoScratch, bindlessHiScratch, 0);
            } else {
                if (activeProgram != slottedProgram) {
                    GL20.glUseProgram(slottedProgram);
                    activeProgram = slottedProgram;
                    if (!slottedOrthoUploaded) {
                        GL20.glUniform4f(uSlottedOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                        slottedOrthoUploaded = true;
                    }
                }
                drawSlottedSegment(data, start, count);
            }

            if (stencilIdx >= 0) {
                GL11.glDisable(GL11.GL_STENCIL_TEST);
                GL11.glStencilMask(0xFF);
                GL11.glStencilFunc(GL11.GL_ALWAYS, 0, 0xFF);
                GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
            }
        }
    }

    private void drawStencilTriangles(float[] tris) {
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

        GL30.glBindVertexArray(stencilVaoId);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, stencilVboId);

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

    private boolean tryPrepareBindlessRange(MrtFrameData data, int rangeStart, int rangeCount) {
        ensureBindlessScratchCapacity(rangeCount);
        frameHandles.reset();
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
            bindlessLoScratch[local] = SlotBatchPlanner.packIndexPair(idx0, idx1);
            bindlessHiScratch[local] = SlotBatchPlanner.packIndexPair(idx2, idx3);
        }
        return frameHandles.count() > 0;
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

    private void drawSlottedSegment(MrtFrameData data, int segStart, int segCount) {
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
        if (persistentRingActive && instanceMapped != null) {
            int ringOffset = instanceRing.allocate(bytes, this::createFence, this::waitAndDeleteFence);
            if (ringOffset != MrtRingAllocator.OVERFLOW) {
                writeSlottedInstances(data, start, count, localOffset, instanceMapped, ringOffset);
                drawInstancedAtOffset(count, ringOffset);
                return;
            }
        }
        ensureStagingCapacity(count);
        writeSlottedInstances(data, start, count, localOffset, stagingBuffer, 0);
        uploadStagingAndDraw(count, bytes);
    }

    private void drawChunkedRange(MrtFrameData data, int segStart, int segCount,
                                  int[] loArr, int[] hiArr, int baseLocalOffset) {
        int remaining = segCount;
        int curStart = segStart;
        int curLocal = baseLocalOffset;
        while (remaining > 0) {
            int chunk = Math.min(remaining, MAX_RING_INSTANCES);
            int bytes = chunk * INSTANCE_STRIDE;
            if (persistentRingActive && instanceMapped != null) {
                int ringOffset = instanceRing.allocate(bytes, this::createFence, this::waitAndDeleteFence);
                if (ringOffset != MrtRingAllocator.OVERFLOW) {
                    writeIndexedInstances(data, curStart, chunk, loArr, hiArr, curLocal, instanceMapped, ringOffset);
                    drawInstancedAtOffset(chunk, ringOffset);
                    curStart += chunk;
                    curLocal += chunk;
                    remaining -= chunk;
                    continue;
                }
            }
            ensureStagingCapacity(chunk);
            writeIndexedInstances(data, curStart, chunk, loArr, hiArr, curLocal, stagingBuffer, 0);
            uploadStagingAndDraw(chunk, bytes);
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

    private void drawInstancedAtOffset(int count, int byteOffset) {
        if (gl42BaseInstance || arbBaseInstance) {
            int baseInstance = byteOffset / INSTANCE_STRIDE;
            if (gl42BaseInstance) {
                GL42.glDrawArraysInstancedBaseInstance(GL11.GL_TRIANGLE_STRIP, 0, 4, count, baseInstance);
            } else {
                ARBBaseInstance.glDrawArraysInstancedBaseInstance(GL11.GL_TRIANGLE_STRIP, 0, 4, count, baseInstance);
            }
        } else {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceVboId);
            configureInstanceAttribs(byteOffset);
            GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 4, count);
        }
    }

    private void uploadStagingAndDraw(int count, int bytes) {
        stagingBuffer.position(0).limit(bytes);
        try {
            if (persistentRingActive) {
                int tempVbo = GL15.glGenBuffers();
                try {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, tempVbo);
                    GL15.glBufferData(GL15.GL_ARRAY_BUFFER, stagingBuffer, GL15.GL_STREAM_DRAW);
                    configureInstanceAttribs(0L);
                    GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 4, count);
                } finally {
                    GL15.glDeleteBuffers(tempVbo);
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceVboId);
                    configureInstanceAttribs(0L);
                }
                return;
            }
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceVboId);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, stagingBuffer, GL15.GL_STREAM_DRAW);
            configureInstanceAttribs(0L);
            GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 4, count);
        } finally {
            stagingBuffer.clear();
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

    private ByteBuffer allocatePersistentRing(int target, int totalBytes) {
        int storageFlags = GL30.GL_MAP_WRITE_BIT | GL44.GL_MAP_PERSISTENT_BIT | GL44.GL_MAP_COHERENT_BIT;
        if (gl44BufferStorage) {
            GL44.glBufferStorage(target, totalBytes, storageFlags);
        } else {
            ARBBufferStorage.glBufferStorage(target, totalBytes, storageFlags);
        }
        ByteBuffer mapped = gl30MapRange
                ? GL30.glMapBufferRange(target, 0L, totalBytes, storageFlags, null)
                : ARBMapBufferRange.glMapBufferRange(target, 0L, totalBytes, storageFlags, null);
        if (mapped == null) {
            LOGGER.warn("[SSO-GraphicsLib] 现代 MRT 持久环形映射返回 null，回退 glBufferData orphaning");
            return null;
        }
        return mapped.order(ByteOrder.nativeOrder());
    }

    private GLSync createFence() {
        return gl32Sync
                ? GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
                : ARBSync.glFenceSync(ARBSync.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    private void deleteFence(GLSync fence) {
        if (fence == null) {
            return;
        }
        if (gl32Sync) {
            GL32.glDeleteSync(fence);
        } else {
            ARBSync.glDeleteSync(fence);
        }
    }

    private void waitAndDeleteFence(GLSync fence) {
        if (fence == null) {
            return;
        }
        try {
            int result = gl32Sync
                    ? GL32.glClientWaitSync(fence, GL32.GL_SYNC_FLUSH_COMMANDS_BIT, FENCE_WAIT_TIMEOUT_NANOS)
                    : ARBSync.glClientWaitSync(fence, ARBSync.GL_SYNC_FLUSH_COMMANDS_BIT, FENCE_WAIT_TIMEOUT_NANOS);
            if (result != GL32.GL_ALREADY_SIGNALED && result != GL32.GL_CONDITION_SATISFIED) {
                LOGGER.warn("[SSO-GraphicsLib] MRT 持久环缓冲等待 GPU fence 返回状态: 0x" + Integer.toHexString(result));
            }
        } finally {
            deleteFence(fence);
        }
    }

    private void restoreFullGlState(boolean pushedAttrib) {
        unbindHighTextureUnits();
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

    private void unbindHighTextureUnits() {
        if (frameMaxTouchedSlot <= FIXED_FUNCTION_TEXTURE_UNITS) {
            return;
        }
        for (int slot = FIXED_FUNCTION_TEXTURE_UNITS; slot < frameMaxTouchedSlot; slot++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + slot);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        }
        frameMaxTouchedSlot = 0;
    }

    private void ensureStagingCapacity(int requiredInstances) {
        if (requiredInstances <= stagingCapacityInstances) {
            return;
        }
        int next = stagingCapacityInstances * 2;
        while (next < requiredInstances) {
            next *= 2;
        }
        stagingBuffer = ByteBuffer.allocateDirect(next * INSTANCE_STRIDE).order(ByteOrder.nativeOrder());
        stagingCapacityInstances = next;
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

    private static int compileMrtProgram(String vertSrc, String fragSrc, String label) {
        int vert = compileShader(GL20.GL_VERTEX_SHADER, vertSrc, label + "_VERT");
        if (vert == 0) {
            return 0;
        }
        int frag = compileShader(GL20.GL_FRAGMENT_SHADER, fragSrc, label + "_FRAG");
        if (frag == 0) {
            GL20.glDeleteShader(vert);
            return 0;
        }
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vert);
        GL20.glAttachShader(prog, frag);

        GL30.glBindFragDataLocation(prog, 0, "oMaterial");
        GL30.glBindFragDataLocation(prog, 1, "oNormal");
        GL30.glBindFragDataLocation(prog, 2, "oSurface");

        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vert);
        GL20.glDeleteShader(frag);

        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[SSO-GraphicsLib] 着色器程序链接失败 (" + label + "): " + GL20.glGetProgramInfoLog(prog, 2048));
            GL20.glDeleteProgram(prog);
            return 0;
        }
        return prog;
    }

    private static int compileSimpleProgram(String vertSrc, String fragSrc, String label) {
        int vert = compileShader(GL20.GL_VERTEX_SHADER, vertSrc, label + "_VERT");
        if (vert == 0) {
            return 0;
        }
        int frag = compileShader(GL20.GL_FRAGMENT_SHADER, fragSrc, label + "_FRAG");
        if (frag == 0) {
            GL20.glDeleteShader(vert);
            return 0;
        }
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vert);
        GL20.glAttachShader(prog, frag);
        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vert);
        GL20.glDeleteShader(frag);

        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[SSO-GraphicsLib] 着色器程序链接失败 (" + label + "): " + GL20.glGetProgramInfoLog(prog, 2048));
            GL20.glDeleteProgram(prog);
            return 0;
        }
        return prog;
    }

    private static int compileShader(int type, String source, String label) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[SSO-GraphicsLib] 着色器编译失败 (" + label + "): " + GL20.glGetShaderInfoLog(shader, 2048));
            GL20.glDeleteShader(shader);
            return 0;
        }
        return shader;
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

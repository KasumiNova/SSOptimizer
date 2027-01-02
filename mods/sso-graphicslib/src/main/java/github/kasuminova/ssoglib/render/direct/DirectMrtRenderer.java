package github.kasuminova.ssoglib.render.direct;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.host.ReplaySession;
import github.kasuminova.flare2d.memory.NativeDirectBuffers;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pass.LoadOp;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pass.RenderPassScope;
import github.kasuminova.flare2d.pass.RenderTarget;
import github.kasuminova.flare2d.pass.RenderTargetDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.VertexLayout;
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
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL43;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * 位于 transformerExclusions 内的现代 MRT 渲染器，复用 {@link FlareGlHost} 的共享流式缓冲，
 * 经 {@link CommandEncoder}、{@link RenderTarget}、{@link RenderPipeline} 与 {@link RenderPassScope} 执行绘制。
 * 所有含 GL 调用的方法必须仅由 {@link RenderThreadExecutor} 调度到真实 GL 上下文线程上执行。
 */
public final class DirectMrtRenderer {

    private static final Logger LOGGER = Logger.getLogger(DirectMrtRenderer.class);

    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);

    private static final int INSTANCE_STRIDE       = 80;
    private static final int STENCIL_VERTEX_STRIDE = 2 * Float.BYTES;
    private static final int MAX_RING_INSTANCES    = 16384;

    private static final int INITIAL_BINDLESS_SCRATCH   = 2048;
    private static final int INITIAL_SSBO_HANDLES       = 512;
    private static final int MAX_BINDLESS_FRAME_HANDLES = 65534;

    private static final List<String> MRT_FRAG_OUTPUTS = List.of("oMaterial", "oNormal", "oSurface");
    private static final int[]        EMPTY_TEX_SLOTS  = new int[0];

    private static final VertexLayout INSTANCE_VERTEX_LAYOUT = VertexLayout.builder(INSTANCE_STRIDE)
            .floatAttribute(0, 4, 0, 1)
            .floatAttribute(1, 4, 16, 1)
            .floatAttribute(2, 4, 32, 1)
            .attribute(3, 4, GL11.GL_UNSIGNED_BYTE, true, 48, 1)
            .floatAttribute(4, 2, 52, 1)
            .uintAttribute(5, 2, 60, 1)
            .build();

    private static final VertexLayout STENCIL_VERTEX_LAYOUT = VertexLayout.builder(STENCIL_VERTEX_STRIDE)
            .floatAttribute(0, 2, 0, 0)
            .build();

    private final RenderThreadExecutor executor;
    private final MrtFrameData.Pool    framePool;

    private final MrtFrameBatch.@Nullable Pool batchPool;

    private final FlareGlHost    host;
    private final boolean        ownsHost;
    private final GlBackend      backend;
    private final GlStateTracker stateTracker;
    private final ReplaySession  replaySession;

    private final StreamingRingBuffer streamingBuffer;
    private final CommandEncoder      encoder;

    private final int[] texSlotScratch = new int[SlotBatchPlanner.MAX_SUPPORTED_SLOTS];

    private final SlotBatchPlanner slotPlanner = new SlotBatchPlanner();

    private final BindlessHandleCache bindlessCache = new BindlessHandleCache();

    private final BindlessHandleCache.FrameIndexTable frameHandles = new BindlessHandleCache.FrameIndexTable();

    private NativeDirectBuffers.@Nullable Lease ssboStagingLease;

    private @Nullable ByteBuffer ssboStagingBuffer;

    private int ssboCapacityHandles;
    private int ssboGpuCapacityHandles;

    private int[] bindlessLoScratch         = new int[INITIAL_BINDLESS_SCRATCH];
    private int[] bindlessHiScratch         = new int[INITIAL_BINDLESS_SCRATCH];
    private int[] partBindlessOffsetScratch = new int[16];

    private @Nullable MrtFrameData pendingWriteData;
    private int @Nullable []       pendingWriteLoArr;
    private int @Nullable []       pendingWriteHiArr;

    private int pendingWriteStart;
    private int pendingWriteCount;
    private int pendingWriteLocalOffset;

    private float @Nullable [] pendingStencilTris;

    private int pendingStencilFloatStart;
    private int pendingStencilFloatCount;

    private final StreamingRingBuffer.BufferWriter slottedInstanceWriter = (dst, dstOffset) -> {
                                                                             MrtFrameData data = pendingWriteData;
                                                                             if (data != null) {
                                                                                 writeSlottedInstances(data, pendingWriteStart, pendingWriteCount,
                                                                                         pendingWriteLocalOffset, dst, dstOffset);
                                                                             }
                                                                         };
    private final CommandEncoder.InstanceWriter    slottedEncoderWriter  = (dst, dstOffset) -> {
                                                                             MrtFrameData data = pendingWriteData;
                                                                             if (data != null) {
                                                                                 writeSlottedInstances(data, pendingWriteStart, pendingWriteCount,
                                                                                         pendingWriteLocalOffset, dst, dstOffset);
                                                                             }
                                                                         };
    private final StreamingRingBuffer.BufferWriter indexedInstanceWriter = (dst, dstOffset) -> {
                                                                             MrtFrameData data = pendingWriteData;
                                                                             int[] loArr = pendingWriteLoArr;
                                                                             int[] hiArr = pendingWriteHiArr;
                                                                             if (data != null && loArr != null && hiArr != null) {
                                                                                 writeIndexedInstances(data, pendingWriteStart, pendingWriteCount,
                                                                                         loArr, hiArr, pendingWriteLocalOffset, dst, dstOffset);
                                                                             }
                                                                         };
    private final CommandEncoder.InstanceWriter    stencilEncoderWriter  = this::writeStencilVertices;

    private int cachedBlendSrc = -1;
    private int cachedBlendDst = -1;

    private @Nullable BlendMode cachedBlendMode;

    private boolean ready;
    private int     initializedContextEpoch;

    private @Nullable RenderTarget   mrtTarget;
    private @Nullable RenderPipeline slottedPipeline;
    private @Nullable RenderPipeline bindlessPipeline;
    private @Nullable RenderPipeline stencilPipeline;

    private int     maxTextureSlots = 16;
    private int     ssboId;
    private int     ssboBindingSlot = -1;
    private boolean bindlessActive;

    private boolean baseInstanceSupported;
    private boolean persistentRingActive;
    private boolean ssboSupported;

    private @Nullable AutoCloseable hostDeleteSubscription;
    private @Nullable AutoCloseable localDeleteSubscription;

    public DirectMrtRenderer(RenderThreadExecutor executor,
                             MrtFrameData.Pool framePool,
                             MrtFrameBatch.@Nullable Pool batchPool) {
        this(executor, framePool, batchPool, GlibRuntimeBridge.flareHost());
    }

    public DirectMrtRenderer(RenderThreadExecutor executor,
                             MrtFrameData.Pool framePool,
                             MrtFrameBatch.@Nullable Pool batchPool,
                             @Nullable FlareGlHost flareHost) {
        this.executor = executor;
        this.framePool = framePool;
        this.batchPool = batchPool;
        if (flareHost != null) {
            this.host = flareHost;
            this.ownsHost = false;
        } else {
            this.host = FlareGlHost.createLwjgl3();
            this.ownsHost = true;
        }
        this.backend = this.host.backend();
        this.stateTracker = this.host.stateTracker();
        this.replaySession = this.host.replaySession();
        this.streamingBuffer = this.host.streamingBuffer();
        this.encoder = this.host.createEncoder();
    }

    public boolean initialize(int materialTex, int normalTex, int surfaceTex, int width, int height) {
        destroyResources();
        if (materialTex <= 0 || normalTex <= 0 || surfaceTex <= 0 || width <= 0 || height <= 0) {
            return false;
        }
        if (ownsHost) {
            stateTracker.invalidateLegacyUnknown();
        }
        GlCapabilitiesProfile caps = host.capabilities();
        if (!caps.gl33()) {
            LOGGER.warn("[SSO-GraphicsLib] OpenGL 版本低于 3.3，无法启用现代 MRT 管线，将退回 GraphicsLib 原版渲染路径");
            return false;
        }
        if (caps.maxDrawBuffers() < 3) {
            LOGGER.warn("[SSO-GraphicsLib] 显卡 GL_MAX_DRAW_BUFFERS=" + caps.maxDrawBuffers()
                    + " 小于 3，无法启用现代 MRT 管线");
            return false;
        }

        baseInstanceSupported = caps.baseInstance();
        ssboSupported = caps.shaderStorageBuffer();
        initializedContextEpoch = host.contextEpoch();

        boolean ssboStateSaved = false;
        int prevGenericSsbo = 0;
        try {
            // 将 GraphicsLib 原始 normalTex 转为标准 RGBA8 单级纹理，防止旧 RGB8 mipmap 引起 FBO 不完整。
            stateTracker.captureLegacyTexture2dIfUnknown(0);
            stateTracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0);
            backend.bindTexture2d(normalTex);
            stateTracker.onModernTexture2dBound(0, normalTex);
            backend.texImage2dNull(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
            backend.bindTexture2d(0);
            stateTracker.onModernTexture2dBound(0, 0);

            RenderTarget target = host.createRenderTarget(RenderTargetDescriptor.builder("mrt-direct-target")
                    .size(width, height)
                    .colorAttachments(materialTex, normalTex, surfaceTex)
                    .stencilAttachment(true)
                    .build());
            mrtTarget = target;
            target.prepare(host.contextEpoch());

            int maxTexUnits = caps.maxTextureImageUnits();
            maxTextureSlots = maxTexUnits >= 32 ? 32 : Math.max(8, Math.min(16, maxTexUnits));

            stateTracker.captureLegacyArrayBufferIfUnknown();
            int instanceVboId = streamingBuffer.ensureInitialized();
            if (streamingBuffer.lastUploadBoundArrayBuffer()) {
                stateTracker.onModernArrayBufferBound(instanceVboId);
            }
            persistentRingActive = streamingBuffer.isPersistent();

            RenderPipeline slotted = host.registerPipeline(buildSlottedPipelineDescriptor(maxTextureSlots));
            slottedPipeline = slotted;
            replaySession.preparePipeline(slotted, instanceVboId, 0L);

            RenderPipeline stencil = host.registerPipeline(buildStencilPipelineDescriptor());
            stencilPipeline = stencil;
            replaySession.preparePipeline(stencil, instanceVboId, 0L);

            if (ssboSupported) {
                if (stateTracker.isLegacyShaderStorageBufferKnown()) {
                    prevGenericSsbo = stateTracker.legacyShaderStorageBuffer();
                } else {
                    prevGenericSsbo = backend.getInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
                    stateTracker.onLegacyBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, prevGenericSsbo);
                }
                ssboStateSaved = true;
            }
            tryInitBindless(caps, instanceVboId);

            ready = true;
            return true;
        } catch (RuntimeException | Error failure) {
            LOGGER.warn("[SSO-GraphicsLib] 现代 MRT 管线初始化异常，将退回 GraphicsLib 原版渲染路径", failure);
            destroyResources();
            return false;
        } finally {
            if (ssboStateSaved) {
                backend.bindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, prevGenericSsbo);
            }
            stateTracker.ensureLegacy();
        }
    }

    public boolean isReady() {
        return ready
                && initializedContextEpoch == host.contextEpoch()
                && mrtTarget != null && mrtTarget.isReady()
                && slottedPipeline != null && stencilPipeline != null;
    }

    public int fboId() {
        return mrtTarget != null ? mrtTarget.framebufferId() : 0;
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
                + ", flareHost=" + (ownsHost ? "local" : "shared") + ")";
    }

    public void renderBatchAndRecycle(@Nullable MrtFrameBatch batch) {
        if (batch == null) {
            return;
        }
        try {
            RenderTarget target = mrtTarget;
            if (!isReady() || target == null || (batch.isEmpty() && !batch.clearBeforeRender())) {
                return;
            }
            if (ownsHost) {
                stateTracker.invalidateLegacyUnknown();
            }
            RenderPassDescriptor passDesc = RenderPassDescriptor.builder(target)
                    .viewport(0, 0, batch.viewportWidth(), batch.viewportHeight())
                    .disableScissor()
                    .disableDepthTest(true)
                    .disableCullFace(true)
                    .enableAllColorMasksOnEnter(true)
                    .colorLoadOp(batch.clearBeforeRender() ? LoadOp.CLEAR : LoadOp.LOAD)
                    .clearColor(0.0f, 0.0f, 0.0f, 0.0f)
                    .build();
            try (RenderPassScope pass = replaySession.beginRenderPass(passDesc)) {
                if (!batch.isEmpty()) {
                    renderBatchParts(batch, pass);
                }
            }
        } catch (RuntimeException | Error failure) {
            LOGGER.error("[SSO-GraphicsLib] 现代 MRT 管线渲染帧异常", failure);
            throw failure;
        } finally {
            batch.recyclePartsAndReset(framePool);
            if (batchPool != null) {
                batchPool.recycle(batch);
            }
        }
    }

    public void destroy() {
        boolean sameContext = initializedContextEpoch == 0 || initializedContextEpoch == host.contextEpoch();
        try {
            destroyResources();
            if (ownsHost) {
                if (sameContext) {
                    boolean hadRingBuffer = streamingBuffer.bufferId() != 0;
                    if (hadRingBuffer) {
                        stateTracker.captureLegacyArrayBufferIfUnknown();
                    }
                    host.close();
                    if (hadRingBuffer) {
                        stateTracker.onModernArrayBufferBound(0);
                        stateTracker.ensureLegacy();
                    }
                } else {
                    host.onContextRecreated();
                }
            }
        } finally {
            releaseSsboStaging();
        }
    }

    private void destroyResources() {
        boolean sameContext = initializedContextEpoch != 0 && initializedContextEpoch == host.contextEpoch();
        ready = false;
        initializedContextEpoch = 0;
        encoder.reset();
        closeQuietly(hostDeleteSubscription);
        hostDeleteSubscription = null;
        closeQuietly(localDeleteSubscription);
        localDeleteSubscription = null;

        if (bindlessActive && sameContext) {
            bindlessCache.clearAll(handle -> {
                try {
                    backend.makeTextureHandleNonResidentArb(handle);
                } catch (RuntimeException | Error failure) {
                    LOGGER.warn("[SSO-GraphicsLib] 销毁时释放 Bindless 常驻句柄失败", failure);
                }
            });
        } else {
            bindlessCache.clearAll(handle -> {});
        }
        bindlessActive = false;
        ssboBindingSlot = -1;
        ssboGpuCapacityHandles = 0;
        persistentRingActive = false;

        if (slottedPipeline != null) {
            host.unregisterPipeline(slottedPipeline);
            slottedPipeline = null;
        }
        if (bindlessPipeline != null) {
            host.unregisterPipeline(bindlessPipeline);
            bindlessPipeline = null;
        }
        if (stencilPipeline != null) {
            host.unregisterPipeline(stencilPipeline);
            stencilPipeline = null;
        }

        if (ssboId != 0) {
            if (sameContext) {
                backend.deleteBuffer(ssboId);
            }
            ssboId = 0;
        }
        if (mrtTarget != null) {
            host.destroyRenderTarget(mrtTarget);
            mrtTarget = null;
        }
    }

    private static RenderPipelineDescriptor buildSlottedPipelineDescriptor(int slotCount) {
        List<String> samplerUniforms = new ArrayList<>(slotCount);
        for (int i = 0; i < slotCount; i++) {
            samplerUniforms.add("uTex" + i);
        }
        ShaderSource shader = new ShaderSource(
                "mrt-direct-slotted-" + slotCount,
                DirectMrtShaders.INSTANCED_VERT,
                DirectMrtShaders.buildSlottedFrag(slotCount),
                samplerUniforms,
                MRT_FRAG_OUTPUTS
        );
        return RenderPipelineDescriptor.builder("mrt-direct-slotted-" + slotCount)
                .shader(shader)
                .vertexLayout(INSTANCE_VERTEX_LAYOUT)
                .primitiveMode(GL11.GL_TRIANGLE_STRIP)
                .verticesPerInstance(4)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilMode(StencilMode.DISABLED)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .textureSlotCount(slotCount)
                .texSlotAttributeByteOffset(-1)
                .build();
    }

    private static RenderPipelineDescriptor buildBindlessPipelineDescriptor(GlCapabilitiesProfile caps, int slot) {
        ShaderSource shader = new ShaderSource(
                "mrt-direct-bindless",
                DirectMrtShaders.INSTANCED_VERT,
                DirectMrtShaders.buildBindlessFrag(caps.gl43(), caps.gl42(), slot),
                List.of(),
                MRT_FRAG_OUTPUTS
        );
        return RenderPipelineDescriptor.builder("mrt-direct-bindless")
                .shader(shader)
                .vertexLayout(INSTANCE_VERTEX_LAYOUT)
                .primitiveMode(GL11.GL_TRIANGLE_STRIP)
                .verticesPerInstance(4)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilMode(StencilMode.INHERIT)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .textureSlotCount(0)
                .texSlotAttributeByteOffset(-1)
                .build();
    }

    private static RenderPipelineDescriptor buildStencilPipelineDescriptor() {
        ShaderSource shader = ShaderSource.of(
                "mrt-direct-stencil",
                DirectMrtShaders.STENCIL_VERT,
                DirectMrtShaders.STENCIL_FRAG
        );
        return RenderPipelineDescriptor.builder("mrt-direct-stencil")
                .shader(shader)
                .vertexLayout(STENCIL_VERTEX_LAYOUT)
                .primitiveMode(GL11.GL_TRIANGLES)
                .verticesPerInstance(1)
                .blendMode(BlendMode.DISABLED)
                .dynamicBlend(false)
                .stencilMode(StencilMode.ENABLED)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .textureSlotCount(0)
                .texSlotAttributeByteOffset(-1)
                .build();
    }

    private void tryInitBindless(GlCapabilitiesProfile caps, int instanceVboId) {
        if (Boolean.getBoolean("ssoptimizer.glib.disableBindless")
                || "false".equalsIgnoreCase(System.getProperty("ssoptimizer.glib.bindless"))) {
            return;
        }
        if (!caps.arbBindlessTexture() || !ssboSupported) {
            return;
        }
        boolean hasBindingQualifier = caps.gl43() || caps.gl42() || caps.shadingLanguage420pack();
        if (!hasBindingQualifier) {
            return;
        }
        int maxSsboBindings = caps.maxSsboBindings();
        if (maxSsboBindings < 2) {
            LOGGER.warn("[SSO-GraphicsLib] GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS=" + maxSsboBindings
                    + " 不足 2，跳过 Bindless 路径");
            return;
        }

        int slot = maxSsboBindings - 1;
        RenderPipeline candidate = host.registerPipeline(buildBindlessPipelineDescriptor(caps, slot));
        try {
            replaySession.preparePipeline(candidate, instanceVboId, 0L);
        } catch (RuntimeException | Error failure) {
            LOGGER.warn("[SSO-GraphicsLib] Bindless 着色器编译或链接失败，回退多槽位 Instanced 路径: " + failure.getMessage());
            host.unregisterPipeline(candidate);
            return;
        }

        bindlessPipeline = candidate;
        ssboBindingSlot = slot;
        ssboId = backend.createBuffer();
        ssboGpuCapacityHandles = INITIAL_SSBO_HANDLES;
        backend.bindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, ssboId);
        backend.bufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) ssboGpuCapacityHandles * Long.BYTES, GL15.GL_STREAM_DRAW);

        hostDeleteSubscription = executor.registerTextureDeleteListener(this::onTextureDeletingOnGlThread);
        bindlessActive = true;
    }

    private void onTextureDeletingOnGlThread(int textureId) {
        if (!bindlessActive || textureId <= 0) {
            return;
        }
        long handle = bindlessCache.remove(textureId);
        if (handle != 0L) {
            try {
                backend.makeTextureHandleNonResidentArb(handle);
            } catch (RuntimeException | Error failure) {
                LOGGER.warn("[SSO-GraphicsLib] 纹理删除前释放 Bindless 句柄失败: textureId=" + textureId, failure);
            }
        }
    }

    private void renderBatchParts(MrtFrameBatch batch, RenderPassScope pass) {
        float orthoX = batch.llx();
        float orthoY = batch.lly();
        float orthoScaleX = 2.0f / batch.visibleWidth();
        float orthoScaleY = 2.0f / batch.visibleHeight();

        int partCount = batch.partCount();
        boolean wholeFrameBindless = bindlessActive
                && tryPrepareBindlessBatch(batch, batch.totalInstanceCount());
        if (wholeFrameBindless) {
            // 同帧因 MapObjectAPI 二次提交时先孤立旧 SSBO，避免覆盖 GPU 尚未读完的句柄表。
            pass.bindStorageBuffer(ssboBindingSlot, ssboId);
            if (uploadSsboHandles(!batch.clearBeforeRender())) {
                pass.bindStorageBuffer(ssboBindingSlot, ssboId);
            }
        }

        boolean bindlessOrthoUploaded = false;
        boolean slottedOrthoUploaded = false;
        boolean stencilOrthoUploaded = false;
        boolean stencilClearedOnce = false;
        int nextStencilRef = 1;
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
                BlendMode blendMode = resolveBlendMode(data.segBlendSrc(s), data.segBlendDst(s));

                if (stencilIdx >= 0) {
                    float[] tris = data.stencilTrisXy(stencilIdx);
                    if (tris == null || tris.length < 6) {
                        continue;
                    }
                    if (!stencilClearedOnce || nextStencilRef > 255) {
                        pass.clearStencil(0);
                        stencilClearedOnce = true;
                        nextStencilRef = 1;
                    }
                    int ref = nextStencilRef++;

                    pass.setAllColorWriteMasks(false, false, false, false);
                    pass.setStencilState(0xFF, GL11.GL_ALWAYS, ref, 0xFF, GL11.GL_REPLACE, GL11.GL_REPLACE, GL11.GL_REPLACE);

                    float rad = data.stencilShipFacingRad(stencilIdx);
                    stencilOrthoUploaded = drawStencilTriangles(
                            tris,
                            orthoX, orthoY, orthoScaleX, orthoScaleY,
                            data.stencilShipX(stencilIdx),
                            data.stencilShipY(stencilIdx),
                            (float) Math.cos(rad),
                            (float) Math.sin(rad),
                            stencilOrthoUploaded);

                    pass.setStencilState(0, GL11.GL_EQUAL, ref, 0xFF, GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
                    pass.setColorWriteMask(0, true, true, true, true);
                    pass.setColorWriteMask(1, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                    pass.setColorWriteMask(2, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                    currentWriteNormSurf = writeNormSurf;

                    if (wholeFrameBindless) {
                        bindlessOrthoUploaded = ensureBindlessOrtho(pass, orthoX, orthoY, orthoScaleX, orthoScaleY, bindlessOrthoUploaded);
                        drawChunkedRange(pass, data, start, count, bindlessLoScratch, bindlessHiScratch,
                                partBaseOffset + start, blendMode, StencilMode.ENABLED);
                    } else if (bindlessActive && tryPrepareBindlessRange(data, start, count)) {
                        bindlessOrthoUploaded = ensureBindlessOrtho(pass, orthoX, orthoY, orthoScaleX, orthoScaleY, bindlessOrthoUploaded);
                        pass.bindStorageBuffer(ssboBindingSlot, ssboId);
                        if (uploadSsboHandles(true)) {
                            pass.bindStorageBuffer(ssboBindingSlot, ssboId);
                        }
                        drawChunkedRange(pass, data, start, count, bindlessLoScratch, bindlessHiScratch,
                                0, blendMode, StencilMode.ENABLED);
                    } else {
                        slottedOrthoUploaded = drawSlottedSegment(
                                pass, data, start, count, blendMode, StencilMode.ENABLED,
                                orthoX, orthoY, orthoScaleX, orthoScaleY, slottedOrthoUploaded);
                    }
                    continue;
                }

                if (writeNormSurf != currentWriteNormSurf) {
                    pass.setColorWriteMask(1, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                    pass.setColorWriteMask(2, writeNormSurf, writeNormSurf, writeNormSurf, writeNormSurf);
                    currentWriteNormSurf = writeNormSurf;
                }

                if (wholeFrameBindless) {
                    bindlessOrthoUploaded = ensureBindlessOrtho(pass, orthoX, orthoY, orthoScaleX, orthoScaleY, bindlessOrthoUploaded);
                    drawChunkedRange(pass, data, start, count, bindlessLoScratch, bindlessHiScratch,
                            partBaseOffset + start, blendMode, StencilMode.DISABLED);
                } else if (bindlessActive && tryPrepareBindlessRange(data, start, count)) {
                    bindlessOrthoUploaded = ensureBindlessOrtho(pass, orthoX, orthoY, orthoScaleX, orthoScaleY, bindlessOrthoUploaded);
                    pass.bindStorageBuffer(ssboBindingSlot, ssboId);
                    if (uploadSsboHandles(true)) {
                        pass.bindStorageBuffer(ssboBindingSlot, ssboId);
                    }
                    drawChunkedRange(pass, data, start, count, bindlessLoScratch, bindlessHiScratch,
                            0, blendMode, StencilMode.DISABLED);
                } else {
                    slottedOrthoUploaded = drawSlottedSegment(
                            pass, data, start, count, blendMode, StencilMode.DISABLED,
                            orthoX, orthoY, orthoScaleX, orthoScaleY, slottedOrthoUploaded);
                }
            }
        }
    }

    private boolean ensureBindlessOrtho(RenderPassScope pass,
                                        float orthoX, float orthoY, float orthoScaleX, float orthoScaleY,
                                        boolean uploaded) {
        if (uploaded) {
            return true;
        }
        RenderPipeline pipeline = bindlessPipeline;
        if (pipeline == null) {
            return false;
        }
        if (!pipeline.isReady()) {
            int vboId = ensureStreamingBufferReady();
            replaySession.preparePipeline(pipeline, vboId, 0L);
        }
        pass.setUniform4f(pipeline, "uOrtho", orthoX, orthoY, orthoScaleX, orthoScaleY);
        return true;
    }

    private boolean ensureSlottedOrtho(RenderPassScope pass,
                                       float orthoX, float orthoY, float orthoScaleX, float orthoScaleY,
                                       boolean uploaded) {
        if (uploaded) {
            return true;
        }
        RenderPipeline pipeline = slottedPipeline;
        if (pipeline == null) {
            return false;
        }
        if (!pipeline.isReady()) {
            int vboId = ensureStreamingBufferReady();
            replaySession.preparePipeline(pipeline, vboId, 0L);
        }
        pass.setUniform4f(pipeline, "uOrtho", orthoX, orthoY, orthoScaleX, orthoScaleY);
        return true;
    }

    private int ensureStreamingBufferReady() {
        stateTracker.captureLegacyArrayBufferIfUnknown();
        int vboId = streamingBuffer.ensureInitialized();
        if (streamingBuffer.lastUploadBoundArrayBuffer()) {
            stateTracker.onModernArrayBufferBound(vboId);
        }
        return vboId;
    }

    private boolean drawStencilTriangles(float[] tris,
                                         float orthoX, float orthoY, float orthoScaleX, float orthoScaleY,
                                         float shipX, float shipY, float cosRad, float sinRad,
                                         boolean stencilOrthoUploaded) {
        RenderPipeline pipeline = stencilPipeline;
        int totalVertices = (tris.length / 6) * 3;
        if (pipeline == null || totalVertices <= 0) {
            return stencilOrthoUploaded;
        }
        int maxVerticesPerDraw = maxStencilVerticesPerDraw();
        encoder.reset();
        try {
            if (!stencilOrthoUploaded) {
                encoder.uniform4f(pipeline, "uOrtho", orthoX, orthoY, orthoScaleX, orthoScaleY);
                stencilOrthoUploaded = true;
            }
            encoder.uniform4f(pipeline, "uShipXform", shipX, shipY, cosRad, sinRad);
            int vertexOffset = 0;
            while (vertexOffset < totalVertices) {
                int chunkVertices = Math.min(totalVertices - vertexOffset, maxVerticesPerDraw);
                pendingStencilTris = tris;
                pendingStencilFloatStart = vertexOffset * 2;
                pendingStencilFloatCount = chunkVertices * 2;
                try {
                    encoder.drawArrays(pipeline, null, 0, chunkVertices, stencilEncoderWriter);
                } finally {
                    pendingStencilTris = null;
                }
                vertexOffset += chunkVertices;
            }
            flushEncoderSegment();
            return stencilOrthoUploaded;
        } finally {
            pendingStencilTris = null;
            encoder.reset();
        }
    }

    private void writeStencilVertices(ByteBuffer dst, int byteOffset) {
        float[] tris = pendingStencilTris;
        if (tris == null) {
            return;
        }
        int floatCount = pendingStencilFloatCount;
        FloatBuffer floatDst = dst.duplicate().order(ByteOrder.nativeOrder())
                .position(byteOffset)
                .limit(byteOffset + floatCount * Float.BYTES)
                .asFloatBuffer();
        floatDst.put(tris, pendingStencilFloatStart, floatCount);
    }

    private void flushEncoderSegment() {
        if (encoder.isEmpty()) {
            return;
        }
        CommandSegment segment = encoder.seal();
        try {
            replaySession.executeSegment(segment);
        } finally {
            encoder.reset();
        }
    }

    private int maxRingInstances() {
        int usableBytes = streamingBuffer.segmentSizeBytes() - INSTANCE_STRIDE;
        return Math.min(MAX_RING_INSTANCES, Math.max(1, usableBytes / INSTANCE_STRIDE));
    }

    private int maxStencilVerticesPerDraw() {
        int usableBytes = streamingBuffer.segmentSizeBytes() - STENCIL_VERTEX_STRIDE;
        int maxVerts = Math.max(3, usableBytes / STENCIL_VERTEX_STRIDE);
        return (maxVerts / 3) * 3;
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
            handle = backend.getTextureHandleArb(textureId);
            if (handle == 0L) {
                return -1;
            }
            backend.makeTextureHandleResidentArb(handle);
            bindlessCache.put(textureId, handle);
        }
        return frameHandles.add(textureId, handle);
    }

    private boolean uploadSsboHandles(boolean orphanOnReuse) {
        int count = frameHandles.count();
        ByteBuffer dst = ensureSsboCapacity(count);
        long[] handles = frameHandles.handlesArray();
        dst.clear();
        for (int i = 0; i < count; i++) {
            dst.putLong(i * Long.BYTES, handles[i]);
        }
        int bytes = count * Long.BYTES;
        dst.position(0).limit(bytes);
        backend.bindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, ssboId);
        boolean reallocated = false;
        if (count > ssboGpuCapacityHandles) {
            ssboGpuCapacityHandles = ssboCapacityHandles;
            backend.bufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) ssboGpuCapacityHandles * Long.BYTES, GL15.GL_STREAM_DRAW);
            backend.bufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, dst);
            reallocated = true;
        } else if (orphanOnReuse) {
            backend.bufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) ssboGpuCapacityHandles * Long.BYTES, GL15.GL_STREAM_DRAW);
            backend.bufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, dst);
            reallocated = true;
        } else {
            backend.bufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, dst);
        }
        dst.clear();
        return reallocated;
    }

    private boolean drawSlottedSegment(RenderPassScope pass,
                                       MrtFrameData data, int segStart, int segCount,
                                       BlendMode blendMode, StencilMode stencilMode,
                                       float orthoX, float orthoY, float orthoScaleX, float orthoScaleY,
                                       boolean slottedOrthoUploaded) {
        RenderPipeline pipeline = slottedPipeline;
        if (pipeline == null) {
            return slottedOrthoUploaded;
        }
        slotPlanner.plan(data, segStart, segCount, maxTextureSlots, maxRingInstances());
        int batches = slotPlanner.batchCount();
        if (stencilMode == StencilMode.DISABLED) {
            return drawSlottedSegmentViaEncoder(
                    pass, pipeline, data, segStart, batches, blendMode,
                    orthoX, orthoY, orthoScaleX, orthoScaleY, slottedOrthoUploaded);
        }
        for (int b = 0; b < batches; b++) {
            int slotCount = slotPlanner.batchSlotCount(b);
            for (int slot = 0; slot < slotCount; slot++) {
                texSlotScratch[slot] = slotPlanner.batchSlotTexture(b, slot);
            }
            slottedOrthoUploaded = ensureSlottedOrtho(pass, orthoX, orthoY, orthoScaleX, orthoScaleY, slottedOrthoUploaded);

            int batchStart = slotPlanner.batchStart(b);
            int batchLen = slotPlanner.batchLength(b);
            int localOffset = batchStart - segStart;
            RingSlice slice = uploadSlottedBatch(data, batchStart, batchLen, localOffset);
            pass.drawInstanced(
                    pipeline,
                    slice,
                    blendMode,
                    stencilMode,
                    AlphaTestMode.INHERIT,
                    texSlotScratch,
                    slotCount,
                    batchLen,
                    baseInstanceSupported);
        }
        return slottedOrthoUploaded;
    }

    private boolean drawSlottedSegmentViaEncoder(RenderPassScope pass,
                                                 RenderPipeline pipeline,
                                                 MrtFrameData data, int segStart, int batches,
                                                 BlendMode blendMode,
                                                 float orthoX, float orthoY, float orthoScaleX, float orthoScaleY,
                                                 boolean slottedOrthoUploaded) {
        encoder.reset();
        try {
            for (int b = 0; b < batches; b++) {
                int slotCount = slotPlanner.batchSlotCount(b);
                for (int slot = 0; slot < slotCount; slot++) {
                    texSlotScratch[slot] = slotPlanner.batchSlotTexture(b, slot);
                }
                int batchStart = slotPlanner.batchStart(b);
                int batchLen = slotPlanner.batchLength(b);
                int localOffset = batchStart - segStart;

                // CommandEncoder 多纹理回放仅覆盖受跟踪的 0..15 槽位，超过 16 槽位时经 RenderPassScope 绑定高号槽位。
                if (slotCount <= GlStateTracker.MAX_TRACKED_TEX_UNITS) {
                    if (!slottedOrthoUploaded) {
                        encoder.uniform4f(pipeline, "uOrtho", orthoX, orthoY, orthoScaleX, orthoScaleY);
                        slottedOrthoUploaded = true;
                    }
                    pendingWriteData = data;
                    pendingWriteStart = batchStart;
                    pendingWriteCount = batchLen;
                    pendingWriteLocalOffset = localOffset;
                    try {
                        encoder.drawInstanced(
                                pipeline,
                                blendMode,
                                texSlotScratch,
                                slotCount,
                                batchLen,
                                slottedEncoderWriter);
                    } finally {
                        pendingWriteData = null;
                    }
                } else {
                    flushEncoderSegment();
                    slottedOrthoUploaded = ensureSlottedOrtho(
                            pass, orthoX, orthoY, orthoScaleX, orthoScaleY, slottedOrthoUploaded);
                    RingSlice slice = uploadSlottedBatch(data, batchStart, batchLen, localOffset);
                    pass.drawInstanced(
                            pipeline,
                            slice,
                            blendMode,
                            StencilMode.DISABLED,
                            AlphaTestMode.INHERIT,
                            texSlotScratch,
                            slotCount,
                            batchLen,
                            baseInstanceSupported);
                }
            }
            flushEncoderSegment();
            return slottedOrthoUploaded;
        } finally {
            pendingWriteData = null;
            encoder.reset();
        }
    }

    private RingSlice uploadSlottedBatch(MrtFrameData data, int start, int count, int localOffset) {
        int bytes = count * INSTANCE_STRIDE;
        pendingWriteData = data;
        pendingWriteStart = start;
        pendingWriteCount = count;
        pendingWriteLocalOffset = localOffset;
        RingSlice slice = null;
        try {
            stateTracker.captureLegacyArrayBufferIfUnknown();
            slice = streamingBuffer.write(bytes, INSTANCE_STRIDE, slottedInstanceWriter);
            return slice;
        } finally {
            pendingWriteData = null;
            if (streamingBuffer.lastUploadBoundArrayBuffer()) {
                int boundVbo = slice != null ? slice.bufferId() : streamingBuffer.bufferId();
                if (boundVbo != 0) {
                    stateTracker.onModernArrayBufferBound(boundVbo);
                } else {
                    stateTracker.invalidateModernVao0Buffers();
                }
            }
        }
    }

    private void drawChunkedRange(RenderPassScope pass,
                                  MrtFrameData data, int segStart, int segCount,
                                  int[] loArr, int[] hiArr, int baseLocalOffset,
                                  BlendMode blendMode, StencilMode stencilMode) {
        RenderPipeline pipeline = bindlessPipeline;
        if (pipeline == null) {
            return;
        }
        int maxChunk = maxRingInstances();
        int remaining = segCount;
        int curStart = segStart;
        int curLocal = baseLocalOffset;
        while (remaining > 0) {
            int chunk = Math.min(remaining, maxChunk);
            int bytes = chunk * INSTANCE_STRIDE;
            pendingWriteData = data;
            pendingWriteStart = curStart;
            pendingWriteCount = chunk;
            pendingWriteLocalOffset = curLocal;
            pendingWriteLoArr = loArr;
            pendingWriteHiArr = hiArr;
            RingSlice slice = null;
            try {
                stateTracker.captureLegacyArrayBufferIfUnknown();
                slice = streamingBuffer.write(bytes, INSTANCE_STRIDE, indexedInstanceWriter);
            } finally {
                pendingWriteData = null;
                pendingWriteLoArr = null;
                pendingWriteHiArr = null;
                if (streamingBuffer.lastUploadBoundArrayBuffer()) {
                    int boundVbo = slice != null ? slice.bufferId() : streamingBuffer.bufferId();
                    if (boundVbo != 0) {
                        stateTracker.onModernArrayBufferBound(boundVbo);
                    } else {
                        stateTracker.invalidateModernVao0Buffers();
                    }
                }
            }
            pass.drawInstanced(
                    pipeline,
                    slice,
                    blendMode,
                    stencilMode,
                    AlphaTestMode.INHERIT,
                    EMPTY_TEX_SLOTS,
                    0,
                    chunk,
                    baseInstanceSupported);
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
        BlendMode cached = cachedBlendMode;
        if (cached != null && cachedBlendSrc == blendSrc && cachedBlendDst == blendDst) {
            return cached;
        }
        cachedBlendSrc = blendSrc;
        cachedBlendDst = blendDst;
        BlendMode created = BlendMode.of(blendSrc, blendDst);
        cachedBlendMode = created;
        return created;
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

    private ByteBuffer ensureSsboCapacity(int requiredHandles) {
        ByteBuffer existing = ssboStagingBuffer;
        if (existing != null && requiredHandles <= ssboCapacityHandles) {
            return existing;
        }
        int next = ssboCapacityHandles > 0 ? ssboCapacityHandles : INITIAL_SSBO_HANDLES;
        while (next < requiredHandles) {
            int doubled = next << 1;
            next = doubled > next ? doubled : requiredHandles;
        }
        int byteSize = Math.multiplyExact(next, Long.BYTES);
        NativeDirectBuffers.Lease nextLease = NativeDirectBuffers.borrow(byteSize);
        releaseSsboStaging();
        ssboStagingLease = nextLease;
        ByteBuffer buf = nextLease.buffer();
        ssboStagingBuffer = buf;
        ssboCapacityHandles = nextLease.capacity() / Long.BYTES;
        return buf;
    }

    private void releaseSsboStaging() {
        NativeDirectBuffers.Lease lease = ssboStagingLease;
        ssboStagingLease = null;
        ssboStagingBuffer = null;
        ssboCapacityHandles = 0;
        if (lease != null) {
            lease.close();
        }
    }

    private static void closeQuietly(@Nullable AutoCloseable closeable) {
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

package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.command.CommandSink;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pass.LoadOp;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pass.RenderPassScope;
import github.kasuminova.flare2d.pass.RenderTarget;
import github.kasuminova.flare2d.pass.RenderTargetDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.ColorMask;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.flare2d.state.StencilState;
import github.kasuminova.flare2d.texture.CompressedMipLevel;
import github.kasuminova.flare2d.texture.Texture2DDescriptor;
import github.kasuminova.flare2d.texture.TextureFilter;
import github.kasuminova.flare2d.texture.TextureUploads;
import github.kasuminova.flare2d.texture.TextureWrap;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL43;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

final class FlareGlHostImpl implements FlareGlHost {
    static final int DEFAULT_RING_BUFFER_BYTES = 8 * 1024 * 1024;
    static final int DEFAULT_RING_SEGMENTS = 4;
    static final int DEFAULT_MAX_BATCH_INSTANCES = 16384;
    static final int MAX_SHARED_SHORT_QUADS = 16383;

    private static final System.Logger LOGGER = System.getLogger(FlareGlHostImpl.class.getName());
    private static final int INITIAL_SLICE_CAPACITY = 64;

    private final GlBackend backend;
    private final GlStateTracker stateTracker;
    private final StreamingRingBuffer ringBuffer;
    private final List<RenderPipeline> registeredPipelines = new CopyOnWriteArrayList<>();
    private final List<RenderTarget> registeredTargets = new CopyOnWriteArrayList<>();
    private final IdentityHashMap<RenderPipeline, Integer> pipelineBoundEbos = new IdentityHashMap<>();
    private final int maxBatchInstances;
    private final FlareDevice publicView;
    private final ReplaySessionImpl replaySession;
    private final Tier2ReplayHelper tier2Helper;

    private int sharedQuadEboId;
    private int sharedQuadEboCapacityQuads;
    private volatile boolean persistentBufferMappingDisabled;
    private volatile boolean legacyFallbackEnabled;
    private GlCapabilitiesProfile capabilities = GlCapabilitiesProfile.UNKNOWN;
    private boolean capabilitiesProbed;
    private int contextEpoch = 1;

    FlareGlHostImpl(final GlBackend backend,
                    final int ringBufferBytes,
                    final int ringSegments,
                    final int maxBatchInstances) {
        this.backend = Objects.requireNonNull(backend, "backend");
        if (maxBatchInstances < 1) {
            throw new IllegalArgumentException("maxBatchInstances 必须大于等于 1: " + maxBatchInstances);
        }
        this.maxBatchInstances = maxBatchInstances;
        this.stateTracker = GlStateTracker.create(backend);
        this.ringBuffer = StreamingRingBuffer.create(backend, this::ringCapabilities, ringBufferBytes, ringSegments);
        this.tier2Helper = new Tier2ReplayHelper(backend, stateTracker, ringBuffer, this::capabilities);
        this.replaySession = new ReplaySessionImpl();
        this.publicView = new PublicFlareDeviceView();
    }

    @Override
    public FlareDevice publicDevice() {
        return publicView;
    }

    @Override
    public GlBackend backend() {
        return backend;
    }

    @Override
    public GlCapabilitiesProfile capabilities() {
        if (!capabilitiesProbed) {
            final GlCapabilitiesProfile probed = backend.probeCapabilities();
            capabilities = probed == null ? GlCapabilitiesProfile.UNKNOWN : probed;
            capabilitiesProbed = true;
        }
        return capabilities;
    }

    @Override
    public GlStateTracker stateTracker() {
        return stateTracker;
    }

    @Override
    public StreamingRingBuffer streamingBuffer() {
        return ringBuffer;
    }

    @Override
    public void setPersistentBufferMappingDisabled(final boolean disabled) {
        this.persistentBufferMappingDisabled = disabled;
    }

    @Override
    public void setLegacyFallbackEnabled(final boolean enabled) {
        this.legacyFallbackEnabled = enabled;
    }

    @Override
    public boolean isLegacyFallbackEnabled() {
        return legacyFallbackEnabled;
    }

    private boolean shouldUseTier2(final RenderPipelineDescriptor desc) {
        final boolean preferTier2 = legacyFallbackEnabled || !capabilities().gl33();
        if (!preferTier2) {
            return false;
        }
        if (tier2Helper.isTier2A(desc) || tier2Helper.isTier2B(desc)) {
            return true;
        }
        if (!capabilities().gl33()) {
            throw new UnsupportedOperationException(
                    "当前驱动不支持 OpenGL 3.3 且管线未提供标准 2D 语义或 GL 2.1 兼容着色器: " + desc.name()
            );
        }
        return false;
    }

    private GlCapabilitiesProfile ringCapabilities() {
        final GlCapabilitiesProfile caps = capabilities();
        return persistentBufferMappingDisabled ? caps.withoutBufferStorage() : caps;
    }

    @Override
    public int sharedQuadEbo(final int minQuads) {
        final int clamped = Math.min(MAX_SHARED_SHORT_QUADS, Math.max(1, minQuads));
        if (sharedQuadEboId != 0 && sharedQuadEboCapacityQuads >= clamped) {
            return sharedQuadEboId;
        }
        int targetQuads = Math.max(1024, sharedQuadEboCapacityQuads == 0 ? 1024 : sharedQuadEboCapacityQuads);
        while (targetQuads < clamped && targetQuads < MAX_SHARED_SHORT_QUADS) {
            targetQuads = Math.min(MAX_SHARED_SHORT_QUADS, targetQuads << 1);
        }
        final int indices = targetQuads * 6;
        final int totalBytes = indices * Short.BYTES;
        try (DirectBufferLease lease = DirectBufferPool.global().borrow(totalBytes)) {
            final ByteBuffer buf = lease.buffer();
            final ShortBuffer shorts = buf.asShortBuffer();
            for (int q = 0; q < targetQuads; q++) {
                final int v = q * 4;
                shorts.put((short) v);
                shorts.put((short) (v + 1));
                shorts.put((short) (v + 2));
                shorts.put((short) (v + 2));
                shorts.put((short) (v + 3));
                shorts.put((short) v);
            }
            buf.position(0).limit(totalBytes);

            stateTracker.setModernVao(0);
            stateTracker.captureLegacyVao0ElementArrayBufferIfUnknown();
            if (sharedQuadEboId == 0) {
                sharedQuadEboId = backend.createBuffer();
            }
            backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, sharedQuadEboId);
            stateTracker.onModernVao0ElementArrayBufferBound(sharedQuadEboId);
            backend.bufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, buf, GL15.GL_STATIC_DRAW);
            sharedQuadEboCapacityQuads = targetQuads;
            return sharedQuadEboId;
        }
    }

    @Override
    public ReplaySession replaySession() {
        return replaySession;
    }

    @Override
    public RenderPipeline registerPipeline(final RenderPipelineDescriptor descriptor) {
        Objects.requireNonNull(descriptor, "descriptor");
        final RenderPipeline pipeline = RenderPipeline.create(backend, descriptor);
        registeredPipelines.add(pipeline);
        return pipeline;
    }

    @Override
    public void unregisterPipeline(final RenderPipeline pipeline) {
        if (pipeline == null) {
            return;
        }
        registeredPipelines.remove(pipeline);
        pipelineBoundEbos.remove(pipeline);
        tier2Helper.unregisterPipeline(pipeline);
        if (replaySession.activePipeline == pipeline) {
            replaySession.clearActiveBatch();
        }
        pipeline.close();
    }

    @Override
    public RenderTarget createRenderTarget(final RenderTargetDescriptor descriptor) {
        Objects.requireNonNull(descriptor, "descriptor");
        final RenderTarget target = RenderTarget.createOffscreen(backend, descriptor);
        registeredTargets.add(target);
        return target;
    }

    @Override
    public void destroyRenderTarget(final RenderTarget target) {
        if (target == null || target.isDefaultBackbuffer()) {
            return;
        }
        registeredTargets.remove(target);
        target.close();
    }

    @Override
    public CommandEncoder createEncoder() {
        return CommandEncoder.create();
    }

    @Override
    public void execute(final CommandSegment segment) {
        if (segment == null) {
            return;
        }
        if (segment.isEmpty()) {
            segment.release();
            return;
        }
        Throwable primaryFailure = null;
        try {
            replaySession.executeSegment(segment);
            replaySession.flushOpenBatch();
        } catch (Throwable failure) {
            primaryFailure = failure;
            throw failure;
        } finally {
            finishStandaloneExecution(primaryFailure);
        }
    }

    @Override
    public void executeAll(final CommandSegment[] segments, final int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count 不能为负数: " + count);
        }
        if (count == 0) {
            return;
        }
        Objects.requireNonNull(segments, "segments");
        if (count > segments.length) {
            throw new IllegalArgumentException("count 超出数组长度: " + count + " > " + segments.length);
        }
        Throwable primaryFailure = null;
        int nextIndex = 0;
        try {
            for (int i = 0; i < count; i++) {
                nextIndex = i + 1;
                final CommandSegment segment = segments[i];
                if (segment != null) {
                    replaySession.executeSegment(segment);
                }
            }
            replaySession.flushOpenBatch();
        } catch (Throwable failure) {
            primaryFailure = failure;
            for (int i = nextIndex; i < count; i++) {
                releaseSegmentSafely(segments[i], primaryFailure);
            }
            throw failure;
        } finally {
            finishStandaloneExecution(primaryFailure);
        }
    }

    @Override
    public void executeAll(final List<CommandSegment> segments) {
        if (segments == null || segments.isEmpty()) {
            return;
        }
        Throwable primaryFailure = null;
        try {
            replaySession.executeSegments(segments);
            replaySession.flushOpenBatch();
        } catch (Throwable failure) {
            primaryFailure = failure;
            throw failure;
        } finally {
            finishStandaloneExecution(primaryFailure);
        }
    }

    private void finishStandaloneExecution(final Throwable primaryFailure) {
        try {
            replaySession.closeActiveRenderPassIfAny();
        } catch (Throwable closeFailure) {
            if (primaryFailure != null) {
                attachCleanupFailure("[Flare2D] 关闭活动 RenderPass 时出错", primaryFailure, closeFailure);
            } else {
                replaySession.clearActiveBatch(closeFailure);
                try {
                    stateTracker.ensureLegacy();
                } catch (Throwable restoreFailure) {
                    attachCleanupFailure("[Flare2D] 还原兼容域状态时出错", closeFailure, restoreFailure);
                }
                throw closeFailure;
            }
        }
        Throwable releaseFailure = replaySession.clearActiveBatch(primaryFailure);
        try {
            stateTracker.ensureLegacy();
        } catch (Throwable restoreFailure) {
            if (primaryFailure != null) {
                attachCleanupFailure("[Flare2D] 还原兼容域状态时出错", primaryFailure, restoreFailure);
            } else if (releaseFailure != null) {
                attachCleanupFailure("[Flare2D] 还原兼容域状态时出错", releaseFailure, restoreFailure);
                throwRuntimeOrError(releaseFailure);
            } else {
                throw restoreFailure;
            }
        }
        if (primaryFailure == null && releaseFailure != null) {
            throwRuntimeOrError(releaseFailure);
        }
    }

    private static void releaseSegmentSafely(final CommandSegment segment, final Throwable primaryFailure) {
        if (segment == null) {
            return;
        }
        try {
            segment.release();
        } catch (Throwable releaseFailure) {
            attachCleanupFailure("[Flare2D] 释放未执行命令段时出错", primaryFailure, releaseFailure);
        }
    }

    private static void attachCleanupFailure(final String message, final Throwable primary, final Throwable cleanup) {
        if (primary != null && cleanup != primary) {
            primary.addSuppressed(cleanup);
        }
        LOGGER.log(System.Logger.Level.ERROR, message, cleanup);
    }

    private static void throwRuntimeOrError(final Throwable failure) {
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException("[Flare2D] 释放命令段资源时发生非预期异常", failure);
    }

    @Override
    public int contextEpoch() {
        return contextEpoch;
    }

    @Override
    public void onContextRecreated() {
        replaySession.closeActiveRenderPassIfAny();
        replaySession.clearActiveBatch();
        pipelineBoundEbos.clear();
        tier2Helper.onContextRecreated();
        sharedQuadEboId = 0;
        sharedQuadEboCapacityQuads = 0;
        contextEpoch++;
        capabilities = GlCapabilitiesProfile.UNKNOWN;
        capabilitiesProbed = false;
        stateTracker.onContextRecreated();
        ringBuffer.onContextRecreated();
        for (int i = 0; i < registeredPipelines.size(); i++) {
            registeredPipelines.get(i).onContextRecreated();
        }
        for (int i = 0; i < registeredTargets.size(); i++) {
            registeredTargets.get(i).onContextRecreated();
        }
    }

    @Override
    public void close() {
        replaySession.closeActiveRenderPassIfAny();
        replaySession.clearActiveBatch();
        pipelineBoundEbos.clear();
        tier2Helper.close();
        if (sharedQuadEboId != 0) {
            backend.deleteBuffer(sharedQuadEboId);
            sharedQuadEboId = 0;
            sharedQuadEboCapacityQuads = 0;
        }
        for (int i = 0; i < registeredPipelines.size(); i++) {
            registeredPipelines.get(i).close();
        }
        registeredPipelines.clear();
        for (int i = 0; i < registeredTargets.size(); i++) {
            registeredTargets.get(i).close();
        }
        registeredTargets.clear();
        ringBuffer.close();
    }

    private static boolean isElementAlignedSlice(final RingSlice slice, final int stride) {
        return stride > 0 && slice.byteOffset() == (long) slice.baseElement() * stride;
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            final int t = a % b;
            a = b;
            b = t;
        }
        return a;
    }

    private final class PublicFlareDeviceView implements FlareDevice {
        @Override
        public GlCapabilitiesProfile capabilities() {
            return FlareGlHostImpl.this.capabilities();
        }

        @Override
        public RenderPipeline registerPipeline(final RenderPipelineDescriptor descriptor) {
            return FlareGlHostImpl.this.registerPipeline(descriptor);
        }

        @Override
        public void unregisterPipeline(final RenderPipeline pipeline) {
            FlareGlHostImpl.this.unregisterPipeline(pipeline);
        }

        @Override
        public RenderTarget createRenderTarget(final RenderTargetDescriptor descriptor) {
            return FlareGlHostImpl.this.createRenderTarget(descriptor);
        }

        @Override
        public void destroyRenderTarget(final RenderTarget target) {
            FlareGlHostImpl.this.destroyRenderTarget(target);
        }

        @Override
        public CommandEncoder createEncoder() {
            return FlareGlHostImpl.this.createEncoder();
        }

        @Override
        public int contextEpoch() {
            return FlareGlHostImpl.this.contextEpoch();
        }

        @Override
        public int uploadTexture2D(final Texture2DDescriptor descriptor, final ByteBuffer pixels) {
            stateTracker.ensureLegacy();
            return TextureUploads.upload2d(backend, capabilities(), descriptor, pixels);
        }

        @Override
        public int uploadCompressedTexture2D(final Texture2DDescriptor descriptor,
                                             final int glInternalFormat,
                                             final List<CompressedMipLevel> levels) {
            stateTracker.ensureLegacy();
            return TextureUploads.uploadCompressed2d(backend, capabilities(), descriptor, glInternalFormat, levels);
        }

        @Override
        public int replaceTexture2DCompressedInPlace(final int textureId,
                                                     final TextureFilter minFilter,
                                                     final TextureFilter magFilter,
                                                     final TextureWrap wrapS,
                                                     final TextureWrap wrapT,
                                                     final int glInternalFormat,
                                                     final List<CompressedMipLevel> levels) {
            stateTracker.ensureLegacy();
            return TextureUploads.replaceCompressedInPlace(
                    backend, capabilities(), textureId, minFilter, magFilter, wrapS, wrapT, glInternalFormat, levels);
        }

        @Override
        public void deleteTexture2D(final int textureId) {
            if (textureId <= 0) {
                return;
            }
            stateTracker.ensureLegacy();
            backend.deleteTexture(textureId);
        }

        @Override
        public void close() {
            FlareGlHostImpl.this.close();
        }
    }

    private final class ReplaySessionImpl implements ReplaySession {
        private RenderPipeline activePipeline;
        private BlendMode activeBlend;
        private final int[] activeTextures = new int[GlStateTracker.MAX_TRACKED_TEX_UNITS];
        private int activeTextureCount;

        private ByteBuffer[] pendingPages = new ByteBuffer[INITIAL_SLICE_CAPACITY];
        private int[] pendingOffsets = new int[INITIAL_SLICE_CAPACITY];
        private int[] pendingByteLengths = new int[INITIAL_SLICE_CAPACITY];
        private int[] pendingInstanceCounts = new int[INITIAL_SLICE_CAPACITY];
        private int[] pendingSlots = new int[INITIAL_SLICE_CAPACITY];
        private int pendingSliceCount;
        private int pendingTotalBytes;
        private int batchedInstances;
        private final List<CommandSegment> retainedSegments = new ArrayList<>();
        private CommandSegment currentReplayingSegment;
        private boolean currentSegmentRetained;
        private RenderPassScopeImpl activeRenderPass;
        private final int[] singleTextureScratch = new int[1];
        private final long[] ringStatsScratch = new long[4];
        private int statDraws;
        private int statBatches;
        private int statBreakPipeline;
        private int statBreakState;
        private int statBreakTexture;
        private int statBreakCapacity;
        private int statBreakLegacy;
        private int statStateChanges;

        private final CommandSink sink = new CommandSink() {
            @Override
            public void onDrawInstanced(final RenderPipeline pipeline,
                                        final BlendMode blendOverride,
                                        final int textureId,
                                        final ByteBuffer dataPage,
                                        final int offset,
                                        final int byteLength,
                                        final int instanceCount) {
                acceptDraw(pipeline, blendOverride, resolveSingleTexture(textureId), dataPage, offset, byteLength, instanceCount);
            }

            @Override
            public void onDrawInstancedMulti(final RenderPipeline pipeline,
                                             final BlendMode blendOverride,
                                             final int[] textures,
                                             final int textureCount,
                                             final ByteBuffer dataPage,
                                             final int offset,
                                             final int byteLength,
                                             final int instanceCount) {
                if (instanceCount <= 0 || byteLength <= 0) {
                    return;
                }
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final BlendMode effectiveBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
                final int stride = desc.vertexLayout().strideBytes();

                stateTracker.captureLegacyArrayBufferIfUnknown();
                final RingSlice slice = ringBuffer.write(byteLength, stride, (dst, baseOff) -> dst.put(baseOff, dataPage, offset, byteLength));
                if (ringBuffer.lastUploadBoundArrayBuffer()) {
                    stateTracker.onModernArrayBufferBound(slice.bufferId());
                }
                final boolean useBaseInstance = capabilities().baseInstance() && isElementAlignedSlice(slice, stride);
                submitInstanced(
                        pipeline,
                        slice,
                        effectiveBlend,
                        desc.stencilMode(),
                        desc.alphaTestMode(),
                        textures,
                        textureCount,
                        instanceCount,
                        useBaseInstance
                );
            }

            @Override
            public void onBeginRenderPass(final RenderPassDescriptor descriptor) {
                beginRenderPass(descriptor);
            }

            @Override
            public void onEndRenderPass() {
                if (activeRenderPass == null) {
                    throw new IllegalStateException("回放遇到未匹配的 endRenderPass");
                }
                activeRenderPass.close();
            }

            @Override
            public void onDrawArrays(final RenderPipeline pipeline,
                                     final BlendMode blendOverride,
                                     final int textureId,
                                     final ByteBuffer dataPage,
                                     final int offset,
                                     final int byteLength,
                                     final int vertexCount) {
                if (vertexCount <= 0 || byteLength <= 0) {
                    return;
                }
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final BlendMode effectiveBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
                final int texCount = desc.textureSlotCount() > 0 ? 1 : 0;
                if (texCount > 0) {
                    singleTextureScratch[0] = resolveSingleTexture(textureId);
                }
                final int[] boundTextures = texCount > 0 ? singleTextureScratch : null;
                if (shouldUseTier2(desc)) {
                    statDraws++;
                    statBatches++;
                    statStateChanges++;
                    if (tier2Helper.isTier2A(desc)) {
                        tier2Helper.drawArraysTier2A(pipeline, effectiveBlend, boundTextures, texCount,
                                dataPage, offset, byteLength, vertexCount);
                        if (activeRenderPass != null) {
                            activeRenderPass.currentProgramId = 0;
                        }
                    } else {
                        tier2Helper.drawArraysTier2B(pipeline, contextEpoch, effectiveBlend, boundTextures, texCount,
                                dataPage, offset, byteLength, vertexCount);
                        if (activeRenderPass != null) {
                            activeRenderPass.currentProgramId = pipeline.fallbackProgramId();
                        }
                    }
                    return;
                }
                final int stride = desc.vertexLayout().strideBytes();

                stateTracker.captureLegacyArrayBufferIfUnknown();
                final RingSlice slice = ringBuffer.write(byteLength, stride, (dst, baseOff) -> dst.put(baseOff, dataPage, offset, byteLength));
                if (ringBuffer.lastUploadBoundArrayBuffer()) {
                    stateTracker.onModernArrayBufferBound(slice.bufferId());
                }

                preparePipeline(pipeline, slice.bufferId(), slice.byteOffset());
                stateTracker.enterModern(
                        pipeline.programId(),
                        pipeline.vaoId(),
                        effectiveBlend,
                        desc.stencilState(),
                        desc.colorMask(),
                        desc.alphaTestMode(),
                        boundTextures,
                        texCount
                );
                if (activeRenderPass != null) {
                    activeRenderPass.currentProgramId = pipeline.programId();
                }
                statDraws++;
                statBatches++;
                statStateChanges++;
                backend.drawArrays(desc.primitiveMode(), 0, vertexCount);
            }

            @Override
            public void onDrawArraysMulti(final RenderPipeline pipeline,
                                          final BlendMode blendOverride,
                                          final int[] textures,
                                          final int textureCount,
                                          final ByteBuffer dataPage,
                                          final int offset,
                                          final int byteLength,
                                          final int vertexCount) {
                if (vertexCount <= 0 || byteLength <= 0) {
                    return;
                }
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final BlendMode effectiveBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
                final int[] boundTextures = textureCount > 0 ? textures : null;
                if (shouldUseTier2(desc)) {
                    statDraws++;
                    statBatches++;
                    statStateChanges++;
                    if (tier2Helper.isTier2A(desc)) {
                        tier2Helper.drawArraysTier2A(pipeline, effectiveBlend, boundTextures, textureCount,
                                dataPage, offset, byteLength, vertexCount);
                        if (activeRenderPass != null) {
                            activeRenderPass.currentProgramId = 0;
                        }
                    } else {
                        tier2Helper.drawArraysTier2B(pipeline, contextEpoch, effectiveBlend, boundTextures, textureCount,
                                dataPage, offset, byteLength, vertexCount);
                        if (activeRenderPass != null) {
                            activeRenderPass.currentProgramId = pipeline.fallbackProgramId();
                        }
                    }
                    return;
                }
                final int stride = desc.vertexLayout().strideBytes();

                stateTracker.captureLegacyArrayBufferIfUnknown();
                final RingSlice slice = ringBuffer.write(byteLength, stride, (dst, baseOff) -> dst.put(baseOff, dataPage, offset, byteLength));
                if (ringBuffer.lastUploadBoundArrayBuffer()) {
                    stateTracker.onModernArrayBufferBound(slice.bufferId());
                }
                preparePipeline(pipeline, slice.bufferId(), slice.byteOffset());
                stateTracker.enterModern(
                        pipeline.programId(),
                        pipeline.vaoId(),
                        effectiveBlend,
                        desc.stencilState(),
                        desc.colorMask(),
                        desc.alphaTestMode(),
                        boundTextures,
                        textureCount
                );
                if (activeRenderPass != null) {
                    activeRenderPass.currentProgramId = pipeline.programId();
                }
                statDraws++;
                statBatches++;
                statStateChanges++;
                backend.drawArrays(desc.primitiveMode(), 0, vertexCount);
            }

            @Override
            public void onDrawQuads(final RenderPipeline pipeline,
                                    final BlendMode blendOverride,
                                    final int textureId,
                                    final int[] textures,
                                    final int textureCount,
                                    final ByteBuffer dataPage,
                                    final int offset,
                                    final int byteLength,
                                    final int quadCount) {
                if (quadCount <= 0 || byteLength <= 0) {
                    return;
                }
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final BlendMode effectiveBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
                final int stride = desc.vertexLayout().strideBytes();
                final int quadBytes = stride * 4;
                final int[] boundTextures;
                final int boundTexCount;
                if (textureCount >= 0) {
                    boundTextures = textureCount > 0 ? textures : null;
                    boundTexCount = textureCount;
                } else if (desc.textureSlotCount() > 0) {
                    singleTextureScratch[0] = resolveSingleTexture(textureId);
                    boundTextures = singleTextureScratch;
                    boundTexCount = 1;
                } else {
                    boundTextures = null;
                    boundTexCount = 0;
                }

                final int eboId = sharedQuadEbo(Math.min(quadCount, MAX_SHARED_SHORT_QUADS));
                final boolean useTier2 = shouldUseTier2(desc);
                final boolean useBaseVertex = !useTier2 && capabilities().drawElementsBaseVertex();
                int remainingQuads = quadCount;
                int srcOffset = offset;
                while (remainingQuads > 0) {
                    final int chunkQuads = Math.min(remainingQuads, MAX_SHARED_SHORT_QUADS);
                    final int chunkBytes = chunkQuads * quadBytes;
                    final int copyOffset = srcOffset;
                    if (useTier2) {
                        statDraws++;
                        statBatches++;
                        statStateChanges++;
                        if (tier2Helper.isTier2A(desc)) {
                            tier2Helper.drawIndexedTier2A(pipeline, effectiveBlend, boundTextures, boundTexCount,
                                    eboId, chunkQuads * 6, GL11.GL_UNSIGNED_SHORT, 0L,
                                    dataPage, copyOffset, chunkBytes);
                            if (activeRenderPass != null) {
                                activeRenderPass.currentProgramId = 0;
                            }
                        } else {
                            tier2Helper.drawIndexedTier2B(pipeline, contextEpoch, effectiveBlend, boundTextures, boundTexCount,
                                    eboId, chunkQuads * 6, GL11.GL_UNSIGNED_SHORT, 0L,
                                    dataPage, copyOffset, chunkBytes);
                            if (activeRenderPass != null) {
                                activeRenderPass.currentProgramId = pipeline.fallbackProgramId();
                            }
                        }
                    } else {
                        stateTracker.captureLegacyArrayBufferIfUnknown();
                        final RingSlice slice = ringBuffer.write(chunkBytes, stride,
                                (dst, baseOff) -> dst.put(baseOff, dataPage, copyOffset, chunkBytes));
                        if (ringBuffer.lastUploadBoundArrayBuffer()) {
                            stateTracker.onModernArrayBufferBound(slice.bufferId());
                        }
                        submitIndexedInternal(
                                pipeline,
                                slice,
                                eboId,
                                chunkQuads * 6,
                                GL11.GL_UNSIGNED_SHORT,
                                0L,
                                0,
                                useBaseVertex,
                                effectiveBlend,
                                desc.stencilState(),
                                desc.colorMask(),
                                desc.alphaTestMode(),
                                boundTextures,
                                boundTexCount
                        );
                    }
                    remainingQuads -= chunkQuads;
                    srcOffset += chunkBytes;
                }
            }

            @Override
            public void onDrawIndexed(final RenderPipeline pipeline,
                                      final BlendMode blendOverride,
                                      final int textureId,
                                      final int elementBufferId,
                                      final int indexCount,
                                      final int indexType,
                                      final long indicesOffset,
                                      final ByteBuffer dataPage,
                                      final int offset,
                                      final int byteLength,
                                      final int vertexCount) {
                if (indexCount <= 0 || vertexCount <= 0 || byteLength <= 0) {
                    return;
                }
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final BlendMode effectiveBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
                final int texCount = desc.textureSlotCount() > 0 ? 1 : 0;
                if (texCount > 0) {
                    singleTextureScratch[0] = resolveSingleTexture(textureId);
                }
                final int[] boundTextures = texCount > 0 ? singleTextureScratch : null;
                if (shouldUseTier2(desc)) {
                    statDraws++;
                    statBatches++;
                    statStateChanges++;
                    if (tier2Helper.isTier2A(desc)) {
                        tier2Helper.drawIndexedTier2A(pipeline, effectiveBlend, boundTextures, texCount,
                                elementBufferId, indexCount, indexType, indicesOffset,
                                dataPage, offset, byteLength);
                        if (activeRenderPass != null) {
                            activeRenderPass.currentProgramId = 0;
                        }
                    } else {
                        tier2Helper.drawIndexedTier2B(pipeline, contextEpoch, effectiveBlend, boundTextures, texCount,
                                elementBufferId, indexCount, indexType, indicesOffset,
                                dataPage, offset, byteLength);
                        if (activeRenderPass != null) {
                            activeRenderPass.currentProgramId = pipeline.fallbackProgramId();
                        }
                    }
                    return;
                }
                final int stride = desc.vertexLayout().strideBytes();

                stateTracker.captureLegacyArrayBufferIfUnknown();
                final RingSlice slice = ringBuffer.write(byteLength, stride, (dst, baseOff) -> dst.put(baseOff, dataPage, offset, byteLength));
                if (ringBuffer.lastUploadBoundArrayBuffer()) {
                    stateTracker.onModernArrayBufferBound(slice.bufferId());
                }

                submitIndexedInternal(
                        pipeline,
                        slice,
                        elementBufferId,
                        indexCount,
                        indexType,
                        indicesOffset,
                        0,
                        true,
                        effectiveBlend,
                        desc.stencilState(),
                        desc.colorMask(),
                        desc.alphaTestMode(),
                        boundTextures,
                        texCount
                );
            }

            @Override
            public void onDrawIndexedMulti(final RenderPipeline pipeline,
                                           final BlendMode blendOverride,
                                           final int[] textures,
                                           final int textureCount,
                                           final int elementBufferId,
                                           final int indexCount,
                                           final int indexType,
                                           final long indicesOffset,
                                           final ByteBuffer dataPage,
                                           final int offset,
                                           final int byteLength,
                                           final int vertexCount) {
                if (indexCount <= 0 || vertexCount <= 0 || byteLength <= 0) {
                    return;
                }
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final BlendMode effectiveBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
                final int[] boundTextures = textureCount > 0 ? textures : null;
                if (shouldUseTier2(desc)) {
                    statDraws++;
                    statBatches++;
                    statStateChanges++;
                    if (tier2Helper.isTier2A(desc)) {
                        tier2Helper.drawIndexedTier2A(pipeline, effectiveBlend, boundTextures, textureCount,
                                elementBufferId, indexCount, indexType, indicesOffset,
                                dataPage, offset, byteLength);
                        if (activeRenderPass != null) {
                            activeRenderPass.currentProgramId = 0;
                        }
                    } else {
                        tier2Helper.drawIndexedTier2B(pipeline, contextEpoch, effectiveBlend, boundTextures, textureCount,
                                elementBufferId, indexCount, indexType, indicesOffset,
                                dataPage, offset, byteLength);
                        if (activeRenderPass != null) {
                            activeRenderPass.currentProgramId = pipeline.fallbackProgramId();
                        }
                    }
                    return;
                }
                final int stride = desc.vertexLayout().strideBytes();

                stateTracker.captureLegacyArrayBufferIfUnknown();
                final RingSlice slice = ringBuffer.write(byteLength, stride, (dst, baseOff) -> dst.put(baseOff, dataPage, offset, byteLength));
                if (ringBuffer.lastUploadBoundArrayBuffer()) {
                    stateTracker.onModernArrayBufferBound(slice.bufferId());
                }
                submitIndexedInternal(
                        pipeline,
                        slice,
                        elementBufferId,
                        indexCount,
                        indexType,
                        indicesOffset,
                        0,
                        capabilities().drawElementsBaseVertex(),
                        effectiveBlend,
                        desc.stencilState(),
                        desc.colorMask(),
                        desc.alphaTestMode(),
                        boundTextures,
                        textureCount
                );
            }

            @Override
            public void onUniform1f(final RenderPipeline pipeline, final String uniformName, final float x) {
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                if (shouldUseTier2(desc)) {
                    if (tier2Helper.isTier2B(desc)) {
                        tier2Helper.applyUniform1fTier2B(pipeline, contextEpoch, uniformName, x);
                    }
                    return;
                }
                final int loc = prepareTier1Uniform(pipeline, uniformName);
                if (loc >= 0) {
                    backend.uniform1f(loc, x);
                }
            }

            @Override
            public void onUniform2f(final RenderPipeline pipeline, final String uniformName,
                                    final float x, final float y) {
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                if (shouldUseTier2(desc)) {
                    if (tier2Helper.isTier2B(desc)) {
                        tier2Helper.applyUniform2fTier2B(pipeline, contextEpoch, uniformName, x, y);
                    }
                    return;
                }
                final int loc = prepareTier1Uniform(pipeline, uniformName);
                if (loc >= 0) {
                    backend.uniform2f(loc, x, y);
                }
            }

            @Override
            public void onUniform4f(final RenderPipeline pipeline,
                                    final String uniformName,
                                    final float x,
                                    final float y,
                                    final float z,
                                    final float w) {
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                if (shouldUseTier2(desc)) {
                    if (tier2Helper.isTier2B(desc)) {
                        tier2Helper.applyUniform4fTier2B(pipeline, contextEpoch, uniformName, x, y, z, w);
                    }
                    return;
                }
                final int loc = prepareTier1Uniform(pipeline, uniformName);
                if (loc >= 0) {
                    backend.uniform4f(loc, x, y, z, w);
                }
            }

            @Override
            public void onUniformMatrix4f(final RenderPipeline pipeline,
                                          final String uniformName,
                                          final float[] matrix16) {
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                if (shouldUseTier2(desc)) {
                    if (tier2Helper.isTier2A(desc)) {
                        tier2Helper.recordTier2AMatrix(pipeline, uniformName, matrix16);
                    } else if (tier2Helper.isTier2B(desc)) {
                        tier2Helper.applyUniformMatrix4fTier2B(pipeline, contextEpoch, uniformName, matrix16);
                    }
                    return;
                }
                final int loc = prepareTier1Uniform(pipeline, uniformName);
                if (loc >= 0) {
                    backend.uniformMatrix4fv(loc, false, matrix16);
                }
            }

            private int prepareTier1Uniform(final RenderPipeline pipeline, final String uniformName) {
                stateTracker.captureLegacyArrayBufferIfUnknown();
                final int vboId = ringBuffer.ensureInitialized();
                if (ringBuffer.lastUploadBoundArrayBuffer()) {
                    stateTracker.onModernArrayBufferBound(vboId);
                }
                preparePipeline(pipeline, vboId, 0L);
                final int loc = pipeline.uniformLocation(uniformName);
                if (loc >= 0) {
                    stateTracker.captureLegacyProgramIfUnknown();
                    backend.useProgram(pipeline.programId());
                    stateTracker.onModernProgramBound(pipeline.programId());
                }
                return loc;
            }

            @Override
            public void onUploadBuffer(final int target,
                                       final int bufferId,
                                       final long dstOffset,
                                       final ByteBuffer dataPage,
                                       final int offset,
                                       final int byteLength) {
                if (byteLength <= 0) {
                    return;
                }
                flushOpenBatch();
                if (target == GL15.GL_ARRAY_BUFFER) {
                    stateTracker.captureLegacyArrayBufferIfUnknown();
                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
                    stateTracker.onModernArrayBufferBound(bufferId);
                    uploadBufferSubData(GL15.GL_ARRAY_BUFFER, dstOffset, dataPage, offset, byteLength);
                    return;
                }
                if (target == GL15.GL_ELEMENT_ARRAY_BUFFER) {
                    stateTracker.setModernVao(0);
                    stateTracker.captureLegacyVao0ElementArrayBufferIfUnknown();
                    backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, bufferId);
                    stateTracker.onModernVao0ElementArrayBufferBound(bufferId);
                    uploadBufferSubData(GL15.GL_ELEMENT_ARRAY_BUFFER, dstOffset, dataPage, offset, byteLength);
                    return;
                }
                if (target == GL43.GL_SHADER_STORAGE_BUFFER) {
                    final int prevSsbo;
                    if (stateTracker.isLegacyShaderStorageBufferKnown()) {
                        prevSsbo = stateTracker.legacyShaderStorageBuffer();
                    } else {
                        prevSsbo = backend.getInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
                        stateTracker.onLegacyBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, prevSsbo);
                    }
                    backend.bindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, bufferId);
                    try {
                        uploadBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, dstOffset, dataPage, offset, byteLength);
                    } finally {
                        backend.bindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, prevSsbo);
                    }
                    return;
                }
                if (target == GL31.GL_UNIFORM_BUFFER) {
                    final int prevUbo;
                    if (stateTracker.isLegacyUniformBufferKnown()) {
                        prevUbo = stateTracker.legacyUniformBuffer();
                    } else {
                        prevUbo = backend.getInteger(GL31.GL_UNIFORM_BUFFER_BINDING);
                        stateTracker.onLegacyBindBuffer(GL31.GL_UNIFORM_BUFFER, prevUbo);
                    }
                    backend.bindBuffer(GL31.GL_UNIFORM_BUFFER, bufferId);
                    try {
                        uploadBufferSubData(GL31.GL_UNIFORM_BUFFER, dstOffset, dataPage, offset, byteLength);
                    } finally {
                        backend.bindBuffer(GL31.GL_UNIFORM_BUFFER, prevUbo);
                    }
                    return;
                }
                backend.bindBuffer(target, bufferId);
                try {
                    uploadBufferSubData(target, dstOffset, dataPage, offset, byteLength);
                } finally {
                    backend.bindBuffer(target, 0);
                }
            }

            private void uploadBufferSubData(final int target,
                                             final long dstOffset,
                                             final ByteBuffer dataPage,
                                             final int offset,
                                             final int byteLength) {
                if (dataPage.isDirect()) {
                    backend.bufferSubData(target, dstOffset, dataPage.slice(offset, byteLength));
                    return;
                }
                if (dataPage.hasArray()) {
                    backend.bufferSubData(target, dstOffset, dataPage.array(), dataPage.arrayOffset() + offset, byteLength);
                    return;
                }
                try (DirectBufferLease lease = DirectBufferPool.global().borrow(byteLength)) {
                    final ByteBuffer staged = lease.buffer();
                    staged.put(0, dataPage, offset, byteLength);
                    staged.position(0).limit(byteLength);
                    backend.bufferSubData(target, dstOffset, staged);
                }
            }

            @Override
            public void onCopyBuffer(final int srcBufferId,
                                     final long srcOffset,
                                     final int dstBufferId,
                                     final long dstOffset,
                                     final long byteLength) {
                if (byteLength <= 0L) {
                    return;
                }
                flushOpenBatch();
                backend.bindBuffer(GL31.GL_COPY_READ_BUFFER, srcBufferId);
                backend.bindBuffer(GL31.GL_COPY_WRITE_BUFFER, dstBufferId);
                try {
                    backend.copyBufferSubData(
                            GL31.GL_COPY_READ_BUFFER,
                            GL31.GL_COPY_WRITE_BUFFER,
                            srcOffset,
                            dstOffset,
                            byteLength
                    );
                } finally {
                    backend.bindBuffer(GL31.GL_COPY_READ_BUFFER, 0);
                    backend.bindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
                }
            }

            @Override
            public void onReadPixels(final int x,
                                     final int y,
                                     final int width,
                                     final int height,
                                     final int format,
                                     final int type,
                                     final ByteBuffer dst) {
                if (activeRenderPass != null) {
                    activeRenderPass.readPixels(x, y, width, height, format, type, dst);
                    return;
                }
                flushOpenBatch();
                backend.readPixels(x, y, width, height, format, type, dst);
            }

            @Override
            public void onLegacy(final Runnable legacyAction) {
                if (activeRenderPass != null) {
                    throw new IllegalStateException("禁止在开放的 RenderPass 内回放兼容域动作");
                }
                if (batchedInstances > 0) {
                    statBreakLegacy++;
                }
                flushOpenBatch();
                stateTracker.ensureLegacy();
                legacyAction.run();
            }

            @Override
            public void onChildSegment(final CommandSegment child) {
                executeSegment(child);
            }
        };

        private int resolveSingleTexture(final int textureId) {
            if (textureId != CommandEncoder.TEXTURE_INHERIT_LEGACY) {
                return textureId;
            }
            stateTracker.captureLegacyTexture2dIfUnknown(0);
            return stateTracker.legacyBoundTexture2d(0);
        }

        private final StreamingRingBuffer.BufferWriter pendingBatchWriter = this::writePendingSlicesToGpu;

        @Override
        public void executeSegment(final CommandSegment segment) {
            if (segment == null) {
                return;
            }
            if (segment.isEmpty()) {
                segment.release();
                return;
            }
            final CommandSegment previousReplaying = currentReplayingSegment;
            final boolean previousRetained = currentSegmentRetained;
            currentReplayingSegment = segment;
            currentSegmentRetained = false;
            Throwable primaryFailure = null;
            try {
                segment.replay(sink);
            } catch (Throwable failure) {
                primaryFailure = failure;
                throw failure;
            } finally {
                final boolean retainedForBatch = currentSegmentRetained;
                currentReplayingSegment = previousReplaying;
                currentSegmentRetained = previousRetained;
                if (!retainedForBatch) {
                    if (primaryFailure != null) {
                        releaseSegmentSafely(segment, primaryFailure);
                    } else {
                        segment.release();
                    }
                }
            }
        }

        @Override
        public void executeSegments(final List<CommandSegment> segments) {
            if (segments == null || segments.isEmpty()) {
                return;
            }
            int nextIndex = 0;
            try {
                for (int i = 0; i < segments.size(); i++) {
                    nextIndex = i + 1;
                    final CommandSegment segment = segments.get(i);
                    if (segment != null) {
                        executeSegment(segment);
                    }
                }
            } catch (Throwable failure) {
                for (int i = nextIndex; i < segments.size(); i++) {
                    releaseSegmentSafely(segments.get(i), failure);
                }
                throw failure;
            }
        }

        @Override
        public void flushOpenBatch() {
            if (batchedInstances <= 0 || activePipeline == null) {
                return;
            }
            final RenderPipeline pipeline = activePipeline;
            final BlendMode blend = activeBlend;
            final int instanceCount = batchedInstances;
            final int bytesToUpload = pendingTotalBytes;
            final int texCount = activeTextureCount;
            Throwable primaryFailure = null;
            try {
                final GlCapabilitiesProfile caps = capabilities();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final int stride = desc.vertexLayout().strideBytes();

                stateTracker.captureLegacyArrayBufferIfUnknown();
                final RingSlice slice = ringBuffer.write(bytesToUpload, stride, pendingBatchWriter);
                if (ringBuffer.lastUploadBoundArrayBuffer()) {
                    stateTracker.onModernArrayBufferBound(slice.bufferId());
                }

                final boolean useBaseInstance = caps.baseInstance() && isElementAlignedSlice(slice, stride);
                submitPreparedInstancedInternal(
                        pipeline,
                        slice,
                        blend,
                        desc.stencilMode(),
                        desc.alphaTestMode(),
                        activeTextures,
                        texCount,
                        instanceCount,
                        useBaseInstance
                );
            } catch (Throwable failure) {
                primaryFailure = failure;
                throw failure;
            } finally {
                final Throwable releaseFailure = clearActiveBatch(primaryFailure);
                if (primaryFailure == null && releaseFailure != null) {
                    throwRuntimeOrError(releaseFailure);
                }
            }
        }

        @Override
        public RenderPassScope beginRenderPass(final RenderPassDescriptor descriptor) {
            Objects.requireNonNull(descriptor, "descriptor");
            if (activeRenderPass != null) {
                throw new IllegalStateException("RenderPass 不允许嵌套开启，请先关闭当前活动通道");
            }
            flushOpenBatch();
            stateTracker.ensureLegacy();
            final RenderTarget target = descriptor.target();
            if (!target.isDefaultBackbuffer()) {
                target.prepare(contextEpoch);
            }
            final RenderPassScopeImpl scope = new RenderPassScopeImpl(descriptor);
            scope.enter();
            activeRenderPass = scope;
            return scope;
        }

        @Override
        public boolean hasActiveRenderPass() {
            return activeRenderPass != null;
        }

        void closeActiveRenderPassIfAny() {
            if (activeRenderPass != null) {
                activeRenderPass.close();
            }
        }

        @Override
        public void preparePipeline(final RenderPipeline pipeline,
                                    final int vertexBufferId,
                                    final long baseByteOffset) {
            Objects.requireNonNull(pipeline, "pipeline");
            final boolean hasVertexAttributes = !pipeline.descriptor().vertexLayout().isEmpty();
            final boolean willCompile = !pipeline.isReady() || pipeline.preparedContextEpoch() != contextEpoch;
            if (willCompile) {
                stateTracker.captureLegacyProgramIfUnknown();
            }
            stateTracker.captureLegacyVaoIfUnknown();
            if (hasVertexAttributes) {
                stateTracker.captureLegacyArrayBufferIfUnknown();
            }
            final boolean touchedGl;
            try {
                touchedGl = pipeline.prepare(vertexBufferId, baseByteOffset, contextEpoch);
            } catch (RuntimeException | Error e) {
                stateTracker.invalidateModernBindings();
                if (activeRenderPass != null) {
                    activeRenderPass.currentProgramId = -1;
                }
                throw e;
            }
            if (willCompile) {
                stateTracker.onModernProgramBound(pipeline.programId());
                if (activeRenderPass != null) {
                    activeRenderPass.currentProgramId = pipeline.programId();
                }
                pipelineBoundEbos.remove(pipeline);
            }
            if (touchedGl) {
                stateTracker.onModernVaoBound(pipeline.vaoId());
                if (hasVertexAttributes) {
                    stateTracker.onModernArrayBufferBound(vertexBufferId);
                }
            }
        }

        @Override
        public void submitInstanced(final RenderPipeline pipeline,
                                    final RingSlice slice,
                                    final BlendMode blend,
                                    final StencilMode stencil,
                                    final AlphaTestMode alphaTest,
                                    final int[] textures,
                                    final int textureCount,
                                    final int instanceCount,
                                    final boolean useBaseInstance) {
            Objects.requireNonNull(pipeline, "pipeline");
            Objects.requireNonNull(slice, "slice");
            if (instanceCount <= 0) {
                return;
            }
            flushOpenBatch();
            submitPreparedInstancedInternal(
                    pipeline,
                    slice,
                    blend,
                    stencil,
                    alphaTest,
                    textures,
                    textureCount,
                    instanceCount,
                    useBaseInstance
                            && capabilities().baseInstance()
                            && isElementAlignedSlice(slice, pipeline.descriptor().vertexLayout().strideBytes())
            );
        }

        @Override
        public void submitIndexed(final RenderPipeline pipeline,
                                  final RingSlice slice,
                                  final int elementBufferId,
                                  final int indexCount,
                                  final int indexType,
                                  final long indicesOffset,
                                  final int vertexOffsetInSlice,
                                  final boolean useBaseVertex,
                                  final BlendMode blend,
                                  final StencilMode stencil,
                                  final AlphaTestMode alphaTest,
                                  final int[] textures,
                                  final int textureCount) {
            final RenderPipelineDescriptor desc = Objects.requireNonNull(pipeline, "pipeline").descriptor();
            submitIndexedInternal(
                    pipeline,
                    slice,
                    elementBufferId,
                    indexCount,
                    indexType,
                    indicesOffset,
                    vertexOffsetInSlice,
                    useBaseVertex,
                    blend,
                    stencil == null ? desc.stencilState() : StencilState.fromMode(stencil),
                    desc.colorMask(),
                    alphaTest,
                    textures,
                    textureCount
            );
        }

        private void submitIndexedInternal(final RenderPipeline pipeline,
                                           final RingSlice slice,
                                           final int elementBufferId,
                                           final int indexCount,
                                           final int indexType,
                                           final long indicesOffset,
                                           final int vertexOffsetInSlice,
                                           final boolean useBaseVertex,
                                           final BlendMode blend,
                                           final StencilState stencil,
                                           final ColorMask colorMask,
                                           final AlphaTestMode alphaTest,
                                           final int[] textures,
                                           final int textureCount) {
            Objects.requireNonNull(pipeline, "pipeline");
            Objects.requireNonNull(slice, "slice");
            if (vertexOffsetInSlice < 0) {
                throw new IllegalArgumentException("vertexOffsetInSlice 不能为负数: " + vertexOffsetInSlice);
            }
            if (indexCount <= 0) {
                return;
            }
            flushOpenBatch();
            final RenderPipelineDescriptor desc = pipeline.descriptor();
            final int stride = desc.vertexLayout().strideBytes();
            final boolean effectiveBaseVertex = useBaseVertex
                    && capabilities().drawElementsBaseVertex()
                    && isElementAlignedSlice(slice, stride);
            final long vaoBaseOffset = effectiveBaseVertex
                    ? 0L
                    : slice.byteOffset() + (long) vertexOffsetInSlice * stride;
            preparePipeline(pipeline, slice.bufferId(), vaoBaseOffset);
            stateTracker.enterModern(
                    pipeline.programId(),
                    pipeline.vaoId(),
                    blend,
                    stencil,
                    colorMask,
                    alphaTest,
                    textures,
                    textureCount
            );
            final Integer boundEbo = pipelineBoundEbos.get(pipeline);
            if (boundEbo == null || boundEbo != elementBufferId) {
                backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elementBufferId);
                pipelineBoundEbos.put(pipeline, elementBufferId);
            }
            if (effectiveBaseVertex) {
                backend.drawElementsBaseVertex(
                        desc.primitiveMode(),
                        indexCount,
                        indexType,
                        indicesOffset,
                        slice.baseElement() + vertexOffsetInSlice
                );
            } else {
                backend.drawElements(desc.primitiveMode(), indexCount, indexType, indicesOffset);
            }
            statDraws++;
            statBatches++;
            statStateChanges++;
            if (activeRenderPass != null) {
                activeRenderPass.currentProgramId = pipeline.programId();
            }
        }

        @Override
        public void ensureLegacy() {
            Throwable primaryFailure = null;
            try {
                try {
                    closeActiveRenderPassIfAny();
                } catch (Throwable closeFailure) {
                    primaryFailure = closeFailure;
                    throw closeFailure;
                } finally {
                    if (batchedInstances > 0) {
                        statBreakLegacy++;
                    }
                    if (primaryFailure != null) {
                        try {
                            flushOpenBatch();
                        } catch (Throwable flushFailure) {
                            attachCleanupFailure("[Flare2D] 关闭 RenderPass 失败后刷出挂起批次出错", primaryFailure, flushFailure);
                        }
                    } else {
                        flushOpenBatch();
                    }
                }
            } catch (Throwable failure) {
                if (primaryFailure == null) {
                    primaryFailure = failure;
                }
                throw failure;
            } finally {
                final Throwable releaseFailure = clearActiveBatch(primaryFailure);
                try {
                    stateTracker.ensureLegacy();
                } catch (Throwable restoreFailure) {
                    if (primaryFailure != null) {
                        attachCleanupFailure("[Flare2D] 还原兼容域状态时出错", primaryFailure, restoreFailure);
                    } else if (releaseFailure != null) {
                        attachCleanupFailure("[Flare2D] 还原兼容域状态时出错", releaseFailure, restoreFailure);
                        throwRuntimeOrError(releaseFailure);
                    } else {
                        throw restoreFailure;
                    }
                }
                if (primaryFailure == null && releaseFailure != null) {
                    throwRuntimeOrError(releaseFailure);
                }
            }
        }

        private void submitPreparedInstancedInternal(final RenderPipeline pipeline,
                                                     final RingSlice slice,
                                                     final BlendMode blend,
                                                     final StencilMode stencil,
                                                     final AlphaTestMode alphaTest,
                                                     final int[] textures,
                                                     final int textureCount,
                                                     final int instanceCount,
                                                     final boolean drawWithBaseInstance) {
            final RenderPipelineDescriptor desc = pipeline.descriptor();
            final long vaoBaseOffset = drawWithBaseInstance ? 0L : slice.byteOffset();
            preparePipeline(pipeline, slice.bufferId(), vaoBaseOffset);
            stateTracker.enterModern(
                    pipeline.programId(),
                    pipeline.vaoId(),
                    blend,
                    stencil,
                    alphaTest,
                    textures,
                    textureCount
            );
            statDraws++;
            statBatches++;
            statStateChanges++;
            if (drawWithBaseInstance) {
                backend.drawArraysInstancedBaseInstance(
                        desc.primitiveMode(),
                        0,
                        desc.verticesPerInstance(),
                        instanceCount,
                        slice.baseElement()
                );
            } else {
                backend.drawArraysInstanced(
                        desc.primitiveMode(),
                        0,
                        desc.verticesPerInstance(),
                        instanceCount
                );
            }
            if (activeRenderPass != null) {
                activeRenderPass.currentProgramId = pipeline.programId();
            }
        }

        private void acceptDraw(final RenderPipeline pipeline,
                                final BlendMode blendOverride,
                                final int textureId,
                                final ByteBuffer dataPage,
                                final int offset,
                                final int byteLength,
                                final int instanceCount) {
            if (instanceCount <= 0 || byteLength <= 0) {
                return;
            }
            final RenderPipelineDescriptor desc = pipeline.descriptor();
            final BlendMode effectiveBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
            final int stride = desc.vertexLayout().strideBytes();
            final int segmentSizeBytes = ringBuffer.segmentSizeBytes();
            final int alignWaste = (segmentSizeBytes % stride == 0) ? 0 : (stride - gcd(segmentSizeBytes, stride));
            final int usableBytes = segmentSizeBytes - alignWaste;
            if (usableBytes < stride) {
                throw new IllegalArgumentException(
                        "环形缓冲单段可用容量不足以容纳单个实例: segmentSizeBytes=" + segmentSizeBytes
                                + ", stride=" + stride + ", alignWaste=" + alignWaste
                );
            }
            final int segmentInstanceCap = usableBytes / stride;
            final int effectiveMaxInstances = Math.min(maxBatchInstances, segmentInstanceCap);

            final int configuredSlots = desc.textureSlotCount();
            final boolean multiTexture = desc.supportsMultiTextureBatching();
            final int maxSlots;
            if (configuredSlots == 0) {
                maxSlots = 0;
            } else if (multiTexture) {
                final int hardwareLimit = Math.min(configuredSlots, capabilities().maxTextureImageUnits());
                maxSlots = stateTracker.availableTextureSlots(hardwareLimit);
            } else {
                maxSlots = 1;
            }

            int remainingInstances = instanceCount;
            int currentOffset = offset;
            while (remainingInstances > 0) {
                final int chunkInstances = Math.min(remainingInstances, effectiveMaxInstances);
                final int chunkBytes = chunkInstances * stride;

                int resolvedSlot = resolveOrMergeBatch(pipeline, effectiveBlend, textureId, chunkInstances, effectiveMaxInstances, maxSlots, multiTexture);
                if (resolvedSlot == -2) {
                    flushOpenBatch();
                    resolvedSlot = startNewBatch(pipeline, effectiveBlend, textureId, maxSlots);
                }

                ensureSliceCapacity(pendingSliceCount + 1);
                final int sliceIdx = pendingSliceCount++;
                pendingPages[sliceIdx] = dataPage;
                pendingOffsets[sliceIdx] = currentOffset;
                pendingByteLengths[sliceIdx] = chunkBytes;
                pendingInstanceCounts[sliceIdx] = chunkInstances;
                pendingSlots[sliceIdx] = resolvedSlot;
                pendingTotalBytes += chunkBytes;
                batchedInstances += chunkInstances;
                if (currentReplayingSegment != null && !currentSegmentRetained) {
                    retainedSegments.add(currentReplayingSegment);
                    currentSegmentRetained = true;
                }

                currentOffset += chunkBytes;
                remainingInstances -= chunkInstances;
            }
        }

        private void writePendingSlicesToGpu(final ByteBuffer dst, final int baseOffset) {
            final RenderPipelineDescriptor desc = activePipeline.descriptor();
            final boolean multiTexture = desc.supportsMultiTextureBatching();
            final int stride = desc.vertexLayout().strideBytes();
            final int texSlotOffset = desc.texSlotAttributeByteOffset();

            int writePos = baseOffset;
            for (int i = 0; i < pendingSliceCount; i++) {
                final int chunkBytes = pendingByteLengths[i];
                dst.put(writePos, pendingPages[i], pendingOffsets[i], chunkBytes);
                if (multiTexture) {
                    final float slotFloat = (float) pendingSlots[i];
                    final int instances = pendingInstanceCounts[i];
                    for (int inst = 0; inst < instances; inst++) {
                        dst.putFloat(writePos + inst * stride + texSlotOffset, slotFloat);
                    }
                }
                writePos += chunkBytes;
            }
        }

        private int resolveOrMergeBatch(final RenderPipeline pipeline,
                                        final BlendMode effectiveBlend,
                                        final int textureId,
                                        final int incomingInstances,
                                        final int effectiveMaxInstances,
                                        final int maxSlots,
                                        final boolean multiTexture) {
            if (activePipeline == null) {
                return -2;
            }
            if (activePipeline != pipeline) {
                statBreakPipeline++;
                return -2;
            }
            if (activeBlend == null || !activeBlend.equals(effectiveBlend)) {
                statBreakState++;
                return -2;
            }
            if (batchedInstances + incomingInstances > effectiveMaxInstances) {
                statBreakCapacity++;
                return -2;
            }
            if (maxSlots == 0) {
                return -1;
            }
            if (!multiTexture) {
                if (activeTextureCount == 1 && activeTextures[0] == textureId) {
                    return 0;
                }
                statBreakTexture++;
                return -2;
            }
            for (int i = 0; i < activeTextureCount; i++) {
                if (activeTextures[i] == textureId) {
                    return i;
                }
            }
            if (activeTextureCount < maxSlots) {
                final int newSlot = activeTextureCount++;
                activeTextures[newSlot] = textureId;
                return newSlot;
            }
            statBreakTexture++;
            return -2;
        }

        private int startNewBatch(final RenderPipeline pipeline,
                                  final BlendMode effectiveBlend,
                                  final int textureId,
                                  final int maxSlots) {
            activePipeline = pipeline;
            activeBlend = effectiveBlend;
            pendingSliceCount = 0;
            pendingTotalBytes = 0;
            batchedInstances = 0;
            if (maxSlots > 0) {
                activeTextures[0] = textureId;
                activeTextureCount = 1;
                return 0;
            }
            activeTextureCount = 0;
            return -1;
        }

        @Override
        public FlareReplayStatsSnapshot drainSubmissionStats() {
            ringBuffer.drainUploadStats(ringStatsScratch);
            final long uploaded = ringStatsScratch[0];
            final int wraps = (int) Math.min(Integer.MAX_VALUE, ringStatsScratch[1]);
            final int fences = (int) Math.min(Integer.MAX_VALUE, ringStatsScratch[2]);
            final long fenceWaitNs = ringStatsScratch[3];
            if (statDraws == 0 && statBatches == 0 && uploaded == 0L && wraps == 0
                    && fences == 0 && fenceWaitNs == 0L && statStateChanges == 0) {
                return FlareReplayStatsSnapshot.EMPTY;
            }
            final FlareReplayStatsSnapshot snapshot = new FlareReplayStatsSnapshot(
                    statDraws,
                    statBatches,
                    statBreakPipeline,
                    statBreakState,
                    statBreakTexture,
                    statBreakCapacity,
                    statBreakLegacy,
                    uploaded,
                    wraps,
                    fences,
                    fenceWaitNs,
                    statStateChanges
            );
            statDraws = 0;
            statBatches = 0;
            statBreakPipeline = 0;
            statBreakState = 0;
            statBreakTexture = 0;
            statBreakCapacity = 0;
            statBreakLegacy = 0;
            statStateChanges = 0;
            return snapshot;
        }

        @Override
        public void resetSubmissionStats() {
            ringBuffer.drainUploadStats(null);
            statDraws = 0;
            statBatches = 0;
            statBreakPipeline = 0;
            statBreakState = 0;
            statBreakTexture = 0;
            statBreakCapacity = 0;
            statBreakLegacy = 0;
            statStateChanges = 0;
        }

        private void clearActiveBatch() {
            final Throwable releaseFailure = clearActiveBatch(null);
            if (releaseFailure != null) {
                throwRuntimeOrError(releaseFailure);
            }
        }

        private Throwable clearActiveBatch(final Throwable primaryFailure) {
            if (pendingSliceCount > 0) {
                Arrays.fill(pendingPages, 0, pendingSliceCount, null);
                pendingSliceCount = 0;
            }
            activePipeline = null;
            activeBlend = null;
            activeTextureCount = 0;
            pendingTotalBytes = 0;
            batchedInstances = 0;
            if (retainedSegments.isEmpty()) {
                return null;
            }
            Throwable firstReleaseFailure = null;
            final int count = retainedSegments.size();
            for (int i = 0; i < count; i++) {
                final CommandSegment segment = retainedSegments.get(i);
                if (segment == currentReplayingSegment) {
                    // 当前段仍在 replay 循环内，后续条目可能继续读取其 dataPage，延迟至 executeSegment 退出时决定是否释放。
                    currentSegmentRetained = false;
                    continue;
                }
                try {
                    segment.release();
                } catch (Throwable releaseFailure) {
                    if (primaryFailure != null) {
                        attachCleanupFailure("[Flare2D] 释放已冲刷命令段时出错", primaryFailure, releaseFailure);
                    } else if (firstReleaseFailure == null) {
                        firstReleaseFailure = releaseFailure;
                        LOGGER.log(System.Logger.Level.ERROR, "[Flare2D] 释放已冲刷命令段时出错", releaseFailure);
                    } else {
                        attachCleanupFailure("[Flare2D] 释放已冲刷命令段时出错", firstReleaseFailure, releaseFailure);
                    }
                }
            }
            retainedSegments.clear();
            return firstReleaseFailure;
        }

        private void ensureSliceCapacity(final int required) {
            if (required <= pendingPages.length) {
                return;
            }
            final int newCap = Math.max(required, pendingPages.length << 1);
            pendingPages = Arrays.copyOf(pendingPages, newCap);
            pendingOffsets = Arrays.copyOf(pendingOffsets, newCap);
            pendingByteLengths = Arrays.copyOf(pendingByteLengths, newCap);
            pendingInstanceCounts = Arrays.copyOf(pendingInstanceCounts, newCap);
            pendingSlots = Arrays.copyOf(pendingSlots, newCap);
        }

        private final class RenderPassScopeImpl implements RenderPassScope {
            private static final int HIGH_SLOT_COUNT =
                    RenderPipelineDescriptor.MAX_PIPELINE_TEXTURE_SLOTS - GlStateTracker.MAX_TRACKED_TEX_UNITS;

            private final RenderPassDescriptor descriptor;
            private final RenderTarget target;

            private boolean open = true;
            private int currentProgramId = -1;

            private boolean fboChanged;
            private int prevDrawFbo;

            private boolean viewportModified;
            private final int[] prevViewport = new int[4];

            private boolean depthDisabled;
            private boolean scissorModified;
            private boolean prevScissorEnabled;
            private boolean scissorBoxSaved;
            private final int[] prevScissorBox = new int[4];
            private boolean cullDisabled;

            private boolean clearColorModified;
            private final float[] prevClearColor = new float[4];

            private boolean colorMaskModified;

            private boolean stencilStateSaved;
            private int prevStencilWriteMask;
            private int prevStencilFunc;
            private int prevStencilRef;
            private int prevStencilValueMask;
            private int prevStencilFail;
            private int prevStencilDepthFail;
            private int prevStencilPass;
            private int prevStencilBackWriteMask;
            private int prevStencilBackFunc;
            private int prevStencilBackRef;
            private int prevStencilBackValueMask;
            private int prevStencilBackFail;
            private int prevStencilBackDepthFail;
            private int prevStencilBackPass;
            private int prevClearStencil;

            private boolean ssboSaved;
            private int prevGenericSsbo;
            private int[] touchedSsboSlots = new int[4];
            private int touchedSsboSlotCount;

            private final int[] boundHighSlots = new int[HIGH_SLOT_COUNT];
            private int maxTouchedHighSlot;

            RenderPassScopeImpl(final RenderPassDescriptor descriptor) {
                this.descriptor = descriptor;
                this.target = descriptor.target();
                Arrays.fill(this.boundHighSlots, -1);
            }

            void enter() {
                try {
                    if (stateTracker.isLegacyDrawFramebufferKnown()) {
                        prevDrawFbo = stateTracker.legacyDrawFramebuffer();
                    } else {
                        prevDrawFbo = backend.getInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
                        stateTracker.onLegacyBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
                    }
                    final int targetFbo = target.framebufferId();
                    if (targetFbo != prevDrawFbo) {
                        backend.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, targetFbo);
                        fboChanged = true;
                    }
                    if (!target.isDefaultBackbuffer()) {
                        backend.drawBuffers(target.drawBufferAttachments());
                    }

                    backend.getIntegerv(GL11.GL_VIEWPORT, prevViewport);
                    if (prevViewport[0] != descriptor.viewportX()
                            || prevViewport[1] != descriptor.viewportY()
                            || prevViewport[2] != descriptor.viewportWidth()
                            || prevViewport[3] != descriptor.viewportHeight()) {
                        backend.viewport(
                                descriptor.viewportX(),
                                descriptor.viewportY(),
                                descriptor.viewportWidth(),
                                descriptor.viewportHeight()
                        );
                        viewportModified = true;
                    }

                    if (descriptor.disableDepthTest() && backend.isEnabled(GL11.GL_DEPTH_TEST)) {
                        backend.disable(GL11.GL_DEPTH_TEST);
                        depthDisabled = true;
                    }

                    prevScissorEnabled = backend.isEnabled(GL11.GL_SCISSOR_TEST);
                    if (descriptor.scissorEnabled()) {
                        backend.getIntegerv(GL11.GL_SCISSOR_BOX, prevScissorBox);
                        scissorBoxSaved = true;
                        if (!prevScissorEnabled) {
                            backend.enable(GL11.GL_SCISSOR_TEST);
                        }
                        backend.scissor(
                                descriptor.scissorX(),
                                descriptor.scissorY(),
                                descriptor.scissorWidth(),
                                descriptor.scissorHeight()
                        );
                        scissorModified = true;
                    } else if (prevScissorEnabled) {
                        backend.disable(GL11.GL_SCISSOR_TEST);
                        scissorModified = true;
                    }

                    if (descriptor.disableCullFace() && backend.isEnabled(GL11.GL_CULL_FACE)) {
                        backend.disable(GL11.GL_CULL_FACE);
                        cullDisabled = true;
                    }

                    if (descriptor.enableAllColorMasksOnEnter()) {
                        setAllColorWriteMasksInternal(true, true, true, true);
                    }

                    if (descriptor.colorLoadOp() == LoadOp.CLEAR) {
                        backend.getFloatv(GL11.GL_COLOR_CLEAR_VALUE, prevClearColor);
                        backend.clearColor(
                                descriptor.clearRed(),
                                descriptor.clearGreen(),
                                descriptor.clearBlue(),
                                descriptor.clearAlpha()
                        );
                        clearColorModified = true;
                        backend.clear(GL11.GL_COLOR_BUFFER_BIT);
                    }

                    if (descriptor.stencilLoadOp() == LoadOp.CLEAR) {
                        clearStencilInternal(descriptor.clearStencil());
                    }
                } catch (RuntimeException | Error failure) {
                    close();
                    throw failure;
                }
            }

            @Override
            public RenderPassDescriptor descriptor() {
                return descriptor;
            }

            @Override
            public boolean isOpen() {
                return open;
            }

            @Override
            public void setColorWriteMask(final int attachmentIndex,
                                          final boolean red,
                                          final boolean green,
                                          final boolean blue,
                                          final boolean alpha) {
                ensureOpen();
                if (attachmentIndex < 0 || attachmentIndex >= target.colorAttachmentCount()) {
                    throw new IndexOutOfBoundsException(
                            "颜色附件下标越界: " + attachmentIndex + ", count=" + target.colorAttachmentCount()
                    );
                }
                ensureColorMaskBaselineCaptured();
                if (target.isDefaultBackbuffer()) {
                    backend.colorMask(red, green, blue, alpha);
                } else {
                    backend.colorMaski(attachmentIndex, red, green, blue, alpha);
                }
                colorMaskModified = true;
            }

            @Override
            public void setAllColorWriteMasks(final boolean red,
                                              final boolean green,
                                              final boolean blue,
                                              final boolean alpha) {
                ensureOpen();
                setAllColorWriteMasksInternal(red, green, blue, alpha);
            }

            private void setAllColorWriteMasksInternal(final boolean red,
                                                       final boolean green,
                                                       final boolean blue,
                                                       final boolean alpha) {
                ensureColorMaskBaselineCaptured();
                if (target.isDefaultBackbuffer()) {
                    backend.colorMask(red, green, blue, alpha);
                } else {
                    final int count = target.colorAttachmentCount();
                    for (int i = 0; i < count; i++) {
                        backend.colorMaski(i, red, green, blue, alpha);
                    }
                }
                colorMaskModified = true;
            }

            private void ensureColorMaskBaselineCaptured() {
                if (!colorMaskModified) {
                    stateTracker.captureLegacyColorMaskIfUnknown();
                }
            }

            @Override
            public void clearStencil(final int value) {
                ensureOpen();
                clearStencilInternal(value);
            }

            private void clearStencilInternal(final int value) {
                saveStencilStateIfNeeded();
                backend.stencilMask(0xFF);
                backend.clearStencil(value);
                backend.clear(GL11.GL_STENCIL_BUFFER_BIT);
            }

            @Override
            public void setStencilState(final int writeMask,
                                        final int func,
                                        final int ref,
                                        final int valueMask,
                                        final int sfail,
                                        final int dpfail,
                                        final int dppass) {
                ensureOpen();
                saveStencilStateIfNeeded();
                backend.stencilMask(writeMask);
                backend.stencilFunc(func, ref, valueMask);
                backend.stencilOp(sfail, dpfail, dppass);
            }

            private void saveStencilStateIfNeeded() {
                if (stencilStateSaved) {
                    return;
                }
                prevStencilWriteMask = backend.getInteger(GL11.GL_STENCIL_WRITEMASK);
                prevStencilFunc = backend.getInteger(GL11.GL_STENCIL_FUNC);
                prevStencilRef = backend.getInteger(GL11.GL_STENCIL_REF);
                prevStencilValueMask = backend.getInteger(GL11.GL_STENCIL_VALUE_MASK);
                prevStencilFail = backend.getInteger(GL11.GL_STENCIL_FAIL);
                prevStencilDepthFail = backend.getInteger(GL11.GL_STENCIL_PASS_DEPTH_FAIL);
                prevStencilPass = backend.getInteger(GL11.GL_STENCIL_PASS_DEPTH_PASS);
                prevStencilBackWriteMask = backend.getInteger(GL20.GL_STENCIL_BACK_WRITEMASK);
                prevStencilBackFunc = backend.getInteger(GL20.GL_STENCIL_BACK_FUNC);
                prevStencilBackRef = backend.getInteger(GL20.GL_STENCIL_BACK_REF);
                prevStencilBackValueMask = backend.getInteger(GL20.GL_STENCIL_BACK_VALUE_MASK);
                prevStencilBackFail = backend.getInteger(GL20.GL_STENCIL_BACK_FAIL);
                prevStencilBackDepthFail = backend.getInteger(GL20.GL_STENCIL_BACK_PASS_DEPTH_FAIL);
                prevStencilBackPass = backend.getInteger(GL20.GL_STENCIL_BACK_PASS_DEPTH_PASS);
                prevClearStencil = backend.getInteger(GL11.GL_STENCIL_CLEAR_VALUE);
                stencilStateSaved = true;
            }

            @Override
            public void bindStorageBuffer(final int bindingSlot, final int bufferId) {
                ensureOpen();
                if (bindingSlot < 0) {
                    throw new IllegalArgumentException("SSBO 绑定槽位不能为负数: " + bindingSlot);
                }
                if (!ssboSaved) {
                    if (stateTracker.isLegacyShaderStorageBufferKnown()) {
                        prevGenericSsbo = stateTracker.legacyShaderStorageBuffer();
                    } else {
                        prevGenericSsbo = backend.getInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING);
                        stateTracker.onLegacyBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, prevGenericSsbo);
                    }
                    ssboSaved = true;
                }
                recordTouchedSsboSlot(bindingSlot);
                backend.bindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, bindingSlot, bufferId);
            }

            private void recordTouchedSsboSlot(final int slot) {
                for (int i = 0; i < touchedSsboSlotCount; i++) {
                    if (touchedSsboSlots[i] == slot) {
                        return;
                    }
                }
                if (touchedSsboSlotCount == touchedSsboSlots.length) {
                    touchedSsboSlots = Arrays.copyOf(touchedSsboSlots, touchedSsboSlots.length << 1);
                }
                touchedSsboSlots[touchedSsboSlotCount++] = slot;
            }

            @Override
            public void setUniform4f(final RenderPipeline pipeline, final String uniformName,
                                     final float x, final float y, final float z, final float w) {
                ensureOpen();
                final int loc = ensureProgramAndUniformLocation(pipeline, uniformName);
                if (loc >= 0) {
                    backend.uniform4f(loc, x, y, z, w);
                }
            }

            @Override
            public void setUniform1i(final RenderPipeline pipeline, final String uniformName, final int value) {
                ensureOpen();
                final int loc = ensureProgramAndUniformLocation(pipeline, uniformName);
                if (loc >= 0) {
                    backend.uniform1i(loc, value);
                }
            }

            @Override
            public void setUniform1f(final RenderPipeline pipeline, final String uniformName, final float value) {
                ensureOpen();
                final int loc = ensureProgramAndUniformLocation(pipeline, uniformName);
                if (loc >= 0) {
                    backend.uniform1f(loc, value);
                }
            }

            @Override
            public void setUniformMatrix4fv(final RenderPipeline pipeline, final String uniformName,
                                            final boolean transpose, final float[] matrix) {
                ensureOpen();
                final int loc = ensureProgramAndUniformLocation(pipeline, uniformName);
                if (loc >= 0) {
                    backend.uniformMatrix4fv(loc, transpose, matrix);
                }
            }

            private int ensureProgramAndUniformLocation(final RenderPipeline pipeline, final String uniformName) {
                Objects.requireNonNull(pipeline, "pipeline");
                final int loc = pipeline.uniformLocation(uniformName);
                if (loc < 0) {
                    return -1;
                }
                final int programId = pipeline.programId();
                if (currentProgramId != programId) {
                    stateTracker.captureLegacyProgramIfUnknown();
                    backend.useProgram(programId);
                    stateTracker.onModernProgramBound(programId);
                    currentProgramId = programId;
                }
                return loc;
            }

            @Override
            public void preparePipeline(final RenderPipeline pipeline,
                                        final int vertexBufferId,
                                        final long baseByteOffset,
                                        final BlendMode blend,
                                        final StencilMode stencil,
                                        final AlphaTestMode alphaTest,
                                        final int[] textures,
                                        final int textureCount) {
                ensureOpen();
                validateTextureCount(textures, textureCount);
                flushOpenBatch();
                ReplaySessionImpl.this.preparePipeline(pipeline, vertexBufferId, baseByteOffset);
                final int trackedCount = Math.min(textureCount, GlStateTracker.MAX_TRACKED_TEX_UNITS);
                stateTracker.enterModern(
                        pipeline.programId(),
                        pipeline.vaoId(),
                        blend,
                        stencil,
                        alphaTest,
                        textures,
                        trackedCount
                );
                currentProgramId = pipeline.programId();
                if (textureCount > GlStateTracker.MAX_TRACKED_TEX_UNITS) {
                    bindHighTextureSlots(textures, textureCount);
                }
            }

            @Override
            public void drawArrays(final int primitiveMode, final int firstVertex, final int vertexCount) {
                ensureOpen();
                if (vertexCount <= 0) {
                    return;
                }
                statDraws++;
                statBatches++;
                backend.drawArrays(primitiveMode, firstVertex, vertexCount);
            }

            @Override
            public void drawInstanced(final RenderPipeline pipeline,
                                      final RingSlice slice,
                                      final BlendMode blend,
                                      final StencilMode stencil,
                                      final AlphaTestMode alphaTest,
                                      final int[] textures,
                                      final int textureCount,
                                      final int instanceCount,
                                      final boolean useBaseInstance) {
                ensureOpen();
                Objects.requireNonNull(pipeline, "pipeline");
                Objects.requireNonNull(slice, "slice");
                validateTextureCount(textures, textureCount);
                if (instanceCount <= 0) {
                    return;
                }
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final boolean drawWithBaseInstance = useBaseInstance
                        && capabilities().baseInstance()
                        && isElementAlignedSlice(slice, desc.vertexLayout().strideBytes());
                final long vaoBaseOffset = drawWithBaseInstance ? 0L : slice.byteOffset();
                ReplaySessionImpl.this.preparePipeline(pipeline, slice.bufferId(), vaoBaseOffset);
                final int trackedCount = Math.min(textureCount, GlStateTracker.MAX_TRACKED_TEX_UNITS);
                stateTracker.enterModern(
                        pipeline.programId(),
                        pipeline.vaoId(),
                        blend,
                        stencil,
                        alphaTest,
                        textures,
                        trackedCount
                );
                currentProgramId = pipeline.programId();
                if (textureCount > GlStateTracker.MAX_TRACKED_TEX_UNITS) {
                    bindHighTextureSlots(textures, textureCount);
                }
                if (drawWithBaseInstance) {
                    backend.drawArraysInstancedBaseInstance(
                            desc.primitiveMode(),
                            0,
                            desc.verticesPerInstance(),
                            instanceCount,
                            slice.baseElement()
                    );
                } else {
                    backend.drawArraysInstanced(
                            desc.primitiveMode(),
                            0,
                            desc.verticesPerInstance(),
                            instanceCount
                    );
                }
                statDraws++;
                statBatches++;
                statStateChanges++;
            }

            @Override
            public void drawIndexed(final RenderPipeline pipeline,
                                    final RingSlice slice,
                                    final int elementBufferId,
                                    final int indexCount,
                                    final int indexType,
                                    final long indicesOffset,
                                    final int vertexOffsetInSlice,
                                    final boolean useBaseVertex,
                                    final BlendMode blend,
                                    final StencilMode stencil,
                                    final AlphaTestMode alphaTest,
                                    final int[] textures,
                                    final int textureCount) {
                ensureOpen();
                Objects.requireNonNull(pipeline, "pipeline");
                Objects.requireNonNull(slice, "slice");
                validateTextureCount(textures, textureCount);
                if (vertexOffsetInSlice < 0) {
                    throw new IllegalArgumentException("vertexOffsetInSlice 不能为负数: " + vertexOffsetInSlice);
                }
                if (indexCount <= 0) {
                    return;
                }
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final int stride = desc.vertexLayout().strideBytes();
                final boolean effectiveBaseVertex = useBaseVertex
                        && capabilities().drawElementsBaseVertex()
                        && isElementAlignedSlice(slice, stride);
                final long vaoBaseOffset = effectiveBaseVertex
                        ? 0L
                        : slice.byteOffset() + (long) vertexOffsetInSlice * stride;
                ReplaySessionImpl.this.preparePipeline(pipeline, slice.bufferId(), vaoBaseOffset);
                final int trackedCount = Math.min(textureCount, GlStateTracker.MAX_TRACKED_TEX_UNITS);
                stateTracker.enterModern(
                        pipeline.programId(),
                        pipeline.vaoId(),
                        blend,
                        stencil,
                        alphaTest,
                        textures,
                        trackedCount
                );
                currentProgramId = pipeline.programId();
                if (textureCount > GlStateTracker.MAX_TRACKED_TEX_UNITS) {
                    bindHighTextureSlots(textures, textureCount);
                }
                final Integer boundEbo = pipelineBoundEbos.get(pipeline);
                if (boundEbo == null || boundEbo != elementBufferId) {
                    backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elementBufferId);
                    pipelineBoundEbos.put(pipeline, elementBufferId);
                }
                if (effectiveBaseVertex) {
                    backend.drawElementsBaseVertex(
                            desc.primitiveMode(),
                            indexCount,
                            indexType,
                            indicesOffset,
                            slice.baseElement() + vertexOffsetInSlice
                    );
                } else {
                    backend.drawElements(desc.primitiveMode(), indexCount, indexType, indicesOffset);
                }
                statDraws++;
                statBatches++;
                statStateChanges++;
            }

            @Override
            public void readPixels(final int x, final int y, final int width, final int height,
                                   final int format, final int type, final ByteBuffer dst) {
                ensureOpen();
                flushOpenBatch();
                final int prevReadFbo;
                if (stateTracker.isLegacyReadFramebufferKnown()) {
                    prevReadFbo = stateTracker.legacyReadFramebuffer();
                } else {
                    prevReadFbo = backend.getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
                    stateTracker.onLegacyBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
                }
                final int targetFbo = target.framebufferId();
                final boolean switchedReadFbo = targetFbo != prevReadFbo;
                if (switchedReadFbo) {
                    backend.bindFramebuffer(GL30.GL_READ_FRAMEBUFFER, targetFbo);
                }
                try {
                    backend.readPixels(x, y, width, height, format, type, dst);
                } finally {
                    if (switchedReadFbo) {
                        backend.bindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
                    }
                }
            }

            @Override
            public void close() {
                if (!open) {
                    return;
                }
                try {
                    try {
                        flushOpenBatch();
                    } finally {
                        restorePassStates();
                    }
                } finally {
                    open = false;
                    currentProgramId = -1;
                    if (activeRenderPass == this) {
                        activeRenderPass = null;
                    }
                }
            }

            private void restorePassStates() {
                if (ssboSaved) {
                    for (int i = 0; i < touchedSsboSlotCount; i++) {
                        backend.bindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, touchedSsboSlots[i], 0);
                    }
                    backend.bindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, prevGenericSsbo);
                }
                if (maxTouchedHighSlot > GlStateTracker.MAX_TRACKED_TEX_UNITS) {
                    for (int slot = GlStateTracker.MAX_TRACKED_TEX_UNITS; slot < maxTouchedHighSlot; slot++) {
                        stateTracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0 + slot);
                        backend.bindTexture2d(0);
                    }
                }
                if (stencilStateSaved) {
                    if (prevStencilWriteMask == prevStencilBackWriteMask) {
                        backend.stencilMask(prevStencilWriteMask);
                    } else {
                        backend.stencilMaskSeparate(GL11.GL_FRONT, prevStencilWriteMask);
                        backend.stencilMaskSeparate(GL11.GL_BACK, prevStencilBackWriteMask);
                    }
                    if (prevStencilFunc == prevStencilBackFunc
                            && prevStencilRef == prevStencilBackRef
                            && prevStencilValueMask == prevStencilBackValueMask) {
                        backend.stencilFunc(prevStencilFunc, prevStencilRef, prevStencilValueMask);
                    } else {
                        backend.stencilFuncSeparate(GL11.GL_FRONT, prevStencilFunc, prevStencilRef, prevStencilValueMask);
                        backend.stencilFuncSeparate(GL11.GL_BACK, prevStencilBackFunc, prevStencilBackRef, prevStencilBackValueMask);
                    }
                    if (prevStencilFail == prevStencilBackFail
                            && prevStencilDepthFail == prevStencilBackDepthFail
                            && prevStencilPass == prevStencilBackPass) {
                        backend.stencilOp(prevStencilFail, prevStencilDepthFail, prevStencilPass);
                    } else {
                        backend.stencilOpSeparate(GL11.GL_FRONT, prevStencilFail, prevStencilDepthFail, prevStencilPass);
                        backend.stencilOpSeparate(GL11.GL_BACK, prevStencilBackFail, prevStencilBackDepthFail, prevStencilBackPass);
                    }
                    backend.clearStencil(prevClearStencil);
                }
                if (colorMaskModified) {
                    if (target.isDefaultBackbuffer()) {
                        backend.colorMask(false, false, false, false);
                    } else {
                        final int count = target.colorAttachmentCount();
                        for (int i = 0; i < count; i++) {
                            backend.colorMaski(i, false, false, false, false);
                        }
                    }
                    stateTracker.onModernColorMaskChanged(false, false, false, false);
                }
                if (fboChanged) {
                    backend.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
                }
                if (viewportModified) {
                    backend.viewport(prevViewport[0], prevViewport[1], prevViewport[2], prevViewport[3]);
                }
                if (scissorModified) {
                    if (scissorBoxSaved) {
                        backend.scissor(prevScissorBox[0], prevScissorBox[1], prevScissorBox[2], prevScissorBox[3]);
                    }
                    if (prevScissorEnabled) {
                        backend.enable(GL11.GL_SCISSOR_TEST);
                    } else {
                        backend.disable(GL11.GL_SCISSOR_TEST);
                    }
                }
                if (depthDisabled) {
                    backend.enable(GL11.GL_DEPTH_TEST);
                }
                if (cullDisabled) {
                    backend.enable(GL11.GL_CULL_FACE);
                }
                if (clearColorModified) {
                    backend.clearColor(prevClearColor[0], prevClearColor[1], prevClearColor[2], prevClearColor[3]);
                }
                stateTracker.ensureLegacy();
            }

            private void bindHighTextureSlots(final int[] textures, final int textureCount) {
                if (textureCount > maxTouchedHighSlot) {
                    maxTouchedHighSlot = textureCount;
                }
                for (int slot = GlStateTracker.MAX_TRACKED_TEX_UNITS; slot < textureCount; slot++) {
                    final int highIdx = slot - GlStateTracker.MAX_TRACKED_TEX_UNITS;
                    final int texId = textures[slot];
                    if (boundHighSlots[highIdx] != texId) {
                        stateTracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0 + slot);
                        backend.bindTexture2d(texId);
                        boundHighSlots[highIdx] = texId;
                    }
                }
            }

            private void validateTextureCount(final int[] textures, final int textureCount) {
                if (textureCount < 0 || textureCount > RenderPipelineDescriptor.MAX_PIPELINE_TEXTURE_SLOTS) {
                    throw new IllegalArgumentException(
                            "textureCount 超出范围 [0, " + RenderPipelineDescriptor.MAX_PIPELINE_TEXTURE_SLOTS + "]: " + textureCount
                    );
                }
                if (textureCount > 0) {
                    Objects.requireNonNull(textures, "textures");
                    if (textures.length < textureCount) {
                        throw new IllegalArgumentException("textures 长度不足: " + textures.length + " < " + textureCount);
                    }
                }
            }

            private void ensureOpen() {
                if (!open) {
                    throw new IllegalStateException("RenderPassScope 已关闭，禁止继续执行绘制或状态操作");
                }
            }
        }
    }
}

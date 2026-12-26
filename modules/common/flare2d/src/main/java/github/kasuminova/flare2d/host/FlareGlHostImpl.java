package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.command.CommandSink;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;

final class FlareGlHostImpl implements FlareGlHost {
    static final int DEFAULT_RING_BUFFER_BYTES = 4 * 1024 * 1024;
    static final int DEFAULT_RING_SEGMENTS = 4;
    static final int DEFAULT_MAX_BATCH_INSTANCES = 16384;

    private static final int INITIAL_SLICE_CAPACITY = 64;

    private final GlBackend backend;
    private final GlStateTracker stateTracker;
    private final StreamingRingBuffer ringBuffer;
    private final List<RenderPipeline> registeredPipelines = new ArrayList<>();
    private final IdentityHashMap<RenderPipeline, Integer> pipelineBoundEbos = new IdentityHashMap<>();
    private final int maxBatchInstances;
    private final FlareDevice publicView;
    private final ReplaySessionImpl replaySession;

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
        this.ringBuffer = StreamingRingBuffer.create(backend, this::capabilities, ringBufferBytes, ringSegments);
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
        if (replaySession.activePipeline == pipeline) {
            replaySession.clearActiveBatch();
        }
        pipeline.close();
    }

    @Override
    public CommandEncoder createEncoder() {
        return CommandEncoder.create();
    }

    @Override
    public void execute(final CommandSegment segment) {
        if (segment == null || segment.isEmpty()) {
            return;
        }
        try {
            replaySession.executeSegment(segment);
            replaySession.flushOpenBatch();
        } finally {
            replaySession.clearActiveBatch();
            stateTracker.ensureLegacy();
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
        try {
            for (int i = 0; i < count; i++) {
                final CommandSegment segment = segments[i];
                if (segment != null && !segment.isEmpty()) {
                    replaySession.executeSegment(segment);
                }
            }
            replaySession.flushOpenBatch();
        } finally {
            replaySession.clearActiveBatch();
            stateTracker.ensureLegacy();
        }
    }

    @Override
    public void executeAll(final List<CommandSegment> segments) {
        if (segments == null || segments.isEmpty()) {
            return;
        }
        try {
            replaySession.executeSegments(segments);
            replaySession.flushOpenBatch();
        } finally {
            replaySession.clearActiveBatch();
            stateTracker.ensureLegacy();
        }
    }

    @Override
    public int contextEpoch() {
        return contextEpoch;
    }

    @Override
    public void onContextRecreated() {
        replaySession.clearActiveBatch();
        pipelineBoundEbos.clear();
        contextEpoch++;
        capabilities = GlCapabilitiesProfile.UNKNOWN;
        capabilitiesProbed = false;
        stateTracker.onContextRecreated();
        ringBuffer.onContextRecreated();
        for (int i = 0; i < registeredPipelines.size(); i++) {
            registeredPipelines.get(i).onContextRecreated();
        }
    }

    @Override
    public void close() {
        replaySession.clearActiveBatch();
        pipelineBoundEbos.clear();
        for (int i = 0; i < registeredPipelines.size(); i++) {
            registeredPipelines.get(i).close();
        }
        registeredPipelines.clear();
        ringBuffer.close();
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
        public CommandEncoder createEncoder() {
            return FlareGlHostImpl.this.createEncoder();
        }

        @Override
        public int contextEpoch() {
            return FlareGlHostImpl.this.contextEpoch();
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

        private final CommandSink sink = new CommandSink() {
            @Override
            public void onDrawInstanced(final RenderPipeline pipeline,
                                        final BlendMode blendOverride,
                                        final int textureId,
                                        final ByteBuffer dataPage,
                                        final int offset,
                                        final int byteLength,
                                        final int instanceCount) {
                acceptDraw(pipeline, blendOverride, textureId, dataPage, offset, byteLength, instanceCount);
            }

            @Override
            public void onLegacy(final Runnable legacyAction) {
                flushOpenBatch();
                stateTracker.ensureLegacy();
                legacyAction.run();
            }
        };

        private final StreamingRingBuffer.BufferWriter pendingBatchWriter = this::writePendingSlicesToGpu;

        @Override
        public void executeSegment(final CommandSegment segment) {
            if (segment == null || segment.isEmpty()) {
                return;
            }
            segment.replay(sink);
        }

        @Override
        public void executeSegments(final List<CommandSegment> segments) {
            if (segments == null || segments.isEmpty()) {
                return;
            }
            for (int i = 0; i < segments.size(); i++) {
                final CommandSegment segment = segments.get(i);
                if (segment != null && !segment.isEmpty()) {
                    segment.replay(sink);
                }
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
            try {
                final GlCapabilitiesProfile caps = capabilities();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final int stride = desc.vertexLayout().strideBytes();

                stateTracker.captureLegacyArrayBufferIfUnknown();
                final RingSlice slice = ringBuffer.write(bytesToUpload, stride, pendingBatchWriter);
                if (ringBuffer.lastUploadBoundArrayBuffer()) {
                    stateTracker.onModernArrayBufferBound(slice.bufferId());
                }

                final boolean useBaseInstance = caps.baseInstance() && slice.persistent();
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
            } finally {
                clearActiveBatch();
            }
        }

        @Override
        public void preparePipeline(final RenderPipeline pipeline,
                                    final int vertexBufferId,
                                    final long baseByteOffset) {
            Objects.requireNonNull(pipeline, "pipeline");
            final boolean willCompile = !pipeline.isReady() || pipeline.preparedContextEpoch() != contextEpoch;
            if (willCompile) {
                stateTracker.captureLegacyProgramIfUnknown();
            }
            stateTracker.captureLegacyVaoIfUnknown();
            stateTracker.captureLegacyArrayBufferIfUnknown();
            final boolean touchedGl;
            try {
                touchedGl = pipeline.prepare(vertexBufferId, baseByteOffset, contextEpoch);
            } catch (RuntimeException | Error e) {
                stateTracker.invalidateModernBindings();
                throw e;
            }
            if (willCompile) {
                stateTracker.onModernProgramBound(pipeline.programId());
                pipelineBoundEbos.remove(pipeline);
            }
            if (touchedGl) {
                stateTracker.onModernVaoBound(pipeline.vaoId());
                stateTracker.onModernArrayBufferBound(vertexBufferId);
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
                    useBaseInstance && slice.persistent()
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
                    && (slice.persistent() || slice.byteOffset() == 0);
            final long vaoBaseOffset = effectiveBaseVertex
                    ? 0L
                    : slice.byteOffset() + (long) vertexOffsetInSlice * stride;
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
        }

        @Override
        public void ensureLegacy() {
            flushOpenBatch();
            stateTracker.ensureLegacy();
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
            if (activePipeline != pipeline || activeBlend == null || !activeBlend.equals(effectiveBlend)) {
                return -2;
            }
            if (batchedInstances + incomingInstances > effectiveMaxInstances) {
                return -2;
            }
            if (maxSlots == 0) {
                return -1;
            }
            if (!multiTexture) {
                return (activeTextureCount == 1 && activeTextures[0] == textureId) ? 0 : -2;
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

        private void clearActiveBatch() {
            if (pendingSliceCount > 0) {
                Arrays.fill(pendingPages, 0, pendingSliceCount, null);
                pendingSliceCount = 0;
            }
            activePipeline = null;
            activeBlend = null;
            activeTextureCount = 0;
            pendingTotalBytes = 0;
            batchedInstances = 0;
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
    }
}

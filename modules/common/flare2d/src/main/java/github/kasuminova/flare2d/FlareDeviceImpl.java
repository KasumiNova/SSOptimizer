package github.kasuminova.flare2d;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandList;
import github.kasuminova.flare2d.command.CommandSink;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;

import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

final class FlareDeviceImpl implements FlareDevice {
    static final int DEFAULT_RING_BUFFER_BYTES = 4 * 1024 * 1024;
    static final int DEFAULT_RING_SEGMENTS = 4;
    static final int DEFAULT_MAX_BATCH_INSTANCES = 16384;

    private static final int INITIAL_STAGING_BYTES = 64 * 1024;
    private static final boolean NATIVE_LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;

    private final GlBackend backend;
    private final GlStateTracker stateTracker;
    private final StreamingRingBuffer ringBuffer;
    private final List<RenderPipeline> registeredPipelines = new ArrayList<>();
    private final int maxBatchInstances;

    private GlCapabilitiesProfile capabilities = GlCapabilitiesProfile.UNKNOWN;
    private boolean capabilitiesProbed;
    private int contextEpoch = 1;

    private RenderPipeline activePipeline;
    private BlendMode activeBlend;
    private final int[] activeTextures = new int[GlStateTracker.MAX_TRACKED_TEX_UNITS];
    private int activeTextureCount;
    private byte[] stagingBuffer = new byte[INITIAL_STAGING_BYTES];
    private int stagingBytes;
    private int batchedInstances;

    private final CommandSink replaySink = new BatchingCommandSink();

    FlareDeviceImpl(final GlBackend backend,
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
        if (activePipeline == pipeline) {
            clearActiveBatch();
        }
        pipeline.close();
    }

    @Override
    public CommandList createCommandList() {
        return CommandList.create();
    }

    @Override
    public void execute(final CommandList list) {
        if (list == null || list.isEmpty()) {
            return;
        }
        try {
            list.replay(replaySink);
            flushBatch();
        } finally {
            clearActiveBatch();
            stateTracker.ensureLegacy();
        }
    }

    @Override
    public void executeAll(final CommandList[] lists, final int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count 不能为负数: " + count);
        }
        if (count == 0) {
            return;
        }
        Objects.requireNonNull(lists, "lists");
        if (count > lists.length) {
            throw new IllegalArgumentException("count 超出数组长度: " + count + " > " + lists.length);
        }
        try {
            for (int i = 0; i < count; i++) {
                final CommandList list = lists[i];
                if (list != null && !list.isEmpty()) {
                    list.replay(replaySink);
                }
            }
            flushBatch();
        } finally {
            clearActiveBatch();
            stateTracker.ensureLegacy();
        }
    }

    @Override
    public void executeAll(final List<CommandList> lists) {
        if (lists == null || lists.isEmpty()) {
            return;
        }
        try {
            for (int i = 0; i < lists.size(); i++) {
                final CommandList list = lists.get(i);
                if (list != null && !list.isEmpty()) {
                    list.replay(replaySink);
                }
            }
            flushBatch();
        } finally {
            clearActiveBatch();
            stateTracker.ensureLegacy();
        }
    }

    @Override
    public int contextEpoch() {
        return contextEpoch;
    }

    @Override
    public void onContextRecreated() {
        clearActiveBatch();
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
        clearActiveBatch();
        for (int i = 0; i < registeredPipelines.size(); i++) {
            registeredPipelines.get(i).close();
        }
        registeredPipelines.clear();
        ringBuffer.close();
    }

    private void acceptDraw(final RenderPipeline pipeline,
                            final BlendMode blendOverride,
                            final int textureId,
                            final byte[] instanceData,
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
                flushBatch();
                resolvedSlot = startNewBatch(pipeline, effectiveBlend, textureId, maxSlots);
            }

            ensureStagingCapacity(stagingBytes + chunkBytes);
            System.arraycopy(instanceData, currentOffset, stagingBuffer, stagingBytes, chunkBytes);
            if (multiTexture) {
                final int texSlotOffset = desc.texSlotAttributeByteOffset();
                for (int i = 0; i < chunkInstances; i++) {
                    writeNativeFloat(stagingBuffer, stagingBytes + i * stride + texSlotOffset, (float) resolvedSlot);
                }
            }
            stagingBytes += chunkBytes;
            batchedInstances += chunkInstances;

            currentOffset += chunkBytes;
            remainingInstances -= chunkInstances;
        }
    }

    /**
     * 尝试并入当前活跃合批窗口。返回分配的纹理槽位索引（无纹理管线返回 -1），无法并入时返回 -2。
     */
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
        stagingBytes = 0;
        batchedInstances = 0;
        if (maxSlots > 0) {
            activeTextures[0] = textureId;
            activeTextureCount = 1;
            return 0;
        }
        activeTextureCount = 0;
        return -1;
    }

    private void flushBatch() {
        if (batchedInstances <= 0 || activePipeline == null) {
            return;
        }
        final RenderPipeline pipeline = activePipeline;
        final BlendMode blend = activeBlend;
        final int instanceCount = batchedInstances;
        final int bytesToUpload = stagingBytes;
        final int texCount = activeTextureCount;
        try {
            final GlCapabilitiesProfile caps = capabilities();
            final RenderPipelineDescriptor desc = pipeline.descriptor();
            final int stride = desc.vertexLayout().strideBytes();

            final RingSlice slice = ringBuffer.upload(stagingBuffer, 0, bytesToUpload, stride);
            if (ringBuffer.lastUploadBoundArrayBuffer()) {
                stateTracker.onModernArrayBufferBound(slice.bufferId());
            }

            final boolean useBaseInstance = caps.baseInstance();
            final long vaoBaseOffset = useBaseInstance ? 0L : slice.byteOffset();
            final boolean willCompile = !pipeline.isReady() || pipeline.preparedContextEpoch() != contextEpoch;
            final boolean pipelineTouchedGl;
            try {
                pipelineTouchedGl = pipeline.prepare(slice.bufferId(), vaoBaseOffset, contextEpoch);
            } catch (RuntimeException | Error e) {
                // 编译或 VAO 配置中途失败时使现代绑定缓存失效，交由外层 finally 的 ensureLegacy 强制还原兼容域状态。
                stateTracker.invalidateModernBindings();
                throw e;
            }
            if (willCompile) {
                stateTracker.onModernProgramBound(pipeline.programId());
            }
            if (pipelineTouchedGl) {
                stateTracker.onModernVaoBound(pipeline.vaoId());
                stateTracker.onModernArrayBufferBound(slice.bufferId());
            }

            stateTracker.enterModern(
                    pipeline.programId(),
                    pipeline.vaoId(),
                    blend,
                    desc.stencilMode(),
                    desc.alphaTestMode(),
                    activeTextures,
                    texCount
            );

            if (useBaseInstance) {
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
        } finally {
            clearActiveBatch();
        }
    }

    private void clearActiveBatch() {
        activePipeline = null;
        activeBlend = null;
        activeTextureCount = 0;
        stagingBytes = 0;
        batchedInstances = 0;
    }

    private void ensureStagingCapacity(final int required) {
        if (required <= stagingBuffer.length) {
            return;
        }
        int newCap = stagingBuffer.length;
        while (newCap < required) {
            final int next = newCap << 1;
            newCap = next > newCap ? next : required;
        }
        stagingBuffer = Arrays.copyOf(stagingBuffer, newCap);
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            final int t = a % b;
            a = b;
            b = t;
        }
        return a;
    }

    private static void writeNativeFloat(final byte[] dst, final int offset, final float value) {
        final int bits = Float.floatToRawIntBits(value);
        if (NATIVE_LITTLE_ENDIAN) {
            dst[offset] = (byte) bits;
            dst[offset + 1] = (byte) (bits >>> 8);
            dst[offset + 2] = (byte) (bits >>> 16);
            dst[offset + 3] = (byte) (bits >>> 24);
        } else {
            dst[offset] = (byte) (bits >>> 24);
            dst[offset + 1] = (byte) (bits >>> 16);
            dst[offset + 2] = (byte) (bits >>> 8);
            dst[offset + 3] = (byte) bits;
        }
    }

    private final class BatchingCommandSink implements CommandSink {
        @Override
        public void onDrawInstanced(final RenderPipeline pipeline,
                                    final BlendMode blendOverride,
                                    final int textureId,
                                    final byte[] instanceData,
                                    final int offset,
                                    final int byteLength,
                                    final int instanceCount) {
            acceptDraw(pipeline, blendOverride, textureId, instanceData, offset, byteLength, instanceCount);
        }

        @Override
        public void onLegacy(final Runnable legacyAction) {
            flushBatch();
            stateTracker.ensureLegacy();
            legacyAction.run();
        }
    }
}

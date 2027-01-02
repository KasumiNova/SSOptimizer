package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.command.CommandSink;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.RingSliceCursor;
import github.kasuminova.flare2d.memory.RingSliceView;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pass.LoadOp;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pass.RenderPassScope;
import github.kasuminova.flare2d.pass.RenderTarget;
import github.kasuminova.flare2d.pass.RenderTargetDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderProgramCache;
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
import github.kasuminova.ssoptimizer.util.buffer.LittleEndianBytes;
import org.jspecify.annotations.Nullable;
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

    static final int DEFAULT_RING_BUFFER_BYTES   = 24 * 1024 * 1024;
    static final int DEFAULT_RING_SEGMENTS       = 4;
    static final int DEFAULT_MAX_BATCH_INSTANCES = 16384;
    static final int MAX_SHARED_SHORT_QUADS      = 16383;
    static final int BLEND_MODE_CODE_ALPHA       = 0;
    static final int BLEND_MODE_CODE_ADDITIVE    = 16;
    static final int BLEND_MODE_CODE_PASSTHROUGH = 32;
    static final int SLOT_PRESERVE_EXISTING_FLAG = 1 << 30;

    private static final System.Logger LOGGER           = System.getLogger(FlareGlHostImpl.class.getName());
    private static final boolean       IS_LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;

    private static final int INITIAL_SLICE_CAPACITY   = 64;
    private static final int INITIAL_DEFERRED_DRAWS   = 32;
    private static final int INITIAL_DEFERRED_TEX     = 64;
    private static final int MAX_DEFERRED_DRAWS       = 256;
    private static final int MAX_DEFERRED_CHUNK_BYTES = 512 * 1024;
    private static final int MAX_DEFERRED_ALIGNMENT   = 4096;

    private final GlBackend           backend;
    private final GlStateTracker      stateTracker;
    private final StreamingRingBuffer ringBuffer;

    private final List<RenderPipeline> registeredPipelines = new CopyOnWriteArrayList<>();
    private final List<RenderTarget>   registeredTargets   = new CopyOnWriteArrayList<>();
    private final ShaderProgramCache   programCache        = new ShaderProgramCache();

    private final IdentityHashMap<RenderPipeline, Integer> pipelineBoundEbos = new IdentityHashMap<>();

    private final int maxBatchInstances;

    private final FlareDevice       publicView;
    private final ReplaySessionImpl replaySession;
    private final Tier2ReplayHelper tier2Helper;

    private int sharedQuadEboId;
    private int sharedQuadEboCapacityQuads;

    private volatile boolean persistentBufferMappingDisabled;
    private volatile boolean legacyFallbackEnabled;

    private GlCapabilitiesProfile capabilities = GlCapabilitiesProfile.UNKNOWN;

    private boolean capabilitiesProbed;
    private int     contextEpoch = 1;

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

    private boolean isNonPersistentStreaming() {
        return !ringCapabilities().bufferStorage()
                || (ringBuffer.bufferId() != 0 && !ringBuffer.isPersistent());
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
        final RenderPipeline pipeline = RenderPipeline.create(backend, descriptor, programCache);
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
        if (replaySession.referencesPipeline(pipeline)) {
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

    private void finishStandaloneExecution(final @Nullable Throwable primaryFailure) {
        try {
            replaySession.closeActiveRenderPassIfAny();
        } catch (Throwable closeFailure) {
            if (primaryFailure != null) {
                attachCleanupFailure("[Flare2D] 关闭活动 RenderPass 时出错", primaryFailure, closeFailure);
            } else {
                replaySession.clearActiveBatch(closeFailure);
                replaySession.clearDeferredLegacyExits();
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
            if (primaryFailure == null && releaseFailure == null) {
                replaySession.runDeferredLegacyExits();
            } else {
                replaySession.clearDeferredLegacyExits();
            }
        } catch (Throwable restoreFailure) {
            replaySession.clearDeferredLegacyExits();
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
        replaySession.onContextRecreated();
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
        programCache.onContextRecreated();
        for (int i = 0; i < registeredTargets.size(); i++) {
            registeredTargets.get(i).onContextRecreated();
        }
    }

    @Override
    public void close() {
        replaySession.closeActiveRenderPassIfAny();
        replaySession.clearActiveBatch();
        replaySession.clearDeferredLegacyExits();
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

    private static boolean isElementAlignedSlice(final RingSliceView slice, final int stride) {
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

    static int alignUp(final int cursor, final int alignment) {
        if (cursor <= 0 || alignment <= 1) {
            return Math.max(0, cursor);
        }
        final int remainder = cursor % alignment;
        if (remainder == 0) {
            return cursor;
        }
        final long aligned = (long) cursor + (alignment - remainder);
        return aligned > Integer.MAX_VALUE ? -1 : (int) aligned;
    }

    static int lcmBounded(final int a, final int b, final int limit) {
        if (a <= 0 || b <= 0) {
            return Math.max(1, Math.max(a, b));
        }
        if (a % b == 0) {
            return a <= limit ? a : -1;
        }
        if (b % a == 0) {
            return b <= limit ? b : -1;
        }
        final int g = gcd(a, b);
        final long lcm = (long) (a / g) * b;
        return lcm > limit ? -1 : (int) lcm;
    }

    static boolean isBatchableArraysPrimitiveMode(final int glMode) {
        return glMode == GL11.GL_TRIANGLES
                || glMode == GL11.GL_LINES
                || glMode == GL11.GL_POINTS;
    }

    static int primitiveModeVertexGroupSize(final int glMode) {
        return switch (glMode) {
            case GL11.GL_TRIANGLES -> 3;
            case GL11.GL_LINES -> 2;
            default -> 1;
        };
    }

    static BlendMode resolvePremultBatchBlend(final BlendMode rawBlend) {
        if (rawBlend.equals(BlendMode.ALPHA) || rawBlend.equals(BlendMode.ADDITIVE)) {
            return BlendMode.PREMULTIPLIED_ALPHA;
        }
        return rawBlend;
    }

    static int resolvePremultBlendModeCode(final BlendMode rawBlend) {
        if (rawBlend.equals(BlendMode.ALPHA)) {
            return BLEND_MODE_CODE_ALPHA;
        }
        if (rawBlend.equals(BlendMode.ADDITIVE)) {
            return BLEND_MODE_CODE_ADDITIVE;
        }
        return BLEND_MODE_CODE_PASSTHROUGH;
    }

    static int encodeSlotWithBlend(final int baseSlot,
                                   final int blendModeCode,
                                   final boolean preserveExistingSlot) {
        if (preserveExistingSlot) {
            return blendModeCode == 0 ? -1 : (SLOT_PRESERVE_EXISTING_FLAG | blendModeCode);
        }
        if (baseSlot < 0) {
            return -1;
        }
        return baseSlot + blendModeCode;
    }

    static int computeMaxDynamicStencilRef(final int stencilBits) {
        if (stencilBits <= 0) {
            return 255;
        }
        final int clamped = Math.min(8, stencilBits);
        return (1 << clamped) - 1;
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

    private enum BatchKind {
        NONE,
        INSTANCED,
        QUADS,
        ARRAYS
    }

    private enum DeferredKind {
        QUADS_SHARED_EBO,
        INDEXED,
        ARRAYS
    }

    private final class ReplaySessionImpl implements ReplaySession {

        private BatchKind activeBatchKind = BatchKind.NONE;

        private @Nullable RenderPipeline activePipeline;
        private @Nullable BlendMode      activeBlend;

        private int         activeStencilRef = -1;
        private boolean     activeBatchAutoMultiTex;
        private final int[] activeTextures   = new int[GlStateTracker.MAX_TRACKED_TEX_UNITS];
        private int         activeTextureCount;

        private int  currentDynamicStencilRef;
        private long observedStencilTouchedEpoch = -1L;
        private int  cachedMaxDynamicStencilRef;

        private @Nullable ByteBuffer[] pendingPages = new @Nullable ByteBuffer[INITIAL_SLICE_CAPACITY];

        private int[] pendingOffsets        = new int[INITIAL_SLICE_CAPACITY];
        private int[] pendingByteLengths    = new int[INITIAL_SLICE_CAPACITY];
        private int[] pendingInstanceCounts = new int[INITIAL_SLICE_CAPACITY];
        private int[] pendingSlots          = new int[INITIAL_SLICE_CAPACITY];
        private int   pendingSliceCount;
        private int   pendingTotalBytes;
        private int   batchedInstances;

        private @Nullable DeferredKind[]   deferredKinds     = new @Nullable DeferredKind[INITIAL_DEFERRED_DRAWS];
        private @Nullable RenderPipeline[] deferredPipelines = new @Nullable RenderPipeline[INITIAL_DEFERRED_DRAWS];
        private @Nullable BlendMode[]      deferredBlends    = new @Nullable BlendMode[INITIAL_DEFERRED_DRAWS];

        private int[]  deferredStencilRefs  = new int[INITIAL_DEFERRED_DRAWS];
        private int[]  deferredTexStart     = new int[INITIAL_DEFERRED_DRAWS];
        private int[]  deferredTexCount     = new int[INITIAL_DEFERRED_DRAWS];
        private int[]  deferredEbos         = new int[INITIAL_DEFERRED_DRAWS];
        private int[]  deferredCounts       = new int[INITIAL_DEFERRED_DRAWS];
        private int[]  deferredIndexTypes   = new int[INITIAL_DEFERRED_DRAWS];
        private long[] deferredIndexOffsets = new long[INITIAL_DEFERRED_DRAWS];
        private int[]  deferredSliceStart   = new int[INITIAL_DEFERRED_DRAWS];
        private int[]  deferredSliceCount   = new int[INITIAL_DEFERRED_DRAWS];
        private int[]  deferredDstOffset    = new int[INITIAL_DEFERRED_DRAWS];
        private int[]  deferredByteLengths  = new int[INITIAL_DEFERRED_DRAWS];
        private int[]  deferredStrides      = new int[INITIAL_DEFERRED_DRAWS];
        private int    deferredDrawCount;

        private @Nullable ByteBuffer[] deferredSlicePages = new @Nullable ByteBuffer[INITIAL_SLICE_CAPACITY];

        private int[] deferredSliceOffsets = new int[INITIAL_SLICE_CAPACITY];
        private int[] deferredSliceLengths = new int[INITIAL_SLICE_CAPACITY];
        private int[] deferredSliceSlots   = new int[INITIAL_SLICE_CAPACITY];
        private int   deferredTotalSliceCount;

        private int[]       deferredTexIds     = new int[INITIAL_DEFERRED_TEX];
        private int         deferredTexLength;
        private int         deferredTotalBytes;
        private int         deferredAlignment  = 1;
        private final int[] deferredTexScratch = new int[GlStateTracker.MAX_TRACKED_TEX_UNITS];
        private byte[]      uploadStagingBytes = new byte[64 * 1024];
        private int         cachedAlignSegBytes;
        private int         cachedAlignStride;
        private int         cachedAlignWaste;
        private boolean     flushingDeferred;

        private final List<CommandSegment>      retainedSegments   = new ArrayList<>();
        private final ArrayList<CommandSegment> activeSegmentStack = new ArrayList<>();

        private boolean[] activeSegmentRetained = new boolean[8];

        private @Nullable RenderPassScopeImpl activeRenderPass;

        private @Nullable Object[]   deferredLegacyExitKeys    = new @Nullable Object[4];
        private @Nullable Runnable[] deferredLegacyExitActions = new @Nullable Runnable[4];

        private int deferredLegacyExitCount;

        private final int[]  singleTextureScratch = new int[1];
        private final long[] ringStatsScratch     = new long[4];

        private int     statDraws;
        private int     statBatches;
        private int     statBreakPipeline;
        private int     statBreakState;
        private int     statBreakTexture;
        private int     statBreakCapacity;
        private int     statBreakLegacy;
        private int     statStateChanges;
        private boolean detailedDiagnosticsEnabled;

        private final FlareReplayDiagnostics diagnostics = new FlareReplayDiagnostics();

        private final RingSliceCursor batchSliceCursor         = new RingSliceCursor();
        private final RingSliceCursor deferredChunkSliceCursor = new RingSliceCursor();
        private final RingSliceCursor deferredEntrySliceCursor = new RingSliceCursor();
        private final RingSliceCursor singleSliceCursor        = new RingSliceCursor();

        private @Nullable ByteBuffer singleSlicePage;

        private int singleSliceOffset;
        private int singleSliceLength;
        private int singleSliceStride;
        private int singleSliceTexSlotOffset;
        private int singleSliceTexSlot;

        private final StreamingRingBuffer.BufferWriter singleSliceWriter = this::writeSingleSliceToGpu;

        private boolean hasPendingDraws() {
            return activeBatchKind != BatchKind.NONE || deferredDrawCount > 0;
        }

        private @Nullable RenderPipeline currentPendingPipeline() {
            if (activePipeline != null) {
                return activePipeline;
            }
            return deferredDrawCount > 0 ? deferredPipelines[deferredDrawCount - 1] : null;
        }

        private void recordPipelineBreakIfSwitched(final RenderPipeline next) {
            if (!detailedDiagnosticsEnabled || next == null) {
                return;
            }
            final RenderPipeline prev = currentPendingPipeline();
            if (prev != null && prev != next) {
                diagnostics.recordPipelineBreak(prev, next);
            }
        }

        private boolean referencesPipeline(final RenderPipeline pipeline) {
            if (activePipeline == pipeline) {
                return true;
            }
            for (int i = 0; i < deferredDrawCount; i++) {
                if (deferredPipelines[i] == pipeline) {
                    return true;
                }
            }
            return false;
        }

        private final CommandSink sink = new CommandSink() {

            @Override
            public void onDrawInstanced(final RenderPipeline pipeline,
                                        final @Nullable BlendMode blendOverride,
                                        final int textureId,
                                        final ByteBuffer dataPage,
                                        final int offset,
                                        final int byteLength,
                                        final int instanceCount) {
                acceptDraw(pipeline, blendOverride, resolveSingleTexture(textureId), dataPage, offset, byteLength, instanceCount);
            }

            @Override
            public void onDrawInstancedMulti(final RenderPipeline pipeline,
                                             final @Nullable BlendMode blendOverride,
                                             final int @Nullable [] textures,
                                             final int textureCount,
                                             final ByteBuffer dataPage,
                                             final int offset,
                                             final int byteLength,
                                             final int instanceCount) {
                if (instanceCount <= 0 || byteLength <= 0) {
                    return;
                }
                recordPipelineBreakIfSwitched(pipeline);
                flushOpenBatch();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final BlendMode effectiveBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
                final int stride = desc.vertexLayout().strideBytes();

                stateTracker.captureLegacyArrayBufferIfUnknown();
                writeSingleSlice(dataPage, offset, byteLength, stride, 0, -1);
                if (ringBuffer.lastUploadBoundArrayBuffer()) {
                    stateTracker.onModernArrayBufferBound(singleSliceCursor.bufferId());
                }
                final boolean useBaseInstance = capabilities().baseInstance() && isElementAlignedSlice(singleSliceCursor, stride);
                submitInstanced(
                        pipeline,
                        singleSliceCursor,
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
                                     final @Nullable BlendMode blendOverride,
                                     final int textureId,
                                     final ByteBuffer dataPage,
                                     final int offset,
                                     final int byteLength,
                                     final int vertexCount) {
                if (vertexCount <= 0 || byteLength <= 0) {
                    return;
                }
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final int texCount = desc.textureSlotCount() > 0 ? 1 : 0;
                if (texCount > 0) {
                    singleTextureScratch[0] = resolveSingleTexture(textureId);
                }
                acceptDrawArrays(pipeline, blendOverride, texCount > 0 ? singleTextureScratch : null, texCount,
                        dataPage, offset, byteLength, vertexCount, texCount == 1);
            }

            @Override
            public void onDrawArraysMulti(final RenderPipeline pipeline,
                                          final @Nullable BlendMode blendOverride,
                                          final int @Nullable [] textures,
                                          final int textureCount,
                                          final ByteBuffer dataPage,
                                          final int offset,
                                          final int byteLength,
                                          final int vertexCount) {
                if (vertexCount <= 0 || byteLength <= 0) {
                    return;
                }
                acceptDrawArrays(pipeline, blendOverride, textureCount > 0 ? textures : null, textureCount,
                        dataPage, offset, byteLength, vertexCount, false);
            }

            @Override
            public void onDrawQuads(final RenderPipeline pipeline,
                                    final @Nullable BlendMode blendOverride,
                                    final int textureId,
                                    final int @Nullable [] textures,
                                    final int textureCount,
                                    final ByteBuffer dataPage,
                                    final int offset,
                                    final int byteLength,
                                    final int quadCount) {
                if (quadCount <= 0 || byteLength <= 0) {
                    return;
                }
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final int[] boundTextures;
                final int boundTexCount;
                final boolean autoMultiTexture;
                if (textureCount >= 0) {
                    boundTextures = textureCount > 0 ? textures : null;
                    boundTexCount = textureCount;
                    autoMultiTexture = false;
                } else if (desc.textureSlotCount() > 0) {
                    singleTextureScratch[0] = resolveSingleTexture(textureId);
                    boundTextures = singleTextureScratch;
                    boundTexCount = 1;
                    autoMultiTexture = true;
                } else {
                    boundTextures = null;
                    boundTexCount = 0;
                    autoMultiTexture = false;
                }
                acceptQuadDraw(pipeline, blendOverride, boundTextures, boundTexCount,
                        dataPage, offset, byteLength, quadCount, autoMultiTexture);
            }

            @Override
            public void onDrawIndexed(final RenderPipeline pipeline,
                                      final @Nullable BlendMode blendOverride,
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
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final int texCount = desc.textureSlotCount() > 0 ? 1 : 0;
                if (texCount > 0) {
                    singleTextureScratch[0] = resolveSingleTexture(textureId);
                }
                acceptDrawIndexed(pipeline, blendOverride, texCount > 0 ? singleTextureScratch : null, texCount,
                        elementBufferId, indexCount, indexType, indicesOffset, dataPage, offset, byteLength);
            }

            @Override
            public void onDrawIndexedMulti(final RenderPipeline pipeline,
                                           final @Nullable BlendMode blendOverride,
                                           final int @Nullable [] textures,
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
                acceptDrawIndexed(pipeline, blendOverride, textureCount > 0 ? textures : null, textureCount,
                        elementBufferId, indexCount, indexType, indicesOffset, dataPage, offset, byteLength);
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
            public void onNextStencilRef() {
                advanceDynamicStencilRef();
            }

            @Override
            public void onLegacy(final Runnable legacyAction) {
                if (activeRenderPass != null) {
                    throw new IllegalStateException("禁止在开放的 RenderPass 内回放兼容域动作");
                }
                if (hasPendingDraws()) {
                    statBreakLegacy++;
                    if (detailedDiagnosticsEnabled) {
                        diagnostics.recordLegacyBreak(currentPendingPipeline());
                    }
                }
                flushOpenBatch();
                stateTracker.ensureLegacy();
                runDeferredLegacyExits();
                legacyAction.run();
            }

            @Override
            public void onDeferredLegacyExit(final @Nullable Object mergeKey, final Runnable exitAction) {
                if (activeRenderPass != null) {
                    throw new IllegalStateException("禁止在开放的 RenderPass 内登记延迟兼容域退出动作");
                }
                registerDeferredLegacyExit(mergeKey, exitAction);
            }

            @Override
            public void onChildSegment(final CommandSegment child) {
                executeSegment(child);
            }

        };

        private void registerDeferredLegacyExit(final @Nullable Object mergeKey, final Runnable exitAction) {
            if (mergeKey != null && deferredLegacyExitCount > 0) {
                if (deferredLegacyExitCount == 1 && deferredLegacyExitKeys[0] == mergeKey) {
                    deferredLegacyExitActions[0] = exitAction;
                    return;
                }
                for (int i = 0; i < deferredLegacyExitCount; i++) {
                    if (deferredLegacyExitKeys[i] == mergeKey) {
                        final int tail = deferredLegacyExitCount - 1;
                        if (i < tail) {
                            System.arraycopy(deferredLegacyExitKeys, i + 1, deferredLegacyExitKeys, i, tail - i);
                            System.arraycopy(deferredLegacyExitActions, i + 1, deferredLegacyExitActions, i, tail - i);
                        }
                        deferredLegacyExitKeys[tail] = mergeKey;
                        deferredLegacyExitActions[tail] = exitAction;
                        return;
                    }
                }
            }
            if (deferredLegacyExitCount == deferredLegacyExitActions.length) {
                final int nextCap = deferredLegacyExitActions.length << 1;
                deferredLegacyExitKeys = Arrays.copyOf(deferredLegacyExitKeys, nextCap);
                deferredLegacyExitActions = Arrays.copyOf(deferredLegacyExitActions, nextCap);
            }
            final int idx = deferredLegacyExitCount++;
            deferredLegacyExitKeys[idx] = mergeKey;
            deferredLegacyExitActions[idx] = exitAction;
        }

        private void runDeferredLegacyExits() {
            final int count = deferredLegacyExitCount;
            if (count == 0) {
                return;
            }
            if (count == 1) {
                final Runnable single = deferredLegacyExitActions[0];
                deferredLegacyExitKeys[0] = null;
                deferredLegacyExitActions[0] = null;
                deferredLegacyExitCount = 0;
                if (single != null) {
                    single.run();
                }
                return;
            }
            final @Nullable Runnable[] snapshot = Arrays.copyOf(deferredLegacyExitActions, count);
            Arrays.fill(deferredLegacyExitKeys, 0, count, null);
            Arrays.fill(deferredLegacyExitActions, 0, count, null);
            deferredLegacyExitCount = 0;
            for (int i = 0; i < count; i++) {
                final Runnable action = snapshot[i];
                if (action != null) {
                    action.run();
                }
            }
        }

        private void clearDeferredLegacyExits() {
            if (deferredLegacyExitCount == 0) {
                return;
            }
            Arrays.fill(deferredLegacyExitKeys, 0, deferredLegacyExitCount, null);
            Arrays.fill(deferredLegacyExitActions, 0, deferredLegacyExitCount, null);
            deferredLegacyExitCount = 0;
        }

        private int resolveSingleTexture(final int textureId) {
            if (textureId != CommandEncoder.TEXTURE_INHERIT_LEGACY) {
                return textureId;
            }
            if (deferredLegacyExitCount > 0) {
                if (hasPendingDraws()) {
                    statBreakLegacy++;
                    if (detailedDiagnosticsEnabled) {
                        diagnostics.recordLegacyBreak(currentPendingPipeline());
                    }
                }
                flushOpenBatch();
                stateTracker.ensureLegacy();
                runDeferredLegacyExits();
            }
            stateTracker.captureLegacyTexture2dIfUnknown(0);
            return stateTracker.legacyBoundTexture2d(0);
        }

        private final StreamingRingBuffer.BufferWriter pendingBatchWriter  = this::writePendingSlicesToGpu;
        private final StreamingRingBuffer.BufferWriter pendingQuadWriter   = this::writePendingRawSlicesToGpu;
        private final StreamingRingBuffer.BufferWriter deferredBatchWriter = this::writeDeferredSlicesToGpu;

        @Override
        public void executeSegment(final CommandSegment segment) {
            if (segment == null) {
                return;
            }
            if (segment.isEmpty()) {
                segment.release();
                return;
            }
            final int depth = activeSegmentStack.size();
            if (depth >= activeSegmentRetained.length) {
                activeSegmentRetained = Arrays.copyOf(activeSegmentRetained, activeSegmentRetained.length << 1);
            }
            activeSegmentStack.add(segment);
            activeSegmentRetained[depth] = false;
            Throwable primaryFailure = null;
            try {
                segment.replay(sink);
            } catch (Throwable failure) {
                primaryFailure = failure;
                throw failure;
            } finally {
                final boolean retainedForBatch = activeSegmentRetained[depth];
                activeSegmentRetained[depth] = false;
                activeSegmentStack.remove(depth);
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
            flushActiveBatchOnly();
            flushDeferredDraws();
        }

        private void flushActiveBatchOnly() {
            if (activeBatchKind == BatchKind.NONE || batchedInstances <= 0 || activePipeline == null) {
                return;
            }
            if (activeBatchKind == BatchKind.QUADS) {
                flushOpenQuadBatch();
                return;
            }
            if (activeBatchKind == BatchKind.ARRAYS) {
                flushOpenArraysBatch();
                return;
            }
            flushOpenInstancedBatch();
        }

        private void onContextRecreated() {
            invalidateDynamicStencilState();
            cachedMaxDynamicStencilRef = 0;
            clearDeferredLegacyExits();
        }

        private void invalidateDynamicStencilState() {
            currentDynamicStencilRef = 0;
            observedStencilTouchedEpoch = -1L;
        }

        private int maxDynamicStencilRef() {
            if (cachedMaxDynamicStencilRef == 0) {
                cachedMaxDynamicStencilRef = computeMaxDynamicStencilRef(backend.getInteger(GL11.GL_STENCIL_BITS));
            }
            return cachedMaxDynamicStencilRef;
        }

        private void advanceDynamicStencilRef() {
            final long epoch = stateTracker.legacyStencilTouchedEpoch();
            final int maxRef = maxDynamicStencilRef();
            if (currentDynamicStencilRef > 0
                    && currentDynamicStencilRef < maxRef
                    && observedStencilTouchedEpoch == epoch) {
                currentDynamicStencilRef++;
                return;
            }
            flushOpenBatch();
            clearDynamicStencilBuffer();
            currentDynamicStencilRef = 1;
            observedStencilTouchedEpoch = stateTracker.legacyStencilTouchedEpoch();
        }

        private void clearDynamicStencilBuffer() {
            stateTracker.prepareModernStencilClear();
            final boolean scissorWasEnabled = resolveLegacyScissorEnabled();
            final int prevClearStencil = resolveLegacyClearStencil();
            if (scissorWasEnabled) {
                backend.disable(GL11.GL_SCISSOR_TEST);
            }
            try {
                if (prevClearStencil != 0) {
                    backend.clearStencil(0);
                }
                backend.clear(GL11.GL_STENCIL_BUFFER_BIT);
            } finally {
                if (prevClearStencil != 0) {
                    backend.clearStencil(prevClearStencil);
                }
                if (scissorWasEnabled) {
                    backend.enable(GL11.GL_SCISSOR_TEST);
                }
            }
        }

        private int resolveStencilRefForDraw(final RenderPipelineDescriptor desc) {
            if (!desc.usesDynamicStencilRef()) {
                if (writesModernStencil(desc)) {
                    invalidateDynamicStencilState();
                }
                return -1;
            }
            final long epoch = stateTracker.legacyStencilTouchedEpoch();
            if (currentDynamicStencilRef <= 0 || observedStencilTouchedEpoch != epoch) {
                advanceDynamicStencilRef();
            }
            return currentDynamicStencilRef;
        }

        private static boolean writesModernStencil(final RenderPipelineDescriptor desc) {
            final StencilState state = desc.stencilState();
            if (state != null) {
                if (state.mode() != StencilMode.ENABLED) {
                    return false;
                }
                if (!state.overrideParameters()) {
                    return true;
                }
                return state.writeMask() != 0
                        && (state.stencilFail() != github.kasuminova.flare2d.state.StencilOp.KEEP
                                || state.depthFail() != github.kasuminova.flare2d.state.StencilOp.KEEP
                                || state.depthPass() != github.kasuminova.flare2d.state.StencilOp.KEEP);
            }
            return desc.stencilMode() == StencilMode.ENABLED;
        }

        private void flushOpenInstancedBatch() {
            final RenderPipeline pipeline = Objects.requireNonNull(activePipeline);
            final BlendMode blend = activeBlend;
            final int stencilRef = activeStencilRef;
            final int instanceCount = batchedInstances;
            final int bytesToUpload = pendingTotalBytes;
            final int texCount = activeTextureCount;
            Throwable primaryFailure = null;
            try {
                final GlCapabilitiesProfile caps = capabilities();
                final RenderPipelineDescriptor desc = pipeline.descriptor();
                final int stride = desc.vertexLayout().strideBytes();

                stateTracker.captureLegacyArrayBufferIfUnknown();
                ringBuffer.write(bytesToUpload, stride, pendingBatchWriter, batchSliceCursor);
                if (ringBuffer.lastUploadBoundArrayBuffer()) {
                    stateTracker.onModernArrayBufferBound(batchSliceCursor.bufferId());
                }

                final boolean useBaseInstance = caps.baseInstance() && isElementAlignedSlice(batchSliceCursor, stride);
                submitPreparedInstancedInternal(
                        pipeline,
                        batchSliceCursor,
                        blend,
                        desc.stencilState(),
                        stencilRef,
                        desc.colorMask(),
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
                final Throwable releaseFailure = resetActiveBatch(primaryFailure, deferredDrawCount == 0);
                if (primaryFailure == null && releaseFailure != null) {
                    throwRuntimeOrError(releaseFailure);
                }
            }
        }

        private void flushOpenQuadBatch() {
            final RenderPipeline pipeline = Objects.requireNonNull(activePipeline);
            final BlendMode blend = Objects.requireNonNull(activeBlend);
            final int stencilRef = activeStencilRef;
            final int quadCount = batchedInstances;
            final int bytesToUpload = pendingTotalBytes;
            final int texCount = activeTextureCount;
            final RenderPipelineDescriptor desc = pipeline.descriptor();
            final int stride = desc.vertexLayout().strideBytes();

            if (isNonPersistentStreaming()) {
                enqueueDeferredFromActiveBatch(
                        DeferredKind.QUADS_SHARED_EBO, pipeline, blend, stencilRef,
                        activeTextures, texCount, quadCount, bytesToUpload, stride);
                return;
            }

            Throwable primaryFailure = null;
            try {
                final int eboId = sharedQuadEbo(quadCount);
                final boolean useTier2 = shouldUseTier2(desc);
                stateTracker.captureLegacyArrayBufferIfUnknown();
                ringBuffer.write(bytesToUpload, stride, pendingQuadWriter, batchSliceCursor);
                final boolean vboBound = ringBuffer.lastUploadBoundArrayBuffer();
                if (vboBound) {
                    stateTracker.onModernArrayBufferBound(batchSliceCursor.bufferId());
                }
                final int[] boundTextures = texCount > 0 ? activeTextures : null;
                if (useTier2) {
                    executeTier2IndexedSlice(pipeline, desc, blend, stencilRef, boundTextures, texCount,
                            eboId, quadCount * 6, GL11.GL_UNSIGNED_SHORT, 0L, batchSliceCursor, vboBound);
                } else {
                    executeIndexedDraw(
                            pipeline,
                            batchSliceCursor,
                            eboId,
                            quadCount * 6,
                            GL11.GL_UNSIGNED_SHORT,
                            0L,
                            0,
                            capabilities().drawElementsBaseVertex(),
                            blend,
                            desc.stencilState(),
                            stencilRef,
                            desc.colorMask(),
                            desc.alphaTestMode(),
                            boundTextures,
                            texCount
                    );
                }
            } catch (Throwable failure) {
                primaryFailure = failure;
                throw failure;
            } finally {
                final Throwable releaseFailure = resetActiveBatch(primaryFailure, deferredDrawCount == 0);
                if (primaryFailure == null && releaseFailure != null) {
                    throwRuntimeOrError(releaseFailure);
                }
            }
        }

        private void flushOpenArraysBatch() {
            final RenderPipeline pipeline = Objects.requireNonNull(activePipeline);
            final BlendMode blend = Objects.requireNonNull(activeBlend);
            final int stencilRef = activeStencilRef;
            final int vertexCount = batchedInstances;
            final int bytesToUpload = pendingTotalBytes;
            final int texCount = activeTextureCount;
            final RenderPipelineDescriptor desc = pipeline.descriptor();
            final int stride = desc.vertexLayout().strideBytes();

            if (isNonPersistentStreaming()) {
                enqueueDeferredFromActiveBatch(
                        DeferredKind.ARRAYS, pipeline, blend, stencilRef,
                        activeTextures, texCount, vertexCount, bytesToUpload, stride);
                return;
            }

            Throwable primaryFailure = null;
            try {
                final boolean useTier2 = shouldUseTier2(desc);
                stateTracker.captureLegacyArrayBufferIfUnknown();
                ringBuffer.write(bytesToUpload, stride, pendingQuadWriter, batchSliceCursor);
                final boolean vboBound = ringBuffer.lastUploadBoundArrayBuffer();
                if (vboBound) {
                    stateTracker.onModernArrayBufferBound(batchSliceCursor.bufferId());
                }
                final int[] boundTextures = texCount > 0 ? activeTextures : null;
                if (useTier2) {
                    executeTier2ArraysSlice(pipeline, desc, blend, stencilRef, boundTextures, texCount,
                            batchSliceCursor, vboBound, vertexCount);
                } else {
                    executeArraysDraw(pipeline, desc, batchSliceCursor, blend, stencilRef, boundTextures, texCount, vertexCount);
                }
            } catch (Throwable failure) {
                primaryFailure = failure;
                throw failure;
            } finally {
                final Throwable releaseFailure = resetActiveBatch(primaryFailure, deferredDrawCount == 0);
                if (primaryFailure == null && releaseFailure != null) {
                    throwRuntimeOrError(releaseFailure);
                }
            }
        }

        private void flushDeferredDraws() {
            if (deferredDrawCount == 0 || flushingDeferred) {
                return;
            }
            flushingDeferred = true;
            Throwable primaryFailure = null;
            try {
                int maxQuads = 0;
                for (int i = 0; i < deferredDrawCount; i++) {
                    if (deferredKinds[i] == DeferredKind.QUADS_SHARED_EBO && deferredCounts[i] > maxQuads) {
                        maxQuads = deferredCounts[i];
                    }
                }
                final int sharedEbo = maxQuads > 0 ? sharedQuadEbo(maxQuads) : 0;

                stateTracker.captureLegacyArrayBufferIfUnknown();
                ringBuffer.write(deferredTotalBytes, deferredAlignment, deferredBatchWriter, deferredChunkSliceCursor);
                boolean vboStillBound = ringBuffer.lastUploadBoundArrayBuffer();
                if (vboStillBound) {
                    stateTracker.onModernArrayBufferBound(deferredChunkSliceCursor.bufferId());
                }

                final boolean hasPrivateVao = capabilities().vertexArrayObject();
                tier2Helper.beginMvpScope();
                try {
                    for (int i = 0; i < deferredDrawCount; i++) {
                        final RenderPipeline pipeline = Objects.requireNonNull(deferredPipelines[i]);
                        final RenderPipelineDescriptor desc = pipeline.descriptor();
                        final BlendMode blend = Objects.requireNonNull(deferredBlends[i]);
                        final int stencilRef = deferredStencilRefs[i];
                        final int texCount = deferredTexCount[i];
                        final int[] boundTextures;
                        if (texCount > 0) {
                            System.arraycopy(deferredTexIds, deferredTexStart[i], deferredTexScratch, 0, texCount);
                            boundTextures = deferredTexScratch;
                        } else {
                            boundTextures = null;
                        }
                        final int entryOffset = deferredChunkSliceCursor.byteOffset() + deferredDstOffset[i];
                        final int entryStride = deferredStrides[i];
                        final RingSliceCursor entrySlice = deferredEntrySliceCursor;
                        entrySlice.set(
                                deferredChunkSliceCursor.bufferId(),
                                entryOffset,
                                deferredByteLengths[i],
                                entryOffset / entryStride,
                                deferredChunkSliceCursor.persistent()
                        );
                        final DeferredKind kind = deferredKinds[i];
                        final boolean useTier2 = shouldUseTier2(desc);
                        if (kind == DeferredKind.ARRAYS) {
                            if (useTier2) {
                                executeTier2ArraysSlice(pipeline, desc, blend, stencilRef, boundTextures, texCount,
                                        entrySlice, vboStillBound, deferredCounts[i]);
                                if (!hasPrivateVao) {
                                    vboStillBound = false;
                                }
                            } else {
                                tier2Helper.restoreMvpIfOverridden();
                                executeArraysDraw(pipeline, desc, entrySlice, blend, stencilRef,
                                        boundTextures, texCount, deferredCounts[i]);
                                vboStillBound = false;
                            }
                        } else {
                            final int eboId = kind == DeferredKind.QUADS_SHARED_EBO ? sharedEbo : deferredEbos[i];
                            final int indexCount = kind == DeferredKind.QUADS_SHARED_EBO
                                    ? deferredCounts[i] * 6
                                    : deferredCounts[i];
                            final int indexType = kind == DeferredKind.QUADS_SHARED_EBO
                                    ? GL11.GL_UNSIGNED_SHORT
                                    : deferredIndexTypes[i];
                            final long indicesOffset = kind == DeferredKind.QUADS_SHARED_EBO
                                    ? 0L
                                    : deferredIndexOffsets[i];
                            if (useTier2) {
                                executeTier2IndexedSlice(pipeline, desc, blend, stencilRef, boundTextures, texCount,
                                        eboId, indexCount, indexType, indicesOffset, entrySlice, vboStillBound);
                                if (!hasPrivateVao) {
                                    vboStillBound = false;
                                }
                            } else {
                                tier2Helper.restoreMvpIfOverridden();
                                executeIndexedDraw(
                                        pipeline,
                                        entrySlice,
                                        eboId,
                                        indexCount,
                                        indexType,
                                        indicesOffset,
                                        0,
                                        capabilities().drawElementsBaseVertex(),
                                        blend,
                                        desc.stencilState(),
                                        stencilRef,
                                        desc.colorMask(),
                                        desc.alphaTestMode(),
                                        boundTextures,
                                        texCount
                                );
                                vboStillBound = false;
                            }
                        }
                    }
                } finally {
                    tier2Helper.endMvpScope();
                }
            } catch (Throwable failure) {
                primaryFailure = failure;
                throw failure;
            } finally {
                flushingDeferred = false;
                final Throwable releaseFailure = resetDeferredDraws(primaryFailure, activeBatchKind == BatchKind.NONE);
                if (primaryFailure == null && releaseFailure != null) {
                    throwRuntimeOrError(releaseFailure);
                }
            }
        }

        private void executeTier2IndexedSlice(final RenderPipeline pipeline,
                                              final RenderPipelineDescriptor desc,
                                              final BlendMode effectiveBlend,
                                              final int stencilRefOverride,
                                              final int @Nullable [] boundTextures,
                                              final int boundTexCount,
                                              final int elementBufferId,
                                              final int indexCount,
                                              final int indexType,
                                              final long indicesOffset,
                                              final RingSliceView slice,
                                              final boolean vboBound) {
            statBatches++;
            statStateChanges++;
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordBatch(pipeline);
            }
            if (tier2Helper.isTier2A(desc)) {
                tier2Helper.drawIndexedSliceTier2A(pipeline, effectiveBlend, stencilRefOverride,
                        boundTextures, boundTexCount,
                        elementBufferId, indexCount, indexType, indicesOffset, slice, vboBound);
                if (activeRenderPass != null) {
                    activeRenderPass.currentProgramId = 0;
                }
            } else {
                tier2Helper.drawIndexedSliceTier2B(pipeline, contextEpoch, effectiveBlend, stencilRefOverride,
                        boundTextures, boundTexCount,
                        elementBufferId, indexCount, indexType, indicesOffset, slice, vboBound);
                if (activeRenderPass != null) {
                    activeRenderPass.currentProgramId = pipeline.fallbackProgramId();
                }
            }
        }

        private void executeTier2ArraysSlice(final RenderPipeline pipeline,
                                             final RenderPipelineDescriptor desc,
                                             final BlendMode effectiveBlend,
                                             final int stencilRefOverride,
                                             final int @Nullable [] boundTextures,
                                             final int boundTexCount,
                                             final RingSliceView slice,
                                             final boolean vboBound,
                                             final int vertexCount) {
            statBatches++;
            statStateChanges++;
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordBatch(pipeline);
            }
            if (tier2Helper.isTier2A(desc)) {
                tier2Helper.drawArraysSliceTier2A(pipeline, effectiveBlend, stencilRefOverride,
                        boundTextures, boundTexCount,
                        slice, vboBound, vertexCount);
                if (activeRenderPass != null) {
                    activeRenderPass.currentProgramId = 0;
                }
            } else {
                tier2Helper.drawArraysSliceTier2B(pipeline, contextEpoch, effectiveBlend, stencilRefOverride,
                        boundTextures, boundTexCount,
                        slice, vboBound, vertexCount);
                if (activeRenderPass != null) {
                    activeRenderPass.currentProgramId = pipeline.fallbackProgramId();
                }
            }
        }

        private void executeArraysDraw(final RenderPipeline pipeline,
                                       final RenderPipelineDescriptor desc,
                                       final RingSliceView slice,
                                       final BlendMode effectiveBlend,
                                       final int stencilRefOverride,
                                       final int @Nullable [] boundTextures,
                                       final int texCount,
                                       final int vertexCount) {
            preparePipeline(pipeline, slice.bufferId(), slice.byteOffset());
            stateTracker.enterModern(
                    pipeline.programId(),
                    pipeline.vaoId(),
                    effectiveBlend,
                    desc.stencilState(),
                    stencilRefOverride,
                    desc.colorMask(),
                    desc.alphaTestMode(),
                    boundTextures,
                    texCount
            );
            if (activeRenderPass != null) {
                activeRenderPass.currentProgramId = pipeline.programId();
            }
            statBatches++;
            statStateChanges++;
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordBatch(pipeline);
            }
            backend.drawArrays(desc.primitiveMode(), 0, vertexCount);
        }

        @Override
        public RenderPassScope beginRenderPass(final RenderPassDescriptor descriptor) {
            Objects.requireNonNull(descriptor, "descriptor");
            if (activeRenderPass != null) {
                throw new IllegalStateException("RenderPass 不允许嵌套开启，请先关闭当前活动通道");
            }
            flushOpenBatch();
            invalidateDynamicStencilState();
            stateTracker.ensureLegacy();
            runDeferredLegacyExits();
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
                if (pipeline.lastPrepareBoundProgram()) {
                    stateTracker.onModernProgramBound(pipeline.programId());
                    if (activeRenderPass != null) {
                        activeRenderPass.currentProgramId = pipeline.programId();
                    }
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
                                    final RingSliceView slice,
                                    final @Nullable BlendMode blend,
                                    final @Nullable StencilMode stencil,
                                    final @Nullable AlphaTestMode alphaTest,
                                    final int @Nullable [] textures,
                                    final int textureCount,
                                    final int instanceCount,
                                    final boolean useBaseInstance) {
            Objects.requireNonNull(pipeline, "pipeline");
            Objects.requireNonNull(slice, "slice");
            if (instanceCount <= 0) {
                return;
            }
            recordPipelineBreakIfSwitched(pipeline);
            flushOpenBatch();
            statDraws++;
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordDraw(pipeline, slice.byteLength());
            }
            submitPreparedInstancedInternal(
                    pipeline,
                    slice,
                    blend,
                    stencil == null ? pipeline.descriptor().stencilState() : StencilState.fromMode(stencil),
                    -1,
                    pipeline.descriptor().colorMask(),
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
                                  final RingSliceView slice,
                                  final int elementBufferId,
                                  final int indexCount,
                                  final int indexType,
                                  final long indicesOffset,
                                  final int vertexOffsetInSlice,
                                  final boolean useBaseVertex,
                                  final @Nullable BlendMode blend,
                                  final @Nullable StencilMode stencil,
                                  final @Nullable AlphaTestMode alphaTest,
                                  final int @Nullable [] textures,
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
                                           final RingSliceView slice,
                                           final int elementBufferId,
                                           final int indexCount,
                                           final int indexType,
                                           final long indicesOffset,
                                           final int vertexOffsetInSlice,
                                           final boolean useBaseVertex,
                                           final @Nullable BlendMode blend,
                                           final @Nullable StencilState stencil,
                                           final @Nullable ColorMask colorMask,
                                           final @Nullable AlphaTestMode alphaTest,
                                           final int @Nullable [] textures,
                                           final int textureCount) {
            Objects.requireNonNull(pipeline, "pipeline");
            Objects.requireNonNull(slice, "slice");
            if (vertexOffsetInSlice < 0) {
                throw new IllegalArgumentException("vertexOffsetInSlice 不能为负数: " + vertexOffsetInSlice);
            }
            if (indexCount <= 0) {
                return;
            }
            recordPipelineBreakIfSwitched(pipeline);
            flushOpenBatch();
            statDraws++;
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordDraw(pipeline, slice.byteLength());
            }
            executeIndexedDraw(
                    pipeline,
                    slice,
                    elementBufferId,
                    indexCount,
                    indexType,
                    indicesOffset,
                    vertexOffsetInSlice,
                    useBaseVertex,
                    blend,
                    stencil,
                    -1,
                    colorMask,
                    alphaTest,
                    textures,
                    textureCount
            );
        }

        private void executeIndexedDraw(final RenderPipeline pipeline,
                                        final RingSliceView slice,
                                        final int elementBufferId,
                                        final int indexCount,
                                        final int indexType,
                                        final long indicesOffset,
                                        final int vertexOffsetInSlice,
                                        final boolean useBaseVertex,
                                        final @Nullable BlendMode blend,
                                        final @Nullable StencilState stencil,
                                        final int stencilRefOverride,
                                        final @Nullable ColorMask colorMask,
                                        final @Nullable AlphaTestMode alphaTest,
                                        final int @Nullable [] textures,
                                        final int textureCount) {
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
                    stencilRefOverride,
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
            statBatches++;
            statStateChanges++;
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordBatch(pipeline);
            }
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
                    if (hasPendingDraws()) {
                        statBreakLegacy++;
                        if (detailedDiagnosticsEnabled) {
                            diagnostics.recordLegacyBreak(currentPendingPipeline());
                        }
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
                    if (primaryFailure == null && releaseFailure == null) {
                        runDeferredLegacyExits();
                    } else {
                        clearDeferredLegacyExits();
                    }
                } catch (Throwable restoreFailure) {
                    clearDeferredLegacyExits();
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
                                                     final RingSliceView slice,
                                                     final @Nullable BlendMode blend,
                                                     final @Nullable StencilState stencil,
                                                     final int stencilRefOverride,
                                                     final @Nullable ColorMask colorMask,
                                                     final @Nullable AlphaTestMode alphaTest,
                                                     final int @Nullable [] textures,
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
                    stencilRefOverride,
                    colorMask,
                    alphaTest,
                    textures,
                    textureCount
            );
            statBatches++;
            statStateChanges++;
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordBatch(pipeline);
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
            if (activeRenderPass != null) {
                activeRenderPass.currentProgramId = pipeline.programId();
            }
        }

        private void acceptDraw(final RenderPipeline pipeline,
                                final @Nullable BlendMode blendOverride,
                                final int textureId,
                                final ByteBuffer dataPage,
                                final int offset,
                                final int byteLength,
                                final int instanceCount) {
            if (instanceCount <= 0 || byteLength <= 0) {
                return;
            }
            statDraws++;
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordDraw(pipeline, byteLength);
            }
            final RenderPipelineDescriptor desc = pipeline.descriptor();
            final int stencilRef = resolveStencilRefForDraw(desc);
            if (activeBatchKind != BatchKind.NONE && activeBatchKind != BatchKind.INSTANCED) {
                recordPipelineBreakIfSwitched(pipeline);
                flushActiveBatchOnly();
            }
            if (deferredDrawCount > 0) {
                recordPipelineBreakIfSwitched(pipeline);
                flushDeferredDraws();
            }
            final boolean usePremult = !shouldUseTier2(desc) && desc.supportsPremultipliedAlphaAddBatching();
            final BlendMode rawBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
            final BlendMode effectiveBlend = usePremult ? resolvePremultBatchBlend(rawBlend) : rawBlend;
            final int blendModeCode = usePremult ? resolvePremultBlendModeCode(rawBlend) : 0;
            final int stride = desc.vertexLayout().strideBytes();
            final int segmentSizeBytes = ringBuffer.segmentSizeBytes();
            final int alignWaste = computeAlignWaste(segmentSizeBytes, stride);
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

                int resolvedSlot = resolveOrMergeBatch(pipeline, effectiveBlend, stencilRef, textureId,
                        chunkInstances, effectiveMaxInstances, maxSlots, multiTexture);
                if (resolvedSlot == -2) {
                    flushActiveBatchOnly();
                    resolvedSlot = startNewBatch(pipeline, effectiveBlend, stencilRef, textureId, maxSlots);
                }

                ensureSliceCapacity(pendingSliceCount + 1);
                final int sliceIdx = pendingSliceCount++;
                pendingPages[sliceIdx] = dataPage;
                pendingOffsets[sliceIdx] = currentOffset;
                pendingByteLengths[sliceIdx] = chunkBytes;
                pendingInstanceCounts[sliceIdx] = chunkInstances;
                pendingSlots[sliceIdx] = multiTexture && resolvedSlot >= 0 ? (resolvedSlot + blendModeCode) : resolvedSlot;
                pendingTotalBytes += chunkBytes;
                batchedInstances += chunkInstances;
                retainCurrentSegmentIfNeeded();

                currentOffset += chunkBytes;
                remainingInstances -= chunkInstances;
            }
        }

        private void acceptQuadDraw(final RenderPipeline pipeline,
                                    final @Nullable BlendMode blendOverride,
                                    final int @Nullable [] boundTextures,
                                    final int boundTexCount,
                                    final ByteBuffer dataPage,
                                    final int offset,
                                    final int byteLength,
                                    final int quadCount,
                                    final boolean autoMultiTexture) {
            statDraws++;
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordDraw(pipeline, byteLength);
            }
            final RenderPipelineDescriptor desc = pipeline.descriptor();
            final int stencilRef = resolveStencilRefForDraw(desc);
            if (activeBatchKind != BatchKind.NONE && activeBatchKind != BatchKind.QUADS) {
                recordPipelineBreakIfSwitched(pipeline);
                flushActiveBatchOnly();
            }
            final boolean useTier2 = shouldUseTier2(desc);
            final boolean usePremult = !useTier2 && desc.supportsPremultipliedAlphaAddBatching();
            final BlendMode rawBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
            final BlendMode effectiveBlend = usePremult ? resolvePremultBatchBlend(rawBlend) : rawBlend;
            final int blendModeCode = usePremult ? resolvePremultBlendModeCode(rawBlend) : 0;
            final int stride = desc.vertexLayout().strideBytes();
            final int quadBytes = stride * 4;
            final int segmentSizeBytes = ringBuffer.segmentSizeBytes();
            final int alignWaste = computeAlignWaste(segmentSizeBytes, stride);
            final int usableBytes = segmentSizeBytes - alignWaste;
            final int segmentQuadCap = Math.max(1, usableBytes / quadBytes);
            final int effectiveMaxQuads = Math.min(MAX_SHARED_SHORT_QUADS, segmentQuadCap);

            final boolean needsTexSlotPatch = autoMultiTexture
                    && desc.supportsMultiTextureBatching()
                    && !useTier2
                    && boundTexCount == 1;
            final boolean preserveExistingSlot = usePremult && !needsTexSlotPatch;
            final int maxSlots;
            if (needsTexSlotPatch) {
                final int hardwareLimit = Math.min(desc.textureSlotCount(), capabilities().maxTextureImageUnits());
                maxSlots = stateTracker.availableTextureSlots(hardwareLimit);
            } else {
                maxSlots = boundTexCount;
            }
            final boolean useMultiTexSlots = needsTexSlotPatch && maxSlots > 1;

            int remainingQuads = quadCount;
            int srcOffset = offset;
            while (remainingQuads > 0) {
                final int chunkQuads = Math.min(remainingQuads, effectiveMaxQuads);
                final int chunkBytes = chunkQuads * quadBytes;

                int resolvedSlot = resolveOrMergeRawBatch(
                        BatchKind.QUADS, pipeline, effectiveBlend, stencilRef, boundTextures, boundTexCount,
                        chunkQuads, effectiveMaxQuads, useMultiTexSlots, maxSlots);
                if (resolvedSlot == -2) {
                    flushActiveBatchOnly();
                    startNewRawBatch(BatchKind.QUADS, pipeline, effectiveBlend, stencilRef,
                            boundTextures, boundTexCount, useMultiTexSlots);
                    resolvedSlot = needsTexSlotPatch ? 0 : -1;
                } else if (!needsTexSlotPatch) {
                    resolvedSlot = -1;
                }

                ensureSliceCapacity(pendingSliceCount + 1);
                final int sliceIdx = pendingSliceCount++;
                pendingPages[sliceIdx] = dataPage;
                pendingOffsets[sliceIdx] = srcOffset;
                pendingByteLengths[sliceIdx] = chunkBytes;
                pendingSlots[sliceIdx] = encodeSlotWithBlend(resolvedSlot, blendModeCode, preserveExistingSlot);
                pendingTotalBytes += chunkBytes;
                batchedInstances += chunkQuads;
                retainCurrentSegmentIfNeeded();

                remainingQuads -= chunkQuads;
                srcOffset += chunkBytes;
            }
        }

        private void acceptDrawArrays(final RenderPipeline pipeline,
                                      final @Nullable BlendMode blendOverride,
                                      final int @Nullable [] boundTextures,
                                      final int boundTexCount,
                                      final ByteBuffer dataPage,
                                      final int offset,
                                      final int byteLength,
                                      final int vertexCount,
                                      final boolean autoMultiTexture) {
            statDraws++;
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordDraw(pipeline, byteLength);
            }
            final RenderPipelineDescriptor desc = pipeline.descriptor();
            final int stencilRef = resolveStencilRefForDraw(desc);
            final boolean useTier2 = shouldUseTier2(desc);
            final boolean usePremult = !useTier2 && desc.supportsPremultipliedAlphaAddBatching();
            final BlendMode rawBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
            final BlendMode effectiveBlend = usePremult ? resolvePremultBatchBlend(rawBlend) : rawBlend;
            final int blendModeCode = usePremult ? resolvePremultBlendModeCode(rawBlend) : 0;
            final int stride = desc.vertexLayout().strideBytes();
            final int primitiveMode = desc.primitiveMode();
            final boolean needsTexSlotPatch = autoMultiTexture
                    && desc.supportsMultiTextureBatching()
                    && !useTier2
                    && boundTexCount == 1;
            final boolean preserveExistingSlot = usePremult && !needsTexSlotPatch;

            if (isBatchableArraysPrimitiveMode(primitiveMode)) {
                if (activeBatchKind != BatchKind.NONE && activeBatchKind != BatchKind.ARRAYS) {
                    recordPipelineBreakIfSwitched(pipeline);
                    flushActiveBatchOnly();
                }
                final int groupSize = primitiveModeVertexGroupSize(primitiveMode);
                final int segmentSizeBytes = ringBuffer.segmentSizeBytes();
                final int alignWaste = computeAlignWaste(segmentSizeBytes, stride);
                final int usableBytes = segmentSizeBytes - alignWaste;
                final int rawMaxVerts = Math.max(groupSize, usableBytes / stride);
                final int effectiveMaxVerts = Math.max(groupSize, (rawMaxVerts / groupSize) * groupSize);

                if (vertexCount <= effectiveMaxVerts && (vertexCount % groupSize == 0)) {
                    final int maxSlots;
                    if (needsTexSlotPatch) {
                        final int hardwareLimit = Math.min(desc.textureSlotCount(), capabilities().maxTextureImageUnits());
                        maxSlots = stateTracker.availableTextureSlots(hardwareLimit);
                    } else {
                        maxSlots = boundTexCount;
                    }
                    final boolean useMultiTexSlots = needsTexSlotPatch && maxSlots > 1;
                    int resolvedSlot = resolveOrMergeRawBatch(
                            BatchKind.ARRAYS, pipeline, effectiveBlend, stencilRef, boundTextures, boundTexCount,
                            vertexCount, effectiveMaxVerts, useMultiTexSlots, maxSlots);
                    if (resolvedSlot == -2) {
                        flushActiveBatchOnly();
                        startNewRawBatch(BatchKind.ARRAYS, pipeline, effectiveBlend, stencilRef,
                                boundTextures, boundTexCount, useMultiTexSlots);
                        resolvedSlot = needsTexSlotPatch ? 0 : -1;
                    } else if (!needsTexSlotPatch) {
                        resolvedSlot = -1;
                    }
                    ensureSliceCapacity(pendingSliceCount + 1);
                    final int sliceIdx = pendingSliceCount++;
                    pendingPages[sliceIdx] = dataPage;
                    pendingOffsets[sliceIdx] = offset;
                    pendingByteLengths[sliceIdx] = byteLength;
                    pendingSlots[sliceIdx] = encodeSlotWithBlend(resolvedSlot, blendModeCode, preserveExistingSlot);
                    pendingTotalBytes += byteLength;
                    batchedInstances += vertexCount;
                    retainCurrentSegmentIfNeeded();
                    return;
                }
            }

            recordPipelineBreakIfSwitched(pipeline);
            flushActiveBatchOnly();
            final int singleSliceSlot = encodeSlotWithBlend(needsTexSlotPatch ? 0 : -1, blendModeCode, preserveExistingSlot);

            if (isNonPersistentStreaming()) {
                enqueueDeferredSingleSlice(
                        DeferredKind.ARRAYS, pipeline, effectiveBlend, stencilRef, boundTextures, boundTexCount,
                        0, vertexCount, 0, 0L, dataPage, offset, byteLength, stride, singleSliceSlot
                );
                return;
            }

            if (useTier2) {
                statBatches++;
                statStateChanges++;
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordBatch(pipeline);
                }
                if (tier2Helper.isTier2A(desc)) {
                    tier2Helper.drawArraysTier2A(pipeline, effectiveBlend, stencilRef, boundTextures, boundTexCount,
                            dataPage, offset, byteLength, vertexCount);
                    if (activeRenderPass != null) {
                        activeRenderPass.currentProgramId = 0;
                    }
                } else {
                    tier2Helper.drawArraysTier2B(pipeline, contextEpoch, effectiveBlend, stencilRef,
                            boundTextures, boundTexCount, dataPage, offset, byteLength, vertexCount);
                    if (activeRenderPass != null) {
                        activeRenderPass.currentProgramId = pipeline.fallbackProgramId();
                    }
                }
                return;
            }

            stateTracker.captureLegacyArrayBufferIfUnknown();
            final int texSlotOffset = desc.texSlotAttributeByteOffset();
            writeSingleSlice(dataPage, offset, byteLength, stride, texSlotOffset, singleSliceSlot);
            if (ringBuffer.lastUploadBoundArrayBuffer()) {
                stateTracker.onModernArrayBufferBound(singleSliceCursor.bufferId());
            }
            executeArraysDraw(pipeline, desc, singleSliceCursor, effectiveBlend, stencilRef, boundTextures, boundTexCount, vertexCount);
        }

        private void acceptDrawIndexed(final RenderPipeline pipeline,
                                       final @Nullable BlendMode blendOverride,
                                       final int @Nullable [] boundTextures,
                                       final int boundTexCount,
                                       final int elementBufferId,
                                       final int indexCount,
                                       final int indexType,
                                       final long indicesOffset,
                                       final ByteBuffer dataPage,
                                       final int offset,
                                       final int byteLength) {
            statDraws++;
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordDraw(pipeline, byteLength);
            }
            final RenderPipelineDescriptor desc = pipeline.descriptor();
            final int stencilRef = resolveStencilRefForDraw(desc);
            recordPipelineBreakIfSwitched(pipeline);
            flushActiveBatchOnly();
            final boolean useTier2 = shouldUseTier2(desc);
            final boolean usePremult = !useTier2 && desc.supportsPremultipliedAlphaAddBatching();
            final BlendMode rawBlend = (desc.dynamicBlend() && blendOverride != null) ? blendOverride : desc.blendMode();
            final BlendMode effectiveBlend = usePremult ? resolvePremultBatchBlend(rawBlend) : rawBlend;
            final int blendModeCode = usePremult ? resolvePremultBlendModeCode(rawBlend) : 0;
            final int sliceSlot = usePremult ? encodeSlotWithBlend(-1, blendModeCode, true) : -1;
            final int stride = desc.vertexLayout().strideBytes();

            if (isNonPersistentStreaming()) {
                enqueueDeferredSingleSlice(
                        DeferredKind.INDEXED, pipeline, effectiveBlend, stencilRef, boundTextures, boundTexCount,
                        elementBufferId, indexCount, indexType, indicesOffset, dataPage, offset, byteLength, stride, sliceSlot
                );
                return;
            }

            if (useTier2) {
                statBatches++;
                statStateChanges++;
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordBatch(pipeline);
                }
                if (tier2Helper.isTier2A(desc)) {
                    tier2Helper.drawIndexedTier2A(pipeline, effectiveBlend, stencilRef, boundTextures, boundTexCount,
                            elementBufferId, indexCount, indexType, indicesOffset, dataPage, offset, byteLength);
                    if (activeRenderPass != null) {
                        activeRenderPass.currentProgramId = 0;
                    }
                } else {
                    tier2Helper.drawIndexedTier2B(pipeline, contextEpoch, effectiveBlend, stencilRef,
                            boundTextures, boundTexCount,
                            elementBufferId, indexCount, indexType, indicesOffset, dataPage, offset, byteLength);
                    if (activeRenderPass != null) {
                        activeRenderPass.currentProgramId = pipeline.fallbackProgramId();
                    }
                }
                return;
            }

            stateTracker.captureLegacyArrayBufferIfUnknown();
            final int texSlotOffset = desc.texSlotAttributeByteOffset();
            writeSingleSlice(dataPage, offset, byteLength, stride, texSlotOffset, sliceSlot);
            if (ringBuffer.lastUploadBoundArrayBuffer()) {
                stateTracker.onModernArrayBufferBound(singleSliceCursor.bufferId());
            }
            executeIndexedDraw(
                    pipeline,
                    singleSliceCursor,
                    elementBufferId,
                    indexCount,
                    indexType,
                    indicesOffset,
                    0,
                    capabilities().drawElementsBaseVertex(),
                    effectiveBlend,
                    desc.stencilState(),
                    stencilRef,
                    desc.colorMask(),
                    desc.alphaTestMode(),
                    boundTextures,
                    boundTexCount
            );
        }

        private void retainCurrentSegmentIfNeeded() {
            final int depth = activeSegmentStack.size() - 1;
            if (depth >= 0 && !activeSegmentRetained[depth]) {
                retainedSegments.add(activeSegmentStack.get(depth));
                activeSegmentRetained[depth] = true;
            }
        }

        private int findActiveSegmentIndex(final CommandSegment segment) {
            for (int i = activeSegmentStack.size() - 1; i >= 0; i--) {
                if (activeSegmentStack.get(i) == segment) {
                    return i;
                }
            }
            return -1;
        }

        private int deferredUploadLimitBytes() {
            final int halfSegment = Math.max(65536, ringBuffer.segmentSizeBytes() / 2);
            return Math.min(MAX_DEFERRED_CHUNK_BYTES, halfSegment);
        }

        private void prepareDeferredSlot(final int byteLength, final int stride) {
            if (deferredDrawCount == 0) {
                return;
            }
            final int nextAlignment = lcmBounded(deferredAlignment, stride, MAX_DEFERRED_ALIGNMENT);
            final int alignedOffset = alignUp(deferredTotalBytes, stride);
            final int limit = deferredUploadLimitBytes();
            if (deferredDrawCount >= MAX_DEFERRED_DRAWS
                    || nextAlignment < 0
                    || alignedOffset < 0
                    || alignedOffset > limit - byteLength) {
                flushDeferredDraws();
            }
        }

        private void enqueueDeferredFromActiveBatch(final DeferredKind kind,
                                                    final RenderPipeline pipeline,
                                                    final BlendMode blend,
                                                    final int stencilRef,
                                                    final int[] textures,
                                                    final int texCount,
                                                    final int count,
                                                    final int byteLength,
                                                    final int stride) {
            prepareDeferredSlot(byteLength, stride);
            final int alignedOffset = deferredDrawCount == 0 ? 0 : alignUp(deferredTotalBytes, stride);
            final int nextAlignment = deferredDrawCount == 0
                    ? Math.max(1, stride)
                    : lcmBounded(deferredAlignment, stride, MAX_DEFERRED_ALIGNMENT);
            final int drawIdx = deferredDrawCount++;
            ensureDeferredDrawCapacity(deferredDrawCount);
            final int texStart = appendDeferredTextures(textures, texCount);
            final int sliceStart = deferredTotalSliceCount;
            final int sliceCount = pendingSliceCount;
            ensureDeferredSliceCapacity(sliceStart + sliceCount);
            System.arraycopy(pendingPages, 0, deferredSlicePages, sliceStart, sliceCount);
            System.arraycopy(pendingOffsets, 0, deferredSliceOffsets, sliceStart, sliceCount);
            System.arraycopy(pendingByteLengths, 0, deferredSliceLengths, sliceStart, sliceCount);
            System.arraycopy(pendingSlots, 0, deferredSliceSlots, sliceStart, sliceCount);
            deferredTotalSliceCount = sliceStart + sliceCount;

            deferredKinds[drawIdx] = kind;
            deferredPipelines[drawIdx] = pipeline;
            deferredBlends[drawIdx] = blend;
            deferredStencilRefs[drawIdx] = stencilRef;
            deferredTexStart[drawIdx] = texStart;
            deferredTexCount[drawIdx] = texCount;
            deferredEbos[drawIdx] = 0;
            deferredCounts[drawIdx] = count;
            deferredIndexTypes[drawIdx] = kind == DeferredKind.QUADS_SHARED_EBO ? GL11.GL_UNSIGNED_SHORT : 0;
            deferredIndexOffsets[drawIdx] = 0L;
            deferredSliceStart[drawIdx] = sliceStart;
            deferredSliceCount[drawIdx] = sliceCount;
            deferredDstOffset[drawIdx] = alignedOffset;
            deferredByteLengths[drawIdx] = byteLength;
            deferredStrides[drawIdx] = stride;

            deferredTotalBytes = alignedOffset + byteLength;
            deferredAlignment = nextAlignment > 0 ? nextAlignment : Math.max(1, stride);

            // 切片引用已转移至延迟队列，暂不释放 retainedSegments，等待延迟队列冲刷完毕再释放。
            resetActiveBatch(null, false);
            if (deferredTotalBytes >= deferredUploadLimitBytes()) {
                flushDeferredDraws();
            }
        }

        private void enqueueDeferredSingleSlice(final DeferredKind kind,
                                                final RenderPipeline pipeline,
                                                final BlendMode blend,
                                                final int stencilRef,
                                                final int @Nullable [] textures,
                                                final int texCount,
                                                final int elementBufferId,
                                                final int count,
                                                final int indexType,
                                                final long indicesOffset,
                                                final ByteBuffer dataPage,
                                                final int offset,
                                                final int byteLength,
                                                final int stride,
                                                final int sliceSlot) {
            prepareDeferredSlot(byteLength, stride);
            final int alignedOffset = deferredDrawCount == 0 ? 0 : alignUp(deferredTotalBytes, stride);
            final int nextAlignment = deferredDrawCount == 0
                    ? Math.max(1, stride)
                    : lcmBounded(deferredAlignment, stride, MAX_DEFERRED_ALIGNMENT);
            final int drawIdx = deferredDrawCount++;
            ensureDeferredDrawCapacity(deferredDrawCount);
            final int texStart = appendDeferredTextures(textures, texCount);
            final int sliceStart = deferredTotalSliceCount++;
            ensureDeferredSliceCapacity(deferredTotalSliceCount);
            deferredSlicePages[sliceStart] = dataPage;
            deferredSliceOffsets[sliceStart] = offset;
            deferredSliceLengths[sliceStart] = byteLength;
            deferredSliceSlots[sliceStart] = sliceSlot;

            deferredKinds[drawIdx] = kind;
            deferredPipelines[drawIdx] = pipeline;
            deferredBlends[drawIdx] = blend;
            deferredStencilRefs[drawIdx] = stencilRef;
            deferredTexStart[drawIdx] = texStart;
            deferredTexCount[drawIdx] = texCount;
            deferredEbos[drawIdx] = elementBufferId;
            deferredCounts[drawIdx] = count;
            deferredIndexTypes[drawIdx] = indexType;
            deferredIndexOffsets[drawIdx] = indicesOffset;
            deferredSliceStart[drawIdx] = sliceStart;
            deferredSliceCount[drawIdx] = 1;
            deferredDstOffset[drawIdx] = alignedOffset;
            deferredByteLengths[drawIdx] = byteLength;
            deferredStrides[drawIdx] = stride;

            deferredTotalBytes = alignedOffset + byteLength;
            deferredAlignment = nextAlignment > 0 ? nextAlignment : Math.max(1, stride);
            retainCurrentSegmentIfNeeded();

            if (deferredTotalBytes >= deferredUploadLimitBytes()) {
                flushDeferredDraws();
            }
        }

        private int appendDeferredTextures(final int @Nullable [] textures, final int texCount) {
            if (texCount <= 0 || textures == null) {
                return deferredTexLength;
            }
            final int start = deferredTexLength;
            final int nextLen = start + texCount;
            if (nextLen > deferredTexIds.length) {
                deferredTexIds = Arrays.copyOf(deferredTexIds, Math.max(nextLen, deferredTexIds.length << 1));
            }
            System.arraycopy(textures, 0, deferredTexIds, start, texCount);
            deferredTexLength = nextLen;
            return start;
        }

        private void writePendingSlicesToGpu(final ByteBuffer dst, final int baseOffset) {
            final RenderPipelineDescriptor desc = Objects.requireNonNull(activePipeline).descriptor();
            final boolean multiTexture = desc.supportsMultiTextureBatching();
            final int stride = desc.vertexLayout().strideBytes();
            final int texSlotOffset = desc.texSlotAttributeByteOffset();

            int writePos = baseOffset;
            for (int i = 0; i < pendingSliceCount; i++) {
                final int chunkBytes = pendingByteLengths[i];
                dst.put(writePos, Objects.requireNonNull(pendingPages[i]), pendingOffsets[i], chunkBytes);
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

        private int computeAlignWaste(final int segmentSizeBytes, final int stride) {
            if (segmentSizeBytes == cachedAlignSegBytes && stride == cachedAlignStride) {
                return cachedAlignWaste;
            }
            final int waste = (segmentSizeBytes % stride == 0) ? 0 : (stride - gcd(segmentSizeBytes, stride));
            cachedAlignSegBytes = segmentSizeBytes;
            cachedAlignStride = stride;
            cachedAlignWaste = waste;
            return waste;
        }

        private byte[] ensureUploadStagingCapacity(final int requiredBytes) {
            if (uploadStagingBytes.length < requiredBytes) {
                int next = Math.max(64 * 1024, uploadStagingBytes.length);
                while (next < requiredBytes) {
                    final int doubled = next << 1;
                    next = doubled > next ? doubled : requiredBytes;
                }
                uploadStagingBytes = new byte[next];
            }
            return uploadStagingBytes;
        }

        private static void copyBufferSliceToBytes(final ByteBuffer src,
                                                   final int srcOffset,
                                                   final byte[] dst,
                                                   final int dstOffset,
                                                   final int length) {
            if (src.hasArray()) {
                System.arraycopy(src.array(), src.arrayOffset() + srcOffset, dst, dstOffset, length);
            } else {
                src.get(srcOffset, dst, dstOffset, length);
            }
        }

        private static void patchVertexTexSlot(final byte[] staging,
                                               final int sliceOffset,
                                               final int byteLength,
                                               final int stride,
                                               final int texSlotOffset,
                                               final int slot) {
            final int end = sliceOffset + byteLength;
            if ((slot & SLOT_PRESERVE_EXISTING_FLAG) != 0) {
                final int blendCode = slot & ~SLOT_PRESERVE_EXISTING_FLAG;
                if (IS_LITTLE_ENDIAN) {
                    for (int pos = sliceOffset + texSlotOffset; pos < end; pos += stride) {
                        final int bits = LittleEndianBytes.getInt(staging, pos);
                        final int origSlot = Math.round(Float.intBitsToFloat(bits)) & 15;
                        LittleEndianBytes.putInt(staging, pos, Float.floatToRawIntBits((float) (origSlot + blendCode)));
                    }
                    return;
                }
                for (int pos = sliceOffset + texSlotOffset; pos < end; pos += stride) {
                    final int bits = ((staging[pos] & 0xFF) << 24)
                            | ((staging[pos + 1] & 0xFF) << 16)
                            | ((staging[pos + 2] & 0xFF) << 8)
                            | (staging[pos + 3] & 0xFF);
                    final int origSlot = Math.round(Float.intBitsToFloat(bits)) & 15;
                    final int outBits = Float.floatToRawIntBits((float) (origSlot + blendCode));
                    staging[pos] = (byte) (outBits >>> 24);
                    staging[pos + 1] = (byte) (outBits >>> 16);
                    staging[pos + 2] = (byte) (outBits >>> 8);
                    staging[pos + 3] = (byte) outBits;
                }
                return;
            }
            final int bits = Float.floatToRawIntBits((float) slot);
            if (IS_LITTLE_ENDIAN) {
                int pos = sliceOffset + texSlotOffset;
                final int stride2 = stride << 1;
                final int stride3 = stride2 + stride;
                final int stride4 = stride << 2;
                final int unrolledEnd = end - stride3;
                while (pos < unrolledEnd) {
                    LittleEndianBytes.putInt(staging, pos, bits);
                    LittleEndianBytes.putInt(staging, pos + stride, bits);
                    LittleEndianBytes.putInt(staging, pos + stride2, bits);
                    LittleEndianBytes.putInt(staging, pos + stride3, bits);
                    pos += stride4;
                }
                while (pos < end) {
                    LittleEndianBytes.putInt(staging, pos, bits);
                    pos += stride;
                }
                return;
            }
            for (int pos = sliceOffset + texSlotOffset; pos < end; pos += stride) {
                staging[pos] = (byte) (bits >>> 24);
                staging[pos + 1] = (byte) (bits >>> 16);
                staging[pos + 2] = (byte) (bits >>> 8);
                staging[pos + 3] = (byte) bits;
            }
        }

        private void writeSingleSlice(final ByteBuffer src,
                                      final int srcOffset,
                                      final int byteLength,
                                      final int stride,
                                      final int texSlotOffset,
                                      final int slot) {
            singleSlicePage = src;
            singleSliceOffset = srcOffset;
            singleSliceLength = byteLength;
            singleSliceStride = stride;
            singleSliceTexSlotOffset = texSlotOffset;
            singleSliceTexSlot = slot;
            try {
                ringBuffer.write(byteLength, stride, singleSliceWriter, singleSliceCursor);
            } finally {
                singleSlicePage = null;
            }
        }

        private void writeSingleSliceToGpu(final ByteBuffer dst, final int baseOffset) {
            final ByteBuffer page = Objects.requireNonNull(singleSlicePage);
            singleSlicePage = null;
            if (singleSliceTexSlot > 0) {
                writeSingleSliceWithTexSlot(dst, baseOffset, page, singleSliceOffset, singleSliceLength,
                        singleSliceStride, singleSliceTexSlotOffset, singleSliceTexSlot);
            } else {
                dst.put(baseOffset, page, singleSliceOffset, singleSliceLength);
            }
        }

        private void writeSingleSliceWithTexSlot(final ByteBuffer dst,
                                                 final int baseOffset,
                                                 final ByteBuffer src,
                                                 final int srcOffset,
                                                 final int byteLength,
                                                 final int stride,
                                                 final int texSlotOffset,
                                                 final int slot) {
            if (slot <= 0) {
                dst.put(baseOffset, src, srcOffset, byteLength);
                return;
            }
            final byte[] staging = ensureUploadStagingCapacity(byteLength);
            copyBufferSliceToBytes(src, srcOffset, staging, 0, byteLength);
            patchVertexTexSlot(staging, 0, byteLength, stride, texSlotOffset, slot);
            dst.put(baseOffset, staging, 0, byteLength);
        }

        private void writePendingRawSlicesToGpu(final ByteBuffer dst, final int baseOffset) {
            if (pendingSliceCount == 1 && pendingSlots[0] <= 0) {
                dst.put(baseOffset, Objects.requireNonNull(pendingPages[0]), pendingOffsets[0], pendingByteLengths[0]);
                return;
            }
            final RenderPipelineDescriptor desc = Objects.requireNonNull(activePipeline).descriptor();
            final int stride = desc.vertexLayout().strideBytes();
            final int texSlotOffset = desc.texSlotAttributeByteOffset();
            final byte[] staging = ensureUploadStagingCapacity(pendingTotalBytes);
            int writePos = 0;
            for (int i = 0; i < pendingSliceCount; i++) {
                final int chunkBytes = pendingByteLengths[i];
                copyBufferSliceToBytes(Objects.requireNonNull(pendingPages[i]), pendingOffsets[i], staging, writePos, chunkBytes);
                final int slot = pendingSlots[i];
                if (slot > 0) {
                    patchVertexTexSlot(staging, writePos, chunkBytes, stride, texSlotOffset, slot);
                }
                writePos += chunkBytes;
            }
            dst.put(baseOffset, staging, 0, pendingTotalBytes);
        }

        private void writeDeferredSlicesToGpu(final ByteBuffer dst, final int baseOffset) {
            if (deferredDrawCount == 1
                    && deferredSliceCount[0] == 1
                    && deferredSliceSlots[deferredSliceStart[0]] <= 0) {
                final int s = deferredSliceStart[0];
                dst.put(baseOffset + deferredDstOffset[0], Objects.requireNonNull(deferredSlicePages[s]),
                        deferredSliceOffsets[s], deferredSliceLengths[s]);
                return;
            }
            final byte[] staging = ensureUploadStagingCapacity(deferredTotalBytes);
            for (int i = 0; i < deferredDrawCount; i++) {
                int writePos = deferredDstOffset[i];
                final int stride = deferredStrides[i];
                final int texSlotOffset = Objects.requireNonNull(deferredPipelines[i]).descriptor().texSlotAttributeByteOffset();
                final int sliceStart = deferredSliceStart[i];
                final int sliceEnd = sliceStart + deferredSliceCount[i];
                for (int s = sliceStart; s < sliceEnd; s++) {
                    final int len = deferredSliceLengths[s];
                    copyBufferSliceToBytes(Objects.requireNonNull(deferredSlicePages[s]), deferredSliceOffsets[s], staging, writePos, len);
                    final int slot = deferredSliceSlots[s];
                    if (slot > 0) {
                        patchVertexTexSlot(staging, writePos, len, stride, texSlotOffset, slot);
                    }
                    writePos += len;
                }
            }
            dst.put(baseOffset, staging, 0, deferredTotalBytes);
        }

        private int resolveOrMergeRawBatch(final BatchKind kind,
                                           final RenderPipeline pipeline,
                                           final BlendMode effectiveBlend,
                                           final int stencilRef,
                                           final int @Nullable [] boundTextures,
                                           final int boundTexCount,
                                           final int incomingCount,
                                           final int effectiveMaxCount,
                                           final boolean useMultiTexSlots,
                                           final int maxSlots) {
            if (activeBatchKind != kind || activePipeline == null) {
                return -2;
            }
            if (activePipeline != pipeline) {
                statBreakPipeline++;
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordPipelineBreak(activePipeline, pipeline);
                }
                return -2;
            }
            if (activeBlend == null || !activeBlend.equals(effectiveBlend)) {
                statBreakState++;
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordStateBreak(pipeline, activeBlend, effectiveBlend, false);
                }
                return -2;
            }
            if (activeStencilRef != stencilRef) {
                statBreakState++;
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordStateBreak(pipeline, activeBlend, effectiveBlend, false);
                }
                return -2;
            }
            if (activeBatchAutoMultiTex != useMultiTexSlots) {
                statBreakState++;
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordStateBreak(pipeline, activeBlend, effectiveBlend, true);
                }
                return -2;
            }
            if (batchedInstances + incomingCount > effectiveMaxCount) {
                statBreakCapacity++;
                return -2;
            }
            if (useMultiTexSlots) {
                final int textureId = Objects.requireNonNull(boundTextures)[0];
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
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordTextureBreak(pipeline);
                }
                return -2;
            }
            if (activeTextureCount != boundTexCount) {
                statBreakTexture++;
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordTextureBreak(pipeline);
                }
                return -2;
            }
            if (boundTexCount > 0) {
                final int[] nonNullBoundTextures = Objects.requireNonNull(boundTextures);
                for (int i = 0; i < boundTexCount; i++) {
                    if (activeTextures[i] != nonNullBoundTextures[i]) {
                        statBreakTexture++;
                        if (detailedDiagnosticsEnabled) {
                            diagnostics.recordTextureBreak(pipeline);
                        }
                        return -2;
                    }
                }
            }
            return 0;
        }

        private void startNewRawBatch(final BatchKind kind,
                                      final RenderPipeline pipeline,
                                      final BlendMode effectiveBlend,
                                      final int stencilRef,
                                      final int @Nullable [] boundTextures,
                                      final int boundTexCount,
                                      final boolean autoMultiTex) {
            activeBatchKind = kind;
            activePipeline = pipeline;
            activeBlend = effectiveBlend;
            activeStencilRef = stencilRef;
            activeBatchAutoMultiTex = autoMultiTex;
            pendingSliceCount = 0;
            pendingTotalBytes = 0;
            batchedInstances = 0;
            activeTextureCount = boundTexCount;
            if (boundTexCount > 0 && boundTextures != null) {
                System.arraycopy(boundTextures, 0, activeTextures, 0, boundTexCount);
            }
        }

        private int resolveOrMergeBatch(final RenderPipeline pipeline,
                                        final BlendMode effectiveBlend,
                                        final int stencilRef,
                                        final int textureId,
                                        final int incomingInstances,
                                        final int effectiveMaxInstances,
                                        final int maxSlots,
                                        final boolean multiTexture) {
            if (activeBatchKind != BatchKind.INSTANCED || activePipeline == null) {
                return -2;
            }
            if (activePipeline != pipeline) {
                statBreakPipeline++;
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordPipelineBreak(activePipeline, pipeline);
                }
                return -2;
            }
            if (activeBlend == null || !activeBlend.equals(effectiveBlend)) {
                statBreakState++;
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordStateBreak(pipeline, activeBlend, effectiveBlend, false);
                }
                return -2;
            }
            if (activeStencilRef != stencilRef) {
                statBreakState++;
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordStateBreak(pipeline, activeBlend, effectiveBlend, false);
                }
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
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordTextureBreak(pipeline);
                }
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
            if (detailedDiagnosticsEnabled) {
                diagnostics.recordTextureBreak(pipeline);
            }
            return -2;
        }

        private int startNewBatch(final RenderPipeline pipeline,
                                  final BlendMode effectiveBlend,
                                  final int stencilRef,
                                  final int textureId,
                                  final int maxSlots) {
            activeBatchKind = BatchKind.INSTANCED;
            activePipeline = pipeline;
            activeBlend = effectiveBlend;
            activeStencilRef = stencilRef;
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

        @Override
        public void setDetailedDiagnosticsEnabled(final boolean enabled) {
            if (detailedDiagnosticsEnabled && !enabled) {
                diagnostics.reset();
            }
            detailedDiagnosticsEnabled = enabled;
        }

        @Override
        public FlareReplayDiagnosticsSnapshot drainDiagnostics(final int topLimit) {
            return diagnostics.drainSnapshot(topLimit);
        }

        @Override
        public void resetDiagnostics() {
            diagnostics.reset();
        }

        private void clearActiveBatch() {
            final Throwable releaseFailure = clearActiveBatch(null);
            if (releaseFailure != null) {
                throwRuntimeOrError(releaseFailure);
            }
        }

        private @Nullable Throwable clearActiveBatch(final @Nullable Throwable primaryFailure) {
            resetActiveBatch(primaryFailure, false);
            return resetDeferredDraws(primaryFailure, true);
        }

        private @Nullable Throwable resetActiveBatch(final @Nullable Throwable primaryFailure, final boolean releaseSegments) {
            if (pendingSliceCount > 0) {
                Arrays.fill(pendingPages, 0, pendingSliceCount, null);
                pendingSliceCount = 0;
            }
            activeBatchKind = BatchKind.NONE;
            activePipeline = null;
            activeBlend = null;
            activeStencilRef = -1;
            activeBatchAutoMultiTex = false;
            activeTextureCount = 0;
            pendingTotalBytes = 0;
            batchedInstances = 0;
            return releaseSegments ? releaseRetainedSegments(primaryFailure) : null;
        }

        private @Nullable Throwable resetDeferredDraws(final @Nullable Throwable primaryFailure, final boolean releaseSegments) {
            if (deferredDrawCount > 0) {
                Arrays.fill(deferredKinds, 0, deferredDrawCount, null);
                Arrays.fill(deferredPipelines, 0, deferredDrawCount, null);
                Arrays.fill(deferredBlends, 0, deferredDrawCount, null);
                deferredDrawCount = 0;
            }
            if (deferredTotalSliceCount > 0) {
                Arrays.fill(deferredSlicePages, 0, deferredTotalSliceCount, null);
                deferredTotalSliceCount = 0;
            }
            deferredTexLength = 0;
            deferredTotalBytes = 0;
            deferredAlignment = 1;
            return releaseSegments ? releaseRetainedSegments(primaryFailure) : null;
        }

        private @Nullable Throwable releaseRetainedSegments(final @Nullable Throwable primaryFailure) {
            if (retainedSegments.isEmpty()) {
                return null;
            }
            Throwable firstReleaseFailure = null;
            final int count = retainedSegments.size();
            for (int i = 0; i < count; i++) {
                final CommandSegment segment = retainedSegments.get(i);
                final int activeIdx = findActiveSegmentIndex(segment);
                if (activeIdx >= 0) {
                    // 该段或其父段仍在 executeSegment 调用栈中，后续条目可能继续读取其 dataPage，延迟至对应栈帧退出时释放。
                    activeSegmentRetained[activeIdx] = false;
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

        private void ensureDeferredDrawCapacity(final int required) {
            if (required <= deferredKinds.length) {
                return;
            }
            final int newCap = Math.max(required, deferredKinds.length << 1);
            deferredKinds = Arrays.copyOf(deferredKinds, newCap);
            deferredPipelines = Arrays.copyOf(deferredPipelines, newCap);
            deferredBlends = Arrays.copyOf(deferredBlends, newCap);
            deferredStencilRefs = Arrays.copyOf(deferredStencilRefs, newCap);
            deferredTexStart = Arrays.copyOf(deferredTexStart, newCap);
            deferredTexCount = Arrays.copyOf(deferredTexCount, newCap);
            deferredEbos = Arrays.copyOf(deferredEbos, newCap);
            deferredCounts = Arrays.copyOf(deferredCounts, newCap);
            deferredIndexTypes = Arrays.copyOf(deferredIndexTypes, newCap);
            deferredIndexOffsets = Arrays.copyOf(deferredIndexOffsets, newCap);
            deferredSliceStart = Arrays.copyOf(deferredSliceStart, newCap);
            deferredSliceCount = Arrays.copyOf(deferredSliceCount, newCap);
            deferredDstOffset = Arrays.copyOf(deferredDstOffset, newCap);
            deferredByteLengths = Arrays.copyOf(deferredByteLengths, newCap);
            deferredStrides = Arrays.copyOf(deferredStrides, newCap);
        }

        private void ensureDeferredSliceCapacity(final int required) {
            if (required <= deferredSlicePages.length) {
                return;
            }
            final int newCap = Math.max(required, deferredSlicePages.length << 1);
            deferredSlicePages = Arrays.copyOf(deferredSlicePages, newCap);
            deferredSliceOffsets = Arrays.copyOf(deferredSliceOffsets, newCap);
            deferredSliceLengths = Arrays.copyOf(deferredSliceLengths, newCap);
            deferredSliceSlots = Arrays.copyOf(deferredSliceSlots, newCap);
        }

        private final class RenderPassScopeImpl implements RenderPassScope {

            private static final int HIGH_SLOT_COUNT = RenderPipelineDescriptor.MAX_PIPELINE_TEXTURE_SLOTS - GlStateTracker.MAX_TRACKED_TEX_UNITS;

            private final RenderPassDescriptor descriptor;
            private final RenderTarget         target;

            private boolean open = true;

            private int currentProgramId = -1;

            private boolean fboChanged;
            private int     prevDrawFbo;

            private boolean     viewportModified;
            private final int[] prevViewport = new int[4];

            private boolean     depthDisabled;
            private boolean     scissorModified;
            private boolean     prevScissorEnabled;
            private boolean     scissorBoxSaved;
            private final int[] prevScissorBox = new int[4];
            private boolean     cullDisabled;

            private boolean       clearColorModified;
            private final float[] prevClearColor = new float[4];

            private boolean colorMaskModified;

            private boolean stencilStateSaved;
            private int     prevStencilWriteMask;
            private int     prevStencilFunc;
            private int     prevStencilRef;
            private int     prevStencilValueMask;
            private int     prevStencilFail;
            private int     prevStencilDepthFail;
            private int     prevStencilPass;
            private int     prevStencilBackWriteMask;
            private int     prevStencilBackFunc;
            private int     prevStencilBackRef;
            private int     prevStencilBackValueMask;
            private int     prevStencilBackFail;
            private int     prevStencilBackDepthFail;
            private int     prevStencilBackPass;
            private int     prevClearStencil;

            private boolean ssboSaved;
            private int     prevGenericSsbo;
            private int[]   touchedSsboSlots = new int[4];
            private int     touchedSsboSlotCount;

            private final int[] boundHighSlots = new int[HIGH_SLOT_COUNT];
            private int         maxTouchedHighSlot;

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

                    prevScissorEnabled = resolveLegacyScissorEnabled();
                    if (descriptor.scissorEnabled()) {
                        backend.getIntegerv(GL11.GL_SCISSOR_BOX, prevScissorBox);
                        scissorBoxSaved = true;
                        scissorModified = true;
                        if (!prevScissorEnabled) {
                            backend.enable(GL11.GL_SCISSOR_TEST);
                            stateTracker.onLegacyScissorEnabled(true);
                        }
                        backend.scissor(
                                descriptor.scissorX(),
                                descriptor.scissorY(),
                                descriptor.scissorWidth(),
                                descriptor.scissorHeight()
                        );
                    } else if (prevScissorEnabled) {
                        scissorModified = true;
                        backend.disable(GL11.GL_SCISSOR_TEST);
                        stateTracker.onLegacyScissorEnabled(false);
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
                invalidateDynamicStencilState();
                saveStencilStateIfNeeded();
                backend.stencilMask(0xFF);
                backend.clearStencil(value);
                stateTracker.onLegacyClearStencil(value);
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
                prevClearStencil = resolveLegacyClearStencil();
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
                recordPipelineBreakIfSwitched(pipeline);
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
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordDraw(pipeline, slice.byteLength());
                    diagnostics.recordBatch(pipeline);
                }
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
                recordPipelineBreakIfSwitched(pipeline);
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
                if (detailedDiagnosticsEnabled) {
                    diagnostics.recordDraw(pipeline, slice.byteLength());
                    diagnostics.recordBatch(pipeline);
                }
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
                    invalidateDynamicStencilState();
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
                    stateTracker.onLegacyClearStencil(prevClearStencil);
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
                    stateTracker.onLegacyScissorEnabled(prevScissorEnabled);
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

    private boolean resolveLegacyScissorEnabled() {
        if (stateTracker.isLegacyScissorEnabledKnown()) {
            return stateTracker.isLegacyScissorEnabled();
        }
        final boolean enabled = backend.isEnabled(GL11.GL_SCISSOR_TEST);
        stateTracker.onLegacyScissorEnabled(enabled);
        return enabled;
    }

    private int resolveLegacyClearStencil() {
        if (stateTracker.isLegacyClearStencilKnown()) {
            return stateTracker.legacyClearStencil();
        }
        final int value = backend.getInteger(GL11.GL_STENCIL_CLEAR_VALUE);
        stateTracker.onLegacyClearStencil(value);
        return value;
    }

}

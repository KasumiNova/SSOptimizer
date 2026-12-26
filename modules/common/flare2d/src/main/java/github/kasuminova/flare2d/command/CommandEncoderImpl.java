package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.state.BlendMode;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Objects;

final class CommandEncoderImpl implements CommandEncoder {
    private static final byte KIND_DRAW = 1;
    private static final byte KIND_LEGACY = 2;
    private static final int INITIAL_ENTRY_CAPACITY = 64;
    private static final int INITIAL_DATA_CAPACITY = 4096;

    private byte[] entryKinds = new byte[INITIAL_ENTRY_CAPACITY];
    private RenderPipeline[] pipelines = new RenderPipeline[INITIAL_ENTRY_CAPACITY];
    private BlendMode[] blendOverrides = new BlendMode[INITIAL_ENTRY_CAPACITY];
    private int[] textureIds = new int[INITIAL_ENTRY_CAPACITY];
    private int[] dataOffsets = new int[INITIAL_ENTRY_CAPACITY];
    private int[] dataLengths = new int[INITIAL_ENTRY_CAPACITY];
    private int[] instanceCounts = new int[INITIAL_ENTRY_CAPACITY];
    private Runnable[] legacyActions = new Runnable[INITIAL_ENTRY_CAPACITY];

    private ByteBuffer dataPage = ByteBuffer.allocateDirect(INITIAL_DATA_CAPACITY).order(ByteOrder.nativeOrder());
    private int dataBytes;
    private int entryCount;
    private boolean sealed;
    private SealedSegment currentSegment;

    @Override
    public void drawInstanced(final RenderPipeline pipeline,
                              final BlendMode blendOverride,
                              final int textureId,
                              final int instanceCount,
                              final InstanceWriter writer) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(writer, "writer");
        if (instanceCount < 0) {
            throw new IllegalArgumentException("instanceCount 不能为负数: " + instanceCount);
        }
        if (instanceCount == 0) {
            return;
        }
        final RenderPipelineDescriptor desc = validateBlendAndDescriptor(pipeline, blendOverride);
        final long expectedLong = (long) instanceCount * desc.vertexLayout().strideBytes();
        if (expectedLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("实例字节总数超出单页上限: " + expectedLong);
        }
        final int byteLength = (int) expectedLong;

        ensureEntryCapacity(entryCount + 1);
        ensureDataCapacity(dataBytes + byteLength);
        final int writeOffset = dataBytes;
        writer.write(dataPage, writeOffset);

        appendDrawEntry(pipeline, blendOverride, textureId, writeOffset, byteLength, instanceCount);
    }

    @Override
    public void drawInstanced(final RenderPipeline pipeline,
                              final BlendMode blendOverride,
                              final int textureId,
                              final byte[] instanceData,
                              final int offset,
                              final int byteLength,
                              final int instanceCount) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(instanceData, "instanceData");
        if (instanceCount < 0) {
            throw new IllegalArgumentException("instanceCount 不能为负数: " + instanceCount);
        }
        if (offset < 0 || byteLength < 0 || offset > instanceData.length - byteLength) {
            throw new IndexOutOfBoundsException(
                    "offset=" + offset + ", byteLength=" + byteLength + ", instanceData.length=" + instanceData.length
            );
        }
        if (instanceCount == 0 && byteLength == 0) {
            return;
        }
        final RenderPipelineDescriptor desc = validateBlendAndDescriptor(pipeline, blendOverride);
        final long expectedBytes = (long) instanceCount * desc.vertexLayout().strideBytes();
        if (expectedBytes != byteLength) {
            throw new IllegalArgumentException(
                    "实例字节长度与顶点步长不匹配: byteLength=" + byteLength
                            + ", instanceCount=" + instanceCount
                            + ", strideBytes=" + desc.vertexLayout().strideBytes()
            );
        }

        ensureEntryCapacity(entryCount + 1);
        ensureDataCapacity(dataBytes + byteLength);
        final int writeOffset = dataBytes;
        dataPage.put(writeOffset, instanceData, offset, byteLength);

        appendDrawEntry(pipeline, blendOverride, textureId, writeOffset, byteLength, instanceCount);
    }

    @Override
    public void recordLegacy(final Runnable legacyAction) {
        ensureWritable();
        Objects.requireNonNull(legacyAction, "legacyAction");
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        entryKinds[idx] = KIND_LEGACY;
        pipelines[idx] = null;
        blendOverrides[idx] = null;
        textureIds[idx] = 0;
        dataOffsets[idx] = 0;
        dataLengths[idx] = 0;
        instanceCounts[idx] = 0;
        legacyActions[idx] = legacyAction;
    }

    @Override
    public boolean isEmpty() {
        return entryCount == 0;
    }

    @Override
    public int entryCount() {
        return entryCount;
    }

    @Override
    public boolean isSealed() {
        return sealed;
    }

    @Override
    public CommandSegment seal() {
        if (!sealed) {
            sealed = true;
            currentSegment = new SealedSegment(entryCount);
        }
        return currentSegment;
    }

    @Override
    public void reset() {
        if (entryCount > 0) {
            Arrays.fill(pipelines, 0, entryCount, null);
            Arrays.fill(blendOverrides, 0, entryCount, null);
            Arrays.fill(legacyActions, 0, entryCount, null);
            entryCount = 0;
        }
        dataBytes = 0;
        sealed = false;
        currentSegment = null;
    }

    private RenderPipelineDescriptor validateBlendAndDescriptor(final RenderPipeline pipeline,
                                                                final BlendMode blendOverride) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        if (blendOverride != null && !desc.dynamicBlend() && !blendOverride.equals(desc.blendMode())) {
            throw new IllegalArgumentException("管线未启用 dynamicBlend，不允许覆盖混合模式: " + desc.name());
        }
        return desc;
    }

    private void appendDrawEntry(final RenderPipeline pipeline,
                                 final BlendMode blendOverride,
                                 final int textureId,
                                 final int writeOffset,
                                 final int byteLength,
                                 final int instanceCount) {
        final int idx = entryCount++;
        entryKinds[idx] = KIND_DRAW;
        pipelines[idx] = pipeline;
        blendOverrides[idx] = blendOverride;
        textureIds[idx] = textureId;
        dataOffsets[idx] = writeOffset;
        dataLengths[idx] = byteLength;
        instanceCounts[idx] = instanceCount;
        legacyActions[idx] = null;
        dataBytes += byteLength;
    }

    private void ensureWritable() {
        if (sealed) {
            throw new IllegalStateException("CommandEncoder 已封口，禁止继续写入，请先调用 reset()");
        }
    }

    private void ensureEntryCapacity(final int required) {
        if (required <= entryKinds.length) {
            return;
        }
        final int newCap = Math.max(required, entryKinds.length << 1);
        entryKinds = Arrays.copyOf(entryKinds, newCap);
        pipelines = Arrays.copyOf(pipelines, newCap);
        blendOverrides = Arrays.copyOf(blendOverrides, newCap);
        textureIds = Arrays.copyOf(textureIds, newCap);
        dataOffsets = Arrays.copyOf(dataOffsets, newCap);
        dataLengths = Arrays.copyOf(dataLengths, newCap);
        instanceCounts = Arrays.copyOf(instanceCounts, newCap);
        legacyActions = Arrays.copyOf(legacyActions, newCap);
    }

    private void ensureDataCapacity(final int required) {
        if (required <= dataPage.capacity()) {
            return;
        }
        int newCap = dataPage.capacity();
        while (newCap < required) {
            final int next = newCap << 1;
            newCap = next > newCap ? next : required;
        }
        final ByteBuffer grown = ByteBuffer.allocateDirect(newCap).order(ByteOrder.nativeOrder());
        if (dataBytes > 0) {
            grown.put(0, dataPage, 0, dataBytes);
        }
        dataPage = grown;
    }

    private final class SealedSegment implements CommandSegment {
        private final int count;

        SealedSegment(final int count) {
            this.count = count;
        }

        @Override
        public boolean isEmpty() {
            return count == 0;
        }

        @Override
        public int entryCount() {
            return count;
        }

        @Override
        public void replay(final CommandSink sink) {
            Objects.requireNonNull(sink, "sink");
            for (int i = 0; i < count; i++) {
                if (entryKinds[i] == KIND_DRAW) {
                    sink.onDrawInstanced(
                            pipelines[i],
                            blendOverrides[i],
                            textureIds[i],
                            dataPage,
                            dataOffsets[i],
                            dataLengths[i],
                            instanceCounts[i]
                    );
                } else {
                    sink.onLegacy(legacyActions[i]);
                }
            }
        }
    }
}

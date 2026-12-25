package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.state.BlendMode;

import java.util.Arrays;
import java.util.Objects;

final class CommandListImpl implements CommandList {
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

    private byte[] instanceBuffer = new byte[INITIAL_DATA_CAPACITY];
    private int instanceBytes;
    private int entryCount;

    @Override
    public void drawInstanced(final RenderPipeline pipeline,
                              final BlendMode blendOverride,
                              final int textureId,
                              final byte[] instanceData,
                              final int offset,
                              final int byteLength,
                              final int instanceCount) {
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
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        final long expectedBytes = (long) instanceCount * desc.vertexLayout().strideBytes();
        if (expectedBytes != byteLength) {
            throw new IllegalArgumentException(
                    "实例字节长度与顶点步长不匹配: byteLength=" + byteLength
                            + ", instanceCount=" + instanceCount
                            + ", strideBytes=" + desc.vertexLayout().strideBytes()
            );
        }
        if (blendOverride != null && !desc.dynamicBlend() && !blendOverride.equals(desc.blendMode())) {
            throw new IllegalArgumentException("管线未启用 dynamicBlend，不允许覆盖混合模式: " + desc.name());
        }

        ensureEntryCapacity(entryCount + 1);
        ensureDataCapacity(instanceBytes + byteLength);

        System.arraycopy(instanceData, offset, instanceBuffer, instanceBytes, byteLength);
        final int idx = entryCount++;
        entryKinds[idx] = KIND_DRAW;
        pipelines[idx] = pipeline;
        blendOverrides[idx] = blendOverride;
        textureIds[idx] = textureId;
        dataOffsets[idx] = instanceBytes;
        dataLengths[idx] = byteLength;
        instanceCounts[idx] = instanceCount;
        legacyActions[idx] = null;
        instanceBytes += byteLength;
    }

    @Override
    public void recordLegacy(final Runnable legacyAction) {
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
    public void reset() {
        if (entryCount > 0) {
            Arrays.fill(pipelines, 0, entryCount, null);
            Arrays.fill(blendOverrides, 0, entryCount, null);
            Arrays.fill(legacyActions, 0, entryCount, null);
            entryCount = 0;
        }
        instanceBytes = 0;
    }

    @Override
    public void replay(final CommandSink sink) {
        Objects.requireNonNull(sink, "sink");
        for (int i = 0; i < entryCount; i++) {
            if (entryKinds[i] == KIND_DRAW) {
                sink.onDrawInstanced(
                        pipelines[i],
                        blendOverrides[i],
                        textureIds[i],
                        instanceBuffer,
                        dataOffsets[i],
                        dataLengths[i],
                        instanceCounts[i]
                );
            } else {
                sink.onLegacy(legacyActions[i]);
            }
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
        if (required <= instanceBuffer.length) {
            return;
        }
        int newCap = instanceBuffer.length;
        while (newCap < required) {
            final int next = newCap << 1;
            newCap = next > newCap ? next : required;
        }
        instanceBuffer = Arrays.copyOf(instanceBuffer, newCap);
    }
}

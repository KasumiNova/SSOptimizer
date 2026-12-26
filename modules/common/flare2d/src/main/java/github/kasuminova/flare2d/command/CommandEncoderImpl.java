package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.state.BlendMode;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

final class CommandEncoderImpl implements CommandEncoder {
    private static final byte KIND_DRAW_INSTANCED = 1;
    private static final byte KIND_LEGACY = 2;
    private static final byte KIND_BEGIN_PASS = 3;
    private static final byte KIND_END_PASS = 4;
    private static final byte KIND_DRAW_ARRAYS = 5;
    private static final byte KIND_DRAW_INDEXED = 6;
    private static final byte KIND_UPLOAD_BUFFER = 7;
    private static final byte KIND_COPY_BUFFER = 8;
    private static final byte KIND_READ_PIXELS = 9;
    private static final int INITIAL_ENTRY_CAPACITY = 64;
    private static final int INITIAL_DATA_CAPACITY = 4096;

    private byte[] entryKinds = new byte[INITIAL_ENTRY_CAPACITY];
    private RenderPipeline[] pipelines = new RenderPipeline[INITIAL_ENTRY_CAPACITY];
    private BlendMode[] blendOverrides = new BlendMode[INITIAL_ENTRY_CAPACITY];
    private int[] intArg0 = new int[INITIAL_ENTRY_CAPACITY];
    private int[] intArg1 = new int[INITIAL_ENTRY_CAPACITY];
    private int[] intArg2 = new int[INITIAL_ENTRY_CAPACITY];
    private int[] intArg3 = new int[INITIAL_ENTRY_CAPACITY];
    private int[] intArg4 = new int[INITIAL_ENTRY_CAPACITY];
    private int[] intArg5 = new int[INITIAL_ENTRY_CAPACITY];
    private long[] longArg0 = new long[INITIAL_ENTRY_CAPACITY];
    private long[] longArg1 = new long[INITIAL_ENTRY_CAPACITY];
    private long[] longArg2 = new long[INITIAL_ENTRY_CAPACITY];
    private Object[] objArgs = new Object[INITIAL_ENTRY_CAPACITY];

    private ByteBuffer dataPage = ByteBuffer.allocateDirect(INITIAL_DATA_CAPACITY).order(ByteOrder.nativeOrder());
    private int dataBytes;
    private int entryCount;
    private boolean hasLegacyActions;
    private boolean inRenderPass;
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
        ensureDataCapacityForAppend(byteLength);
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
        ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        dataPage.put(writeOffset, instanceData, offset, byteLength);

        appendDrawEntry(pipeline, blendOverride, textureId, writeOffset, byteLength, instanceCount);
    }

    @Override
    public void beginRenderPass(final RenderPassDescriptor descriptor) {
        ensureWritable();
        Objects.requireNonNull(descriptor, "descriptor");
        if (inRenderPass) {
            throw new IllegalStateException("RenderPass 不允许嵌套开启，请先调用 endRenderPass()");
        }
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        clearEntrySlot(idx);
        entryKinds[idx] = KIND_BEGIN_PASS;
        objArgs[idx] = descriptor;
        inRenderPass = true;
    }

    @Override
    public void endRenderPass() {
        ensureWritable();
        if (!inRenderPass) {
            throw new IllegalStateException("当前没有已开启的 RenderPass，无法调用 endRenderPass()");
        }
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        clearEntrySlot(idx);
        entryKinds[idx] = KIND_END_PASS;
        inRenderPass = false;
    }

    @Override
    public boolean isInRenderPass() {
        return inRenderPass;
    }

    @Override
    public void drawArrays(final RenderPipeline pipeline,
                           final BlendMode blendOverride,
                           final int textureId,
                           final int vertexCount,
                           final InstanceWriter writer) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(writer, "writer");
        if (vertexCount < 0) {
            throw new IllegalArgumentException("vertexCount 不能为负数: " + vertexCount);
        }
        if (vertexCount == 0) {
            return;
        }
        final RenderPipelineDescriptor desc = validateBlendAndDescriptor(pipeline, blendOverride);
        final long expectedLong = (long) vertexCount * desc.vertexLayout().strideBytes();
        if (expectedLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("顶点字节总数超出单页上限: " + expectedLong);
        }
        final int byteLength = (int) expectedLong;

        ensureEntryCapacity(entryCount + 1);
        ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(dataPage, writeOffset);

        final int idx = entryCount++;
        clearEntrySlot(idx);
        entryKinds[idx] = KIND_DRAW_ARRAYS;
        pipelines[idx] = pipeline;
        blendOverrides[idx] = blendOverride;
        intArg0[idx] = textureId;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = vertexCount;
        dataBytes += byteLength;
    }

    @Override
    public void drawIndexed(final RenderPipeline pipeline,
                            final BlendMode blendOverride,
                            final int textureId,
                            final int elementBufferId,
                            final int indexCount,
                            final int indexType,
                            final long indicesOffset,
                            final int vertexCount,
                            final InstanceWriter writer) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(writer, "writer");
        if (elementBufferId <= 0) {
            throw new IllegalArgumentException("elementBufferId 必须为正整数: " + elementBufferId);
        }
        if (indexCount < 0 || vertexCount < 0 || indicesOffset < 0L) {
            throw new IllegalArgumentException(
                    "drawIndexed 参数不能为负数: indexCount=" + indexCount
                            + ", vertexCount=" + vertexCount + ", indicesOffset=" + indicesOffset
            );
        }
        if (indexCount == 0 || vertexCount == 0) {
            return;
        }
        final RenderPipelineDescriptor desc = validateBlendAndDescriptor(pipeline, blendOverride);
        final long expectedLong = (long) vertexCount * desc.vertexLayout().strideBytes();
        if (expectedLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("顶点字节总数超出单页上限: " + expectedLong);
        }
        final int byteLength = (int) expectedLong;

        ensureEntryCapacity(entryCount + 1);
        ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(dataPage, writeOffset);

        final int idx = entryCount++;
        clearEntrySlot(idx);
        entryKinds[idx] = KIND_DRAW_INDEXED;
        pipelines[idx] = pipeline;
        blendOverrides[idx] = blendOverride;
        intArg0[idx] = textureId;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = vertexCount;
        intArg4[idx] = elementBufferId;
        intArg5[idx] = indexCount;
        longArg0[idx] = indexType;
        longArg1[idx] = indicesOffset;
        dataBytes += byteLength;
    }

    @Override
    public void uploadBuffer(final int target,
                             final int bufferId,
                             final long dstOffset,
                             final int byteLength,
                             final InstanceWriter writer) {
        ensureWritable();
        Objects.requireNonNull(writer, "writer");
        if (bufferId <= 0) {
            throw new IllegalArgumentException("bufferId 必须为正整数: " + bufferId);
        }
        if (dstOffset < 0L || byteLength < 0) {
            throw new IllegalArgumentException("dstOffset 与 byteLength 不能为负数: dstOffset=" + dstOffset + ", byteLength=" + byteLength);
        }
        if (byteLength == 0) {
            return;
        }
        ensureEntryCapacity(entryCount + 1);
        ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(dataPage, writeOffset);

        final int idx = entryCount++;
        clearEntrySlot(idx);
        entryKinds[idx] = KIND_UPLOAD_BUFFER;
        intArg0[idx] = target;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = bufferId;
        longArg0[idx] = dstOffset;
        dataBytes += byteLength;
    }

    @Override
    public void copyBuffer(final int srcBufferId,
                           final long srcOffset,
                           final int dstBufferId,
                           final long dstOffset,
                           final long byteLength) {
        ensureWritable();
        if (srcBufferId <= 0 || dstBufferId <= 0) {
            throw new IllegalArgumentException("缓冲 ID 必须为正整数: src=" + srcBufferId + ", dst=" + dstBufferId);
        }
        if (srcOffset < 0L || dstOffset < 0L || byteLength < 0L) {
            throw new IllegalArgumentException("copyBuffer 偏移或长度不能为负数");
        }
        if (byteLength == 0L) {
            return;
        }
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        clearEntrySlot(idx);
        entryKinds[idx] = KIND_COPY_BUFFER;
        intArg0[idx] = srcBufferId;
        intArg1[idx] = dstBufferId;
        longArg0[idx] = srcOffset;
        longArg1[idx] = dstOffset;
        longArg2[idx] = byteLength;
    }

    @Override
    public void readPixels(final int x,
                           final int y,
                           final int width,
                           final int height,
                           final int format,
                           final int type,
                           final ByteBuffer dst) {
        ensureWritable();
        Objects.requireNonNull(dst, "dst");
        if (!dst.isDirect()) {
            throw new IllegalArgumentException("readPixels 目标 ByteBuffer 必须为直接缓冲区");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("readPixels 区域尺寸必须为正整数: " + width + "x" + height);
        }
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        clearEntrySlot(idx);
        entryKinds[idx] = KIND_READ_PIXELS;
        intArg0[idx] = x;
        intArg1[idx] = y;
        intArg2[idx] = width;
        intArg3[idx] = height;
        intArg4[idx] = format;
        intArg5[idx] = type;
        objArgs[idx] = dst;
    }

    @Override
    public void recordLegacy(final Runnable legacyAction) {
        ensureWritable();
        Objects.requireNonNull(legacyAction, "legacyAction");
        if (inRenderPass) {
            throw new IllegalStateException("禁止在开放的 RenderPass 内录制兼容域动作");
        }
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        clearEntrySlot(idx);
        entryKinds[idx] = KIND_LEGACY;
        objArgs[idx] = legacyAction;
        hasLegacyActions = true;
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
            return sealInternal(null);
        }
        return currentSegment;
    }

    @Override
    public CommandSegment seal(final Runnable onRelease) {
        if (sealed) {
            throw new IllegalStateException("CommandEncoder 已封口，禁止重复绑定释放回调，请先调用 reset()");
        }
        return sealInternal(onRelease);
    }

    private CommandSegment sealInternal(final Runnable onRelease) {
        if (inRenderPass) {
            throw new IllegalStateException("存在未关闭的 RenderPass，封口前必须调用 endRenderPass()");
        }
        sealed = true;
        currentSegment = new SealedSegment(entryCount, hasLegacyActions, onRelease);
        return currentSegment;
    }

    @Override
    public void reset() {
        if (currentSegment != null) {
            currentSegment.invalidated = true;
        }
        if (entryCount > 0) {
            Arrays.fill(pipelines, 0, entryCount, null);
            Arrays.fill(blendOverrides, 0, entryCount, null);
            Arrays.fill(objArgs, 0, entryCount, null);
            entryCount = 0;
        }
        dataBytes = 0;
        hasLegacyActions = false;
        inRenderPass = false;
        sealed = false;
        currentSegment = null;
    }

    private void clearEntrySlot(final int idx) {
        pipelines[idx] = null;
        blendOverrides[idx] = null;
        intArg0[idx] = 0;
        intArg1[idx] = 0;
        intArg2[idx] = 0;
        intArg3[idx] = 0;
        intArg4[idx] = 0;
        intArg5[idx] = 0;
        longArg0[idx] = 0L;
        longArg1[idx] = 0L;
        longArg2[idx] = 0L;
        objArgs[idx] = null;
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
        clearEntrySlot(idx);
        entryKinds[idx] = KIND_DRAW_INSTANCED;
        pipelines[idx] = pipeline;
        blendOverrides[idx] = blendOverride;
        intArg0[idx] = textureId;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = instanceCount;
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
        intArg0 = Arrays.copyOf(intArg0, newCap);
        intArg1 = Arrays.copyOf(intArg1, newCap);
        intArg2 = Arrays.copyOf(intArg2, newCap);
        intArg3 = Arrays.copyOf(intArg3, newCap);
        intArg4 = Arrays.copyOf(intArg4, newCap);
        intArg5 = Arrays.copyOf(intArg5, newCap);
        longArg0 = Arrays.copyOf(longArg0, newCap);
        longArg1 = Arrays.copyOf(longArg1, newCap);
        longArg2 = Arrays.copyOf(longArg2, newCap);
        objArgs = Arrays.copyOf(objArgs, newCap);
    }

    private void ensureDataCapacityForAppend(final int byteLength) {
        final long requiredLong = (long) dataBytes + byteLength;
        if (requiredLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("数据页累计字节数超出上限: " + requiredLong);
        }
        ensureDataCapacity((int) requiredLong);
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
        private final boolean legacyActionsPresent;
        private final Runnable onRelease;
        private final AtomicBoolean released = new AtomicBoolean();
        private volatile boolean invalidated;

        SealedSegment(final int count, final boolean legacyActionsPresent, final Runnable onRelease) {
            this.count = count;
            this.legacyActionsPresent = legacyActionsPresent;
            this.onRelease = onRelease;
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
        public boolean containsLegacyActions() {
            return legacyActionsPresent;
        }

        @Override
        public void release() {
            if (released.compareAndSet(false, true) && onRelease != null) {
                onRelease.run();
            }
        }

        @Override
        public void replay(final CommandSink sink) {
            Objects.requireNonNull(sink, "sink");
            if (invalidated) {
                throw new IllegalStateException("CommandEncoder 已重置，旧 CommandSegment 已失效，禁止继续回放");
            }
            if (onRelease != null && released.get()) {
                throw new IllegalStateException("CommandSegment 已释放，禁止继续回放");
            }
            for (int i = 0; i < count; i++) {
                switch (entryKinds[i]) {
                    case KIND_DRAW_INSTANCED -> sink.onDrawInstanced(
                            pipelines[i],
                            blendOverrides[i],
                            intArg0[i],
                            dataPage,
                            intArg1[i],
                            intArg2[i],
                            intArg3[i]
                    );
                    case KIND_LEGACY -> sink.onLegacy((Runnable) objArgs[i]);
                    case KIND_BEGIN_PASS -> sink.onBeginRenderPass((RenderPassDescriptor) objArgs[i]);
                    case KIND_END_PASS -> sink.onEndRenderPass();
                    case KIND_DRAW_ARRAYS -> sink.onDrawArrays(
                            pipelines[i],
                            blendOverrides[i],
                            intArg0[i],
                            dataPage,
                            intArg1[i],
                            intArg2[i],
                            intArg3[i]
                    );
                    case KIND_DRAW_INDEXED -> sink.onDrawIndexed(
                            pipelines[i],
                            blendOverrides[i],
                            intArg0[i],
                            intArg4[i],
                            intArg5[i],
                            (int) longArg0[i],
                            longArg1[i],
                            dataPage,
                            intArg1[i],
                            intArg2[i],
                            intArg3[i]
                    );
                    case KIND_UPLOAD_BUFFER -> sink.onUploadBuffer(
                            intArg0[i],
                            intArg3[i],
                            longArg0[i],
                            dataPage,
                            intArg1[i],
                            intArg2[i]
                    );
                    case KIND_COPY_BUFFER -> sink.onCopyBuffer(
                            intArg0[i],
                            longArg0[i],
                            intArg1[i],
                            longArg1[i],
                            longArg2[i]
                    );
                    case KIND_READ_PIXELS -> sink.onReadPixels(
                            intArg0[i],
                            intArg1[i],
                            intArg2[i],
                            intArg3[i],
                            intArg4[i],
                            intArg5[i],
                            (ByteBuffer) objArgs[i]
                    );
                    default -> throw new IllegalStateException("未知的命令条目类型: " + entryKinds[i]);
                }
            }
        }
    }
}

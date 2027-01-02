package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pipeline.PrimitiveTopology;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.util.math.MathBits;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

final class CommandEncoderImpl implements CommandEncoder, PoolOwnedEncoder {

    private static final System.Logger LOGGER = System.getLogger(CommandEncoderImpl.class.getName());
    private static final VarHandle     SEALED_SEGMENT_RELEASED;
    static {
        try {
            SEALED_SEGMENT_RELEASED = MethodHandles.lookup()
                    .findVarHandle(SealedSegment.class, "released", int.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    // sso-audit:ignore-field-alignment
    private static final byte KIND_DRAW_INSTANCED       = 1;
    private static final byte KIND_LEGACY               = 2;
    private static final byte KIND_BEGIN_PASS           = 3;
    private static final byte KIND_END_PASS             = 4;
    private static final byte KIND_DRAW_ARRAYS          = 5;
    private static final byte KIND_DRAW_INDEXED         = 6;
    private static final byte KIND_UPLOAD_BUFFER        = 7;
    private static final byte KIND_COPY_BUFFER          = 8;
    private static final byte KIND_READ_PIXELS          = 9;
    private static final byte KIND_DRAW_QUADS           = 10;
    private static final byte KIND_DRAW_INSTANCED_MULTI = 11;
    private static final byte KIND_DRAW_ARRAYS_MULTI    = 12;
    private static final byte KIND_DRAW_INDEXED_MULTI   = 13;
    private static final byte KIND_UNIFORM_4F           = 14;
    private static final byte KIND_EXTERNAL             = 15;
    private static final byte KIND_CHILD_SEGMENT        = 16;
    private static final byte KIND_UNIFORM_1F           = 17;
    private static final byte KIND_UNIFORM_2F           = 18;
    private static final byte KIND_UNIFORM_MAT4F        = 19;
    private static final byte KIND_NEXT_STENCIL_REF     = 20;
    private static final byte KIND_DEFERRED_LEGACY_EXIT = 21;

    private static final int INITIAL_ENTRY_CAPACITY = 64;
    private static final int INITIAL_DATA_CAPACITY  = 4096;
    private static final int INITIAL_TEX_CAPACITY   = 16;

    /**
     * 尾部合批上限：与共享 16 位静态 Quad 索引缓冲上限对齐，避免合并后回放时再二次拆批。
     */
    private static final int MAX_COALESCED_QUADS = 16383;

    private static final int MAX_COALESCED_TRIANGLE_VERTICES = 65532;

    private static final int GL_TRIANGLES_MODE = PrimitiveTopology.TRIANGLES.glMode();

    private final int initialDataCapacity;

    private byte[] entryKinds;

    private @Nullable RenderPipeline[] pipelines;
    // 以下稀有列按需懒分配：99% 的绘制编码器只使用单纹理 drawQuads/drawInstanced，
    // 从不触碰混合覆盖、intArg4/5、longArg* 与引用列，避免构造与扩容时的无效分配及 ZGC 引用屏障。
    private @Nullable BlendMode @Nullable [] blendOverrides;

    private int[] intArg0;
    private int[] intArg1;
    private int[] intArg2;
    private int[] intArg3;

    private int @Nullable []  intArg4;
    private int @Nullable []  intArg5;
    private long @Nullable [] longArg0;
    private long @Nullable [] longArg1;
    private long @Nullable [] longArg2;

    private @Nullable Object @Nullable [] objArgs;
    private @Nullable Object @Nullable [] auxObjArgs;

    private int @Nullable [] texIds;
    private int @Nullable [] replayTexScratch;

    private int texCountUsed;

    /**
     * 按需懒分配的 CPU 堆内数据页，避免命令编码器持有堆外直接内存导致池溢出或延迟回收堆积。
     */
    private @Nullable ByteBuffer dataPage;

    private int dataBytes;
    private int entryCount;

    private byte lastCoalesceKind;
    private int  lastCoalesceTextureId;

    private @Nullable RenderPipeline lastCoalescePipeline;
    private @Nullable BlendMode      lastCoalesceBlend;

    private boolean hasPipelineEntries;
    private boolean hasBlendEntries;
    private boolean hasObjArgEntries;
    private boolean hasAuxObjArgEntries;
    private boolean hasLegacyActions;
    private boolean hasExternalEntries;

    private boolean inRenderPass;
    private boolean sealed;

    private @Nullable SealedSegment currentSegment;

    private final AtomicReference<@Nullable Object> poolOwner = new AtomicReference<>();

    private @Nullable Object   cachedReleasePool;
    private @Nullable Runnable cachedReleaseCallback;

    CommandEncoderImpl() {
        this(INITIAL_ENTRY_CAPACITY, INITIAL_DATA_CAPACITY);
    }

    CommandEncoderImpl(final int initialEntryCapacity, final int initialDataCapacity) {
        if (initialEntryCapacity < 1) {
            throw new IllegalArgumentException("initialEntryCapacity 必须为正整数: " + initialEntryCapacity);
        }
        if (initialDataCapacity < 0) {
            throw new IllegalArgumentException("initialDataCapacity 不能为负数: " + initialDataCapacity);
        }
        this.initialDataCapacity = initialDataCapacity;
        this.entryKinds = new byte[initialEntryCapacity];
        this.pipelines = new @Nullable RenderPipeline[initialEntryCapacity];
        this.intArg0 = new int[initialEntryCapacity];
        this.intArg1 = new int[initialEntryCapacity];
        this.intArg2 = new int[initialEntryCapacity];
        this.intArg3 = new int[initialEntryCapacity];
    }

    @Override
    public void drawInstanced(final RenderPipeline pipeline,
                              final @Nullable BlendMode blendOverride,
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
        final int byteLength = computeByteLength(instanceCount, desc.vertexLayout().strideBytes());

        ensureEntryCapacity(entryCount + 1);
        final ByteBuffer page = ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(page, writeOffset);

        appendDrawEntry(pipeline, blendOverride, textureId, writeOffset, byteLength, instanceCount);
    }

    @Override
    public void drawInstanced(final RenderPipeline pipeline,
                              final @Nullable BlendMode blendOverride,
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
                    "offset=" + offset + ", byteLength=" + byteLength + ", instanceData.length=" + instanceData.length);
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
                            + ", strideBytes=" + desc.vertexLayout().strideBytes());
        }

        ensureEntryCapacity(entryCount + 1);
        final ByteBuffer page = ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        page.put(writeOffset, instanceData, offset, byteLength);

        appendDrawEntry(pipeline, blendOverride, textureId, writeOffset, byteLength, instanceCount);
    }

    @Override
    public void drawInstanced(final RenderPipeline pipeline,
                              final @Nullable BlendMode blendOverride,
                              final int @Nullable [] textures,
                              final int textureCount,
                              final int instanceCount,
                              final InstanceWriter writer) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(writer, "writer");
        validateTextures(textures, textureCount);
        if (instanceCount < 0) {
            throw new IllegalArgumentException("instanceCount 不能为负数: " + instanceCount);
        }
        if (instanceCount == 0) {
            return;
        }
        final RenderPipelineDescriptor desc = validateBlendAndDescriptor(pipeline, blendOverride);
        final int byteLength = computeByteLength(instanceCount, desc.vertexLayout().strideBytes());

        ensureEntryCapacity(entryCount + 1);
        final ByteBuffer page = ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(page, writeOffset);
        final int texStart = appendTextures(textures, textureCount);

        final int idx = entryCount++;
        entryKinds[idx] = KIND_DRAW_INSTANCED_MULTI;
        pipelines[idx] = pipeline;
        if (blendOverride != null) {
            ensureBlendOverrides()[idx] = blendOverride;
        }
        intArg0[idx] = texStart;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = instanceCount;
        ensureIntArg4()[idx] = textureCount;
        dataBytes += byteLength;
        hasPipelineEntries = true;
        if (blendOverride != null) {
            hasBlendEntries = true;
        }
        lastCoalesceKind = 0;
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
        entryKinds[idx] = KIND_BEGIN_PASS;
        ensureObjArgs()[idx] = descriptor;
        hasObjArgEntries = true;
        lastCoalesceKind = 0;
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
        entryKinds[idx] = KIND_END_PASS;
        lastCoalesceKind = 0;
        inRenderPass = false;
    }

    @Override
    public boolean isInRenderPass() {
        return inRenderPass;
    }

    @Override
    public void drawArrays(final RenderPipeline pipeline,
                           final @Nullable BlendMode blendOverride,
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
        final int byteLength = computeByteLength(vertexCount, desc.vertexLayout().strideBytes());

        final ByteBuffer page = ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(page, writeOffset);

        final boolean triangles = desc.primitiveMode() == GL_TRIANGLES_MODE;
        if (triangles
                && lastCoalesceKind == KIND_DRAW_ARRAYS
                && lastCoalescePipeline == pipeline
                && lastCoalesceTextureId == textureId
                && (lastCoalesceBlend == blendOverride
                        || (lastCoalesceBlend != null && lastCoalesceBlend.equals(blendOverride)))) {
            final int prev = entryCount - 1;
            if (intArg3[prev] <= MAX_COALESCED_TRIANGLE_VERTICES - vertexCount
                    && intArg2[prev] <= Integer.MAX_VALUE - byteLength) {
                intArg2[prev] += byteLength;
                intArg3[prev] += vertexCount;
                dataBytes += byteLength;
                return;
            }
        }

        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        entryKinds[idx] = KIND_DRAW_ARRAYS;
        pipelines[idx] = pipeline;
        if (blendOverride != null) {
            ensureBlendOverrides()[idx] = blendOverride;
        }
        intArg0[idx] = textureId;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = vertexCount;
        dataBytes += byteLength;
        hasPipelineEntries = true;
        if (blendOverride != null) {
            hasBlendEntries = true;
        }
        if (triangles) {
            lastCoalesceKind = KIND_DRAW_ARRAYS;
            lastCoalescePipeline = pipeline;
            lastCoalesceBlend = blendOverride;
            lastCoalesceTextureId = textureId;
        } else {
            lastCoalesceKind = 0;
        }
    }

    @Override
    public void drawArrays(final RenderPipeline pipeline,
                           final @Nullable BlendMode blendOverride,
                           final int @Nullable [] textures,
                           final int textureCount,
                           final int vertexCount,
                           final InstanceWriter writer) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(writer, "writer");
        validateTextures(textures, textureCount);
        if (vertexCount < 0) {
            throw new IllegalArgumentException("vertexCount 不能为负数: " + vertexCount);
        }
        if (vertexCount == 0) {
            return;
        }
        final RenderPipelineDescriptor desc = validateBlendAndDescriptor(pipeline, blendOverride);
        final int byteLength = computeByteLength(vertexCount, desc.vertexLayout().strideBytes());

        ensureEntryCapacity(entryCount + 1);
        final ByteBuffer page = ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(page, writeOffset);
        final int texStart = appendTextures(textures, textureCount);

        final int idx = entryCount++;
        entryKinds[idx] = KIND_DRAW_ARRAYS_MULTI;
        pipelines[idx] = pipeline;
        if (blendOverride != null) {
            ensureBlendOverrides()[idx] = blendOverride;
        }
        intArg0[idx] = texStart;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = vertexCount;
        ensureIntArg4()[idx] = textureCount;
        dataBytes += byteLength;
        hasPipelineEntries = true;
        if (blendOverride != null) {
            hasBlendEntries = true;
        }
        lastCoalesceKind = 0;
    }

    @Override
    public void drawQuads(final RenderPipeline pipeline,
                          final @Nullable BlendMode blendOverride,
                          final int textureId,
                          final int quadCount,
                          final InstanceWriter writer) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(writer, "writer");
        if (quadCount < 0) {
            throw new IllegalArgumentException("quadCount 不能为负数: " + quadCount);
        }
        if (quadCount == 0) {
            return;
        }
        final RenderPipelineDescriptor desc = validateBlendAndDescriptor(pipeline, blendOverride);
        final long vertexCountLong = (long) quadCount * 4L;
        if (vertexCountLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("四边形顶点数溢出: " + quadCount);
        }
        final int byteLength = computeByteLength((int) vertexCountLong, desc.vertexLayout().strideBytes());

        final ByteBuffer page = ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(page, writeOffset);

        appendSingleTextureQuadsEntry(pipeline, blendOverride, textureId, writeOffset, byteLength, quadCount);
    }

    @Override
    public void drawQuads(final RenderPipeline pipeline,
                          final @Nullable BlendMode blendOverride,
                          final int textureId,
                          final byte[] vertexData,
                          final int offset,
                          final int byteLength,
                          final int quadCount) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(vertexData, "vertexData");
        if (quadCount < 0) {
            throw new IllegalArgumentException("quadCount 不能为负数: " + quadCount);
        }
        if (offset < 0 || byteLength < 0 || offset > vertexData.length - byteLength) {
            throw new IndexOutOfBoundsException(
                    "offset=" + offset + ", byteLength=" + byteLength + ", vertexData.length=" + vertexData.length);
        }
        if (quadCount == 0 && byteLength == 0) {
            return;
        }
        final RenderPipelineDescriptor desc = validateBlendAndDescriptor(pipeline, blendOverride);
        final long vertexCountLong = (long) quadCount * 4L;
        if (vertexCountLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("四边形顶点数溢出: " + quadCount);
        }
        final long expectedBytes = vertexCountLong * desc.vertexLayout().strideBytes();
        if (expectedBytes != byteLength) {
            throw new IllegalArgumentException(
                    "vertexData 字节长度与 quadCount * 4 * strideBytes 不匹配: byteLength=" + byteLength
                            + ", quadCount=" + quadCount + ", strideBytes=" + desc.vertexLayout().strideBytes());
        }

        final ByteBuffer page = ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        page.put(writeOffset, vertexData, offset, byteLength);

        appendSingleTextureQuadsEntry(pipeline, blendOverride, textureId, writeOffset, byteLength, quadCount);
    }

    @Override
    public void drawQuads(final RenderPipeline pipeline,
                          final @Nullable BlendMode blendOverride,
                          final int @Nullable [] textures,
                          final int textureCount,
                          final int quadCount,
                          final InstanceWriter writer) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(writer, "writer");
        validateTextures(textures, textureCount);
        if (quadCount < 0) {
            throw new IllegalArgumentException("quadCount 不能为负数: " + quadCount);
        }
        if (quadCount == 0) {
            return;
        }
        final RenderPipelineDescriptor desc = validateBlendAndDescriptor(pipeline, blendOverride);
        final long vertexCountLong = (long) quadCount * 4L;
        if (vertexCountLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("四边形顶点数溢出: " + quadCount);
        }
        final int byteLength = computeByteLength((int) vertexCountLong, desc.vertexLayout().strideBytes());

        ensureEntryCapacity(entryCount + 1);
        final ByteBuffer page = ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(page, writeOffset);
        final int texStart = appendTextures(textures, textureCount);

        final int idx = entryCount++;
        entryKinds[idx] = KIND_DRAW_QUADS;
        pipelines[idx] = pipeline;
        if (blendOverride != null) {
            ensureBlendOverrides()[idx] = blendOverride;
        }
        intArg0[idx] = 0;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = quadCount;
        ensureIntArg4()[idx] = texStart;
        ensureIntArg5()[idx] = textureCount;
        dataBytes += byteLength;
        hasPipelineEntries = true;
        if (blendOverride != null) {
            hasBlendEntries = true;
        }
        lastCoalesceKind = 0;
    }

    @Override
    public void drawIndexed(final RenderPipeline pipeline,
                            final @Nullable BlendMode blendOverride,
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
                            + ", vertexCount=" + vertexCount + ", indicesOffset=" + indicesOffset);
        }
        if (indexCount == 0 || vertexCount == 0) {
            return;
        }
        final RenderPipelineDescriptor desc = validateBlendAndDescriptor(pipeline, blendOverride);
        final int byteLength = computeByteLength(vertexCount, desc.vertexLayout().strideBytes());

        ensureEntryCapacity(entryCount + 1);
        final ByteBuffer page = ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(page, writeOffset);

        final int idx = entryCount++;
        entryKinds[idx] = KIND_DRAW_INDEXED;
        pipelines[idx] = pipeline;
        if (blendOverride != null) {
            ensureBlendOverrides()[idx] = blendOverride;
        }
        intArg0[idx] = textureId;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = vertexCount;
        ensureIntArg4()[idx] = elementBufferId;
        ensureIntArg5()[idx] = indexCount;
        ensureLongArg0()[idx] = indexType;
        ensureLongArg1()[idx] = indicesOffset;
        dataBytes += byteLength;
        hasPipelineEntries = true;
        if (blendOverride != null) {
            hasBlendEntries = true;
        }
        lastCoalesceKind = 0;
    }

    @Override
    public void drawIndexed(final RenderPipeline pipeline,
                            final @Nullable BlendMode blendOverride,
                            final int @Nullable [] textures,
                            final int textureCount,
                            final int elementBufferId,
                            final int indexCount,
                            final int indexType,
                            final long indicesOffset,
                            final int vertexCount,
                            final InstanceWriter writer) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(writer, "writer");
        validateTextures(textures, textureCount);
        if (elementBufferId <= 0) {
            throw new IllegalArgumentException("elementBufferId 必须为正整数: " + elementBufferId);
        }
        if (indexCount < 0 || vertexCount < 0 || indicesOffset < 0L) {
            throw new IllegalArgumentException(
                    "drawIndexed 参数不能为负数: indexCount=" + indexCount
                            + ", vertexCount=" + vertexCount + ", indicesOffset=" + indicesOffset);
        }
        if (indexCount == 0 || vertexCount == 0) {
            return;
        }
        final RenderPipelineDescriptor desc = validateBlendAndDescriptor(pipeline, blendOverride);
        final int byteLength = computeByteLength(vertexCount, desc.vertexLayout().strideBytes());

        ensureEntryCapacity(entryCount + 1);
        final ByteBuffer page = ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(page, writeOffset);
        final int texStart = appendTextures(textures, textureCount);

        final int idx = entryCount++;
        entryKinds[idx] = KIND_DRAW_INDEXED_MULTI;
        pipelines[idx] = pipeline;
        if (blendOverride != null) {
            ensureBlendOverrides()[idx] = blendOverride;
        }
        intArg0[idx] = texStart;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = vertexCount;
        ensureIntArg4()[idx] = elementBufferId;
        ensureIntArg5()[idx] = indexCount;
        ensureLongArg0()[idx] = ((long) textureCount << 32) | (indexType & 0xFFFFFFFFL);
        ensureLongArg1()[idx] = indicesOffset;
        dataBytes += byteLength;
        hasPipelineEntries = true;
        if (blendOverride != null) {
            hasBlendEntries = true;
        }
        lastCoalesceKind = 0;
    }

    @Override
    public void uniform1f(final RenderPipeline pipeline, final String uniformName, final float x) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(uniformName, "uniformName");
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        entryKinds[idx] = KIND_UNIFORM_1F;
        pipelines[idx] = pipeline;
        ensureObjArgs()[idx] = uniformName;
        intArg0[idx] = Float.floatToRawIntBits(x);
        hasPipelineEntries = true;
        hasObjArgEntries = true;
        lastCoalesceKind = 0;
    }

    @Override
    public void uniform2f(final RenderPipeline pipeline, final String uniformName, final float x, final float y) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(uniformName, "uniformName");
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        entryKinds[idx] = KIND_UNIFORM_2F;
        pipelines[idx] = pipeline;
        ensureObjArgs()[idx] = uniformName;
        intArg0[idx] = Float.floatToRawIntBits(x);
        intArg1[idx] = Float.floatToRawIntBits(y);
        hasPipelineEntries = true;
        hasObjArgEntries = true;
        lastCoalesceKind = 0;
    }

    @Override
    public void uniform4f(final RenderPipeline pipeline,
                          final String uniformName,
                          final float x,
                          final float y,
                          final float z,
                          final float w) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(uniformName, "uniformName");
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        entryKinds[idx] = KIND_UNIFORM_4F;
        pipelines[idx] = pipeline;
        ensureObjArgs()[idx] = uniformName;
        intArg0[idx] = Float.floatToRawIntBits(x);
        intArg1[idx] = Float.floatToRawIntBits(y);
        intArg2[idx] = Float.floatToRawIntBits(z);
        intArg3[idx] = Float.floatToRawIntBits(w);
        hasPipelineEntries = true;
        hasObjArgEntries = true;
        lastCoalesceKind = 0;
    }

    @Override
    public void uniformMatrix4f(final RenderPipeline pipeline,
                                final String uniformName,
                                final float[] matrix16) {
        ensureWritable();
        Objects.requireNonNull(pipeline, "pipeline");
        Objects.requireNonNull(uniformName, "uniformName");
        Objects.requireNonNull(matrix16, "matrix16");
        if (matrix16.length != 16) {
            throw new IllegalArgumentException("uniformMatrix4f 需要 16 个浮点元素: " + matrix16.length);
        }
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        entryKinds[idx] = KIND_UNIFORM_MAT4F;
        pipelines[idx] = pipeline;
        ensureObjArgs()[idx] = uniformName;
        ensureAuxObjArgs()[idx] = Arrays.copyOf(matrix16, 16);
        hasPipelineEntries = true;
        hasObjArgEntries = true;
        hasAuxObjArgEntries = true;
        lastCoalesceKind = 0;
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
        final ByteBuffer page = ensureDataCapacityForAppend(byteLength);
        final int writeOffset = dataBytes;
        writer.write(page, writeOffset);

        final int idx = entryCount++;
        entryKinds[idx] = KIND_UPLOAD_BUFFER;
        intArg0[idx] = target;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = bufferId;
        ensureLongArg0()[idx] = dstOffset;
        dataBytes += byteLength;
        lastCoalesceKind = 0;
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
        entryKinds[idx] = KIND_COPY_BUFFER;
        intArg0[idx] = srcBufferId;
        intArg1[idx] = dstBufferId;
        ensureLongArg0()[idx] = srcOffset;
        ensureLongArg1()[idx] = dstOffset;
        ensureLongArg2()[idx] = byteLength;
        lastCoalesceKind = 0;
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
        entryKinds[idx] = KIND_READ_PIXELS;
        intArg0[idx] = x;
        intArg1[idx] = y;
        intArg2[idx] = width;
        intArg3[idx] = height;
        ensureIntArg4()[idx] = format;
        ensureIntArg5()[idx] = type;
        ensureObjArgs()[idx] = dst;
        hasObjArgEntries = true;
        lastCoalesceKind = 0;
    }

    @Override
    public void nextStencilRef() {
        ensureWritable();
        ensureEntryCapacity(entryCount + 1);
        entryKinds[entryCount++] = KIND_NEXT_STENCIL_REF;
        lastCoalesceKind = 0;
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
        entryKinds[idx] = KIND_LEGACY;
        ensureObjArgs()[idx] = legacyAction;
        hasObjArgEntries = true;
        hasLegacyActions = true;
        lastCoalesceKind = 0;
    }

    @Override
    public void recordDeferredLegacyExit(final @Nullable Object mergeKey, final Runnable exitAction) {
        ensureWritable();
        Objects.requireNonNull(exitAction, "exitAction");
        if (inRenderPass) {
            throw new IllegalStateException("禁止在开放的 RenderPass 内录制延迟兼容域退出动作");
        }
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        entryKinds[idx] = KIND_DEFERRED_LEGACY_EXIT;
        ensureObjArgs()[idx] = exitAction;
        ensureAuxObjArgs()[idx] = mergeKey;
        hasObjArgEntries = true;
        if (mergeKey != null) {
            hasAuxObjArgEntries = true;
        }
        hasLegacyActions = true;
        lastCoalesceKind = 0;
    }

    @Override
    public void recordExternal(final Object payload, final @Nullable Consumer<Object> onDiscard) {
        ensureCompositeWritable();
        Objects.requireNonNull(payload, "payload");
        if (inRenderPass) {
            throw new IllegalStateException("禁止在开放的 RenderPass 内录制外部载荷");
        }
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        entryKinds[idx] = KIND_EXTERNAL;
        ensureObjArgs()[idx] = payload;
        ensureAuxObjArgs()[idx] = onDiscard;
        hasObjArgEntries = true;
        if (onDiscard != null) {
            hasAuxObjArgEntries = true;
        }
        hasExternalEntries = true;
        lastCoalesceKind = 0;
    }

    @Override
    public void appendSegment(final CommandSegment child) {
        ensureCompositeWritable();
        Objects.requireNonNull(child, "child");
        if (inRenderPass) {
            throw new IllegalStateException("禁止在开放的 RenderPass 内追加子命令段");
        }
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        entryKinds[idx] = KIND_CHILD_SEGMENT;
        ensureObjArgs()[idx] = child;
        hasObjArgEntries = true;
        hasExternalEntries = true;
        lastCoalesceKind = 0;
        if (child.containsLegacyActions()) {
            hasLegacyActions = true;
        }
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
        if (!sealed || currentSegment == null) {
            return sealInternal(null);
        }
        return currentSegment;
    }

    @Override
    public CommandSegment seal(final @Nullable Runnable onRelease) {
        if (sealed) {
            throw new IllegalStateException("CommandEncoder 已封口，禁止重复绑定释放回调，请先调用 reset()");
        }
        return sealInternal(onRelease);
    }

    private CommandSegment sealInternal(final @Nullable Runnable onRelease) {
        if (inRenderPass) {
            throw new IllegalStateException("存在未关闭的 RenderPass，封口前必须调用 endRenderPass()");
        }
        sealed = true;
        final SealedSegment seg = new SealedSegment(entryCount, hasLegacyActions, hasExternalEntries, onRelease);
        currentSegment = seg;
        return seg;
    }

    @Override
    public int dataPageCapacity() {
        return dataPage != null ? dataPage.capacity() : 0;
    }

    @Override
    public void trimDataPage() {
        dataPage = null;
        dataBytes = 0;
    }

    @Override
    public boolean tryClaimPoolOwner(final Object pool) {
        return poolOwner.compareAndSet(null, pool);
    }

    @Override
    public boolean isOwnedByPool(final Object pool) {
        return poolOwner.get() == pool;
    }

    @Override
    public boolean releasePoolOwner(final Object pool) {
        return poolOwner.compareAndSet(pool, null);
    }

    @Override
    public Runnable getOrCreateReleaseCallback(final Object pool, final Consumer<CommandEncoder> onReturn) {
        if (cachedReleasePool == pool && cachedReleaseCallback != null) {
            return cachedReleaseCallback;
        }
        final Runnable created = () -> onReturn.accept(this);
        cachedReleasePool = pool;
        cachedReleaseCallback = created;
        return created;
    }

    @Override
    public void reset() {
        if (currentSegment != null) {
            currentSegment.invalidated = true;
        }
        if (entryCount > 0) {
            if (hasPipelineEntries) {
                Arrays.fill(pipelines, 0, entryCount, null);
                hasPipelineEntries = false;
            }
            if (hasBlendEntries) {
                if (blendOverrides != null) {
                    Arrays.fill(blendOverrides, 0, entryCount, null);
                }
                hasBlendEntries = false;
            }
            if (hasObjArgEntries) {
                if (objArgs != null) {
                    Arrays.fill(objArgs, 0, entryCount, null);
                }
                hasObjArgEntries = false;
            }
            if (hasAuxObjArgEntries) {
                if (auxObjArgs != null) {
                    Arrays.fill(auxObjArgs, 0, entryCount, null);
                }
                hasAuxObjArgEntries = false;
            }
            entryCount = 0;
        }
        lastCoalesceKind = 0;
        lastCoalescePipeline = null;
        lastCoalesceBlend = null;
        lastCoalesceTextureId = 0;
        texCountUsed = 0;
        dataBytes = 0;
        hasLegacyActions = false;
        hasExternalEntries = false;
        inRenderPass = false;
        sealed = false;
        currentSegment = null;
    }

    private static int computeByteLength(final int count, final int strideBytes) {
        final long expectedLong = (long) count * strideBytes;
        if (expectedLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("数据字节总数超出单页上限: " + expectedLong);
        }
        return (int) expectedLong;
    }

    private static void validateTextures(final int @Nullable [] textures, final int textureCount) {
        if (textureCount < 0) {
            throw new IllegalArgumentException("textureCount 不能为负数: " + textureCount);
        }
        if (textureCount > 0 && (textures == null || textureCount > textures.length)) {
            throw new IllegalArgumentException("纹理数组长度不足: textureCount=" + textureCount);
        }
    }

    private int appendTextures(final int @Nullable [] textures, final int textureCount) {
        if (textureCount <= 0) {
            return 0;
        }
        final int[] nonNullTextures = Objects.requireNonNull(textures, "textures");
        final int required = texCountUsed + textureCount;
        if (texIds == null) {
            int initial = INITIAL_TEX_CAPACITY;
            while (initial < required) {
                initial <<= 1;
            }
            texIds = new int[initial];
        }
        if (required > texIds.length) {
            int next = texIds.length;
            while (next < required) {
                next <<= 1;
            }
            texIds = Arrays.copyOf(texIds, next);
        }
        final int start = texCountUsed;
        System.arraycopy(nonNullTextures, 0, texIds, start, textureCount);
        texCountUsed = required;
        return start;
    }

    private int @Nullable [] copyTexturesToScratch(final int start, final int count) {
        if (count <= 0) {
            return null;
        }
        if (replayTexScratch == null || count > replayTexScratch.length) {
            replayTexScratch = new int[count];
        }
        System.arraycopy(texIds, start, replayTexScratch, 0, count);
        return replayTexScratch;
    }

    private RenderPipelineDescriptor validateBlendAndDescriptor(final RenderPipeline pipeline,
                                                                final @Nullable BlendMode blendOverride) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        if (blendOverride != null && !desc.dynamicBlend() && !blendOverride.equals(desc.blendMode())) {
            throw new IllegalArgumentException("管线未启用 dynamicBlend，不允许覆盖混合模式: " + desc.name());
        }
        return desc;
    }

    private void appendSingleTextureQuadsEntry(final RenderPipeline pipeline,
                                               final @Nullable BlendMode blendOverride,
                                               final int textureId,
                                               final int writeOffset,
                                               final int byteLength,
                                               final int quadCount) {
        if (lastCoalesceKind == KIND_DRAW_QUADS
                && lastCoalescePipeline == pipeline
                && lastCoalesceTextureId == textureId
                && (lastCoalesceBlend == blendOverride
                        || (lastCoalesceBlend != null && lastCoalesceBlend.equals(blendOverride)))) {
            final int prev = entryCount - 1;
            if (intArg3[prev] <= MAX_COALESCED_QUADS - quadCount
                    && intArg2[prev] <= Integer.MAX_VALUE - byteLength) {
                intArg2[prev] += byteLength;
                intArg3[prev] += quadCount;
                dataBytes += byteLength;
                return;
            }
        }
        ensureEntryCapacity(entryCount + 1);
        final int idx = entryCount++;
        entryKinds[idx] = KIND_DRAW_QUADS;
        pipelines[idx] = pipeline;
        if (blendOverride != null) {
            ensureBlendOverrides()[idx] = blendOverride;
        }
        intArg0[idx] = textureId;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = quadCount;
        final int[] quadTexStarts = intArg4;
        if (quadTexStarts != null) {
            // 单纹理四边形沿用 -1 哨兵：若本编码器曾扩容过 intArg4（其他命令或复用槽位），必须显式覆盖旧槽位避免回放读到陈旧纹理偏移。
            quadTexStarts[idx] = -1;
        }
        dataBytes += byteLength;
        hasPipelineEntries = true;
        if (blendOverride != null) {
            hasBlendEntries = true;
        }
        lastCoalesceKind = KIND_DRAW_QUADS;
        lastCoalescePipeline = pipeline;
        lastCoalesceBlend = blendOverride;
        lastCoalesceTextureId = textureId;
    }

    private void appendDrawEntry(final RenderPipeline pipeline,
                                 final @Nullable BlendMode blendOverride,
                                 final int textureId,
                                 final int writeOffset,
                                 final int byteLength,
                                 final int instanceCount) {
        final int idx = entryCount++;
        entryKinds[idx] = KIND_DRAW_INSTANCED;
        pipelines[idx] = pipeline;
        if (blendOverride != null) {
            ensureBlendOverrides()[idx] = blendOverride;
        }
        intArg0[idx] = textureId;
        intArg1[idx] = writeOffset;
        intArg2[idx] = byteLength;
        intArg3[idx] = instanceCount;
        dataBytes += byteLength;
        hasPipelineEntries = true;
        if (blendOverride != null) {
            hasBlendEntries = true;
        }
        lastCoalesceKind = 0;
    }

    private void ensureWritable() {
        if (sealed) {
            throw new IllegalStateException("CommandEncoder 已封口，禁止继续写入，请先调用 reset()");
        }
        if (hasExternalEntries) {
            throw new IllegalStateException("复合外部命令编码器禁止混录常规绘制或资源命令");
        }
    }

    private void ensureCompositeWritable() {
        if (sealed) {
            throw new IllegalStateException("CommandEncoder 已封口，禁止继续写入，请先调用 reset()");
        }
        if (entryCount > 0 && !hasExternalEntries) {
            throw new IllegalStateException("已录制常规绘制或资源命令的编码器禁止混录外部载荷或子命令段");
        }
    }

    private void ensureEntryCapacity(final int required) {
        if (required > entryKinds.length) {
            growEntryCapacity(required);
        }
    }

    /**
     * 慢路径拆分：避免调用点热路径为扩容拷贝保留大方法体，保证 JIT 内联快速长度判定。
     */
    private void growEntryCapacity(final int required) {
        final int newCap = nextCapacity(entryKinds.length, required);
        entryKinds = Arrays.copyOf(entryKinds, newCap);
        pipelines = Arrays.copyOf(pipelines, newCap);
        intArg0 = Arrays.copyOf(intArg0, newCap);
        intArg1 = Arrays.copyOf(intArg1, newCap);
        intArg2 = Arrays.copyOf(intArg2, newCap);
        intArg3 = Arrays.copyOf(intArg3, newCap);
        if (blendOverrides != null) {
            blendOverrides = Arrays.copyOf(blendOverrides, newCap);
        }
        if (intArg4 != null) {
            intArg4 = Arrays.copyOf(intArg4, newCap);
        }
        if (intArg5 != null) {
            intArg5 = Arrays.copyOf(intArg5, newCap);
        }
        if (longArg0 != null) {
            longArg0 = Arrays.copyOf(longArg0, newCap);
        }
        if (longArg1 != null) {
            longArg1 = Arrays.copyOf(longArg1, newCap);
        }
        if (longArg2 != null) {
            longArg2 = Arrays.copyOf(longArg2, newCap);
        }
        if (objArgs != null) {
            objArgs = Arrays.copyOf(objArgs, newCap);
        }
        if (auxObjArgs != null) {
            auxObjArgs = Arrays.copyOf(auxObjArgs, newCap);
        }
    }

    private @Nullable BlendMode[] ensureBlendOverrides() {
        @Nullable BlendMode[] column = blendOverrides;
        if (column == null) {
            column = blendOverrides = new @Nullable BlendMode[entryKinds.length];
        }
        return column;
    }

    private int[] ensureIntArg4() {
        int[] column = intArg4;
        if (column == null) {
            column = intArg4 = new int[entryKinds.length];
            // 已录制的单纹理四边形条目依赖 -1 哨兵判定单纹理回放；迟到的首次 intArg4 分配必须补齐此前槽位。
            Arrays.fill(column, 0, entryCount, -1);
        }
        return column;
    }

    private int[] ensureIntArg5() {
        int[] column = intArg5;
        if (column == null) {
            column = intArg5 = new int[entryKinds.length];
        }
        return column;
    }

    private long[] ensureLongArg0() {
        long[] column = longArg0;
        if (column == null) {
            column = longArg0 = new long[entryKinds.length];
        }
        return column;
    }

    private long[] ensureLongArg1() {
        long[] column = longArg1;
        if (column == null) {
            column = longArg1 = new long[entryKinds.length];
        }
        return column;
    }

    private long[] ensureLongArg2() {
        long[] column = longArg2;
        if (column == null) {
            column = longArg2 = new long[entryKinds.length];
        }
        return column;
    }

    private @Nullable Object[] ensureObjArgs() {
        @Nullable Object[] column = objArgs;
        if (column == null) {
            column = objArgs = new @Nullable Object[entryKinds.length];
        }
        return column;
    }

    private @Nullable Object[] ensureAuxObjArgs() {
        @Nullable Object[] column = auxObjArgs;
        if (column == null) {
            column = auxObjArgs = new @Nullable Object[entryKinds.length];
        }
        return column;
    }

    private ByteBuffer ensureDataCapacityForAppend(final int byteLength) {
        final long requiredLong = (long) dataBytes + byteLength;
        if (requiredLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("数据页累计字节数超出上限: " + requiredLong);
        }
        return ensureDataCapacity((int) requiredLong);
    }

    private ByteBuffer ensureDataCapacity(final int required) {
        if (dataPage != null && required <= dataPage.capacity()) {
            return dataPage;
        }
        final int base = dataPage != null
                ? dataPage.capacity()
                : Math.max(1, initialDataCapacity > 0 ? initialDataCapacity : INITIAL_DATA_CAPACITY);
        int newCap = Math.max(base, required);
        if (newCap <= MathBits.MAX_POWER_OF_TWO) {
            newCap = MathBits.nextPowerOfTwo(newCap);
        }
        final ByteBuffer grown = ByteBuffer.allocate(newCap).order(ByteOrder.nativeOrder());
        if (dataPage != null && dataBytes > 0) {
            grown.put(0, dataPage, 0, dataBytes);
        }
        dataPage = grown;
        return grown;
    }

    private static int nextCapacity(final int current, final int required) {
        int target = required;
        if (current > 0 && current < MathBits.MAX_POWER_OF_TWO) {
            final int doubled = current << 1;
            if (doubled > target) {
                target = doubled;
            }
        }
        if (target > 1 && target <= MathBits.MAX_POWER_OF_TWO) {
            return MathBits.nextPowerOfTwo(target);
        }
        return target;
    }

    private final class SealedSegment implements CommandSegment {

        private final int     count;
        private final boolean legacyActionsPresent;
        private final boolean externalEntriesPresent;

        private final @Nullable Runnable onRelease;

        private volatile int     released;
        private volatile boolean invalidated;

        SealedSegment(final int count,
                      final boolean legacyActionsPresent,
                      final boolean externalEntriesPresent,
                      final @Nullable Runnable onRelease) {
            this.count = count;
            this.legacyActionsPresent = legacyActionsPresent;
            this.externalEntriesPresent = externalEntriesPresent;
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
        public boolean hasExternalEntries() {
            return externalEntriesPresent;
        }

        // 仅当录制过 KIND_EXTERNAL 条目时 externalEntryAt 才访问 objArgs，此时 ensureObjArgs 已完成初始化。
        @SuppressWarnings("NullAway")
        @Override
        public @Nullable Object externalEntryAt(final int index) {
            ensureAccessible();
            if (index < 0 || index >= count) {
                throw new IndexOutOfBoundsException("index=" + index + ", count=" + count);
            }
            final byte kind = entryKinds[index];
            if (kind == KIND_EXTERNAL || kind == KIND_CHILD_SEGMENT) {
                return objArgs[index];
            }
            return null;
        }

        @Override
        public void replaceExternalEntryAt(final int index, final Object replacement) {
            ensureAccessible();
            Objects.requireNonNull(replacement, "replacement");
            if (index < 0 || index >= count) {
                throw new IndexOutOfBoundsException("index=" + index + ", count=" + count);
            }
            if (entryKinds[index] != KIND_EXTERNAL) {
                throw new IllegalStateException("条目 #" + index + " 不是外部载荷，无法替换");
            }
            ensureObjArgs()[index] = replacement;
        }

        @Override
        public void releaseConsumed() {
            if (SEALED_SEGMENT_RELEASED.compareAndSet(this, 0, 1) && onRelease != null) {
                onRelease.run();
            }
        }

        @Override
        public void discardFrom(final int startIndex, final @Nullable Throwable primaryFailure) {
            if (!SEALED_SEGMENT_RELEASED.compareAndSet(this, 0, 1)) {
                return;
            }
            try {
                if (externalEntriesPresent && !invalidated) {
                    discardRangeInternal(Math.max(0, startIndex), primaryFailure);
                }
            } finally {
                if (onRelease != null) {
                    try {
                        onRelease.run();
                    } catch (Throwable releaseFailure) {
                        if (primaryFailure != null && releaseFailure != primaryFailure) {
                            primaryFailure.addSuppressed(releaseFailure);
                        }
                        LOGGER.log(System.Logger.Level.ERROR,
                                "[Flare2D] 释放 CommandSegment 编码器资源失败", releaseFailure);
                    }
                }
            }
        }

        @Override
        public void release() {
            discardFrom(0, null);
        }

        // 仅当条目类型为 KIND_CHILD_SEGMENT / KIND_EXTERNAL 时才访问懒列 objArgs/auxObjArgs，录制前已初始化。
        @SuppressWarnings({"unchecked", "NullAway"})
        private void discardRangeInternal(final int from, final @Nullable Throwable primaryFailure) {
            for (int i = from; i < count; i++) {
                final byte kind = entryKinds[i];
                if (kind == KIND_CHILD_SEGMENT) {
                    final CommandSegment child = (CommandSegment) objArgs[i];
                    objArgs[i] = null;
                    if (child != null) {
                        try {
                            child.release();
                        } catch (Throwable failure) {
                            if (primaryFailure != null && failure != primaryFailure) {
                                primaryFailure.addSuppressed(failure);
                            }
                            LOGGER.log(System.Logger.Level.ERROR,
                                    "[Flare2D] 释放嵌套子 CommandSegment 失败", failure);
                        }
                    }
                } else if (kind == KIND_EXTERNAL) {
                    final Object payload = objArgs[i];
                    final Consumer<Object> discarder = (Consumer<Object>) auxObjArgs[i];
                    objArgs[i] = null;
                    auxObjArgs[i] = null;
                    if (payload != null && discarder != null) {
                        try {
                            discarder.accept(payload);
                        } catch (Throwable failure) {
                            if (primaryFailure != null && failure != primaryFailure) {
                                primaryFailure.addSuppressed(failure);
                            }
                            LOGGER.log(System.Logger.Level.ERROR,
                                    "[Flare2D] 释放未执行的外部命令载荷失败", failure);
                        }
                    }
                }
            }
        }

        private void ensureAccessible() {
            if (invalidated) {
                throw new IllegalStateException("CommandEncoder 已重置，旧 CommandSegment 已失效，禁止继续访问");
            }
            if (onRelease != null && released != 0) {
                throw new IllegalStateException("CommandSegment 已释放，禁止继续访问");
            }
        }

        private @Nullable BlendMode blendAt(final int index) {
            final @Nullable BlendMode[] column = blendOverrides;
            return column != null ? column[index] : null;
        }

        // 各 entryKind 仅读取录制前已通过 ensure* 懒分配完成的对应列数组，NullAway 静态流分析无法跨 kind 枚举证明。
        @SuppressWarnings("NullAway")
        @Override
        public void replay(final CommandSink sink) {
            Objects.requireNonNull(sink, "sink");
            ensureAccessible();
            for (int i = 0; i < count; i++) {
                switch (entryKinds[i]) {
                    case KIND_DRAW_INSTANCED -> sink.onDrawInstanced(
                            Objects.requireNonNull(pipelines[i]),
                            blendAt(i),
                            intArg0[i],
                            Objects.requireNonNull(dataPage),
                            intArg1[i],
                            intArg2[i],
                            intArg3[i]);
                    case KIND_DRAW_INSTANCED_MULTI -> sink.onDrawInstancedMulti(
                            Objects.requireNonNull(pipelines[i]),
                            blendAt(i),
                            copyTexturesToScratch(intArg0[i], intArg4[i]),
                            intArg4[i],
                            Objects.requireNonNull(dataPage),
                            intArg1[i],
                            intArg2[i],
                            intArg3[i]);
                    case KIND_LEGACY -> sink.onLegacy((Runnable) Objects.requireNonNull(objArgs[i]));
                    case KIND_DEFERRED_LEGACY_EXIT -> sink.onDeferredLegacyExit(
                            auxObjArgs[i], (Runnable) Objects.requireNonNull(objArgs[i]));
                    case KIND_BEGIN_PASS -> sink.onBeginRenderPass((RenderPassDescriptor) Objects.requireNonNull(objArgs[i]));
                    case KIND_END_PASS -> sink.onEndRenderPass();
                    case KIND_DRAW_ARRAYS -> sink.onDrawArrays(
                            Objects.requireNonNull(pipelines[i]),
                            blendAt(i),
                            intArg0[i],
                            Objects.requireNonNull(dataPage),
                            intArg1[i],
                            intArg2[i],
                            intArg3[i]);
                    case KIND_DRAW_ARRAYS_MULTI -> sink.onDrawArraysMulti(
                            Objects.requireNonNull(pipelines[i]),
                            blendAt(i),
                            copyTexturesToScratch(intArg0[i], intArg4[i]),
                            intArg4[i],
                            Objects.requireNonNull(dataPage),
                            intArg1[i],
                            intArg2[i],
                            intArg3[i]);
                    case KIND_DRAW_QUADS -> {
                        final int texStart = intArg4 != null ? intArg4[i] : -1;
                        final int texCount = intArg5 != null ? intArg5[i] : 0;
                        final int[] multi = texStart >= 0 ? copyTexturesToScratch(texStart, texCount) : null;
                        sink.onDrawQuads(
                                Objects.requireNonNull(pipelines[i]),
                                blendAt(i),
                                intArg0[i],
                                multi,
                                texStart >= 0 ? texCount : -1,
                                Objects.requireNonNull(dataPage),
                                intArg1[i],
                                intArg2[i],
                                intArg3[i]);
                    }
                    case KIND_DRAW_INDEXED -> sink.onDrawIndexed(
                            Objects.requireNonNull(pipelines[i]),
                            blendAt(i),
                            intArg0[i],
                            intArg4[i],
                            intArg5[i],
                            (int) longArg0[i],
                            longArg1[i],
                            Objects.requireNonNull(dataPage),
                            intArg1[i],
                            intArg2[i],
                            intArg3[i]);
                    case KIND_DRAW_INDEXED_MULTI -> {
                        final int texCount = (int) (longArg0[i] >>> 32);
                        final int indexType = (int) longArg0[i];
                        sink.onDrawIndexedMulti(
                                Objects.requireNonNull(pipelines[i]),
                                blendAt(i),
                                copyTexturesToScratch(intArg0[i], texCount),
                                texCount,
                                intArg4[i],
                                intArg5[i],
                                indexType,
                                longArg1[i],
                                Objects.requireNonNull(dataPage),
                                intArg1[i],
                                intArg2[i],
                                intArg3[i]);
                    }
                    case KIND_UNIFORM_1F -> sink.onUniform1f(
                            Objects.requireNonNull(pipelines[i]),
                            (String) Objects.requireNonNull(objArgs[i]),
                            Float.intBitsToFloat(intArg0[i]));
                    case KIND_UNIFORM_2F -> sink.onUniform2f(
                            Objects.requireNonNull(pipelines[i]),
                            (String) Objects.requireNonNull(objArgs[i]),
                            Float.intBitsToFloat(intArg0[i]),
                            Float.intBitsToFloat(intArg1[i]));
                    case KIND_UNIFORM_4F -> sink.onUniform4f(
                            Objects.requireNonNull(pipelines[i]),
                            (String) Objects.requireNonNull(objArgs[i]),
                            Float.intBitsToFloat(intArg0[i]),
                            Float.intBitsToFloat(intArg1[i]),
                            Float.intBitsToFloat(intArg2[i]),
                            Float.intBitsToFloat(intArg3[i]));
                    case KIND_UNIFORM_MAT4F -> sink.onUniformMatrix4f(
                            Objects.requireNonNull(pipelines[i]),
                            (String) Objects.requireNonNull(objArgs[i]),
                            (float[]) Objects.requireNonNull(auxObjArgs[i]));
                    case KIND_UPLOAD_BUFFER -> sink.onUploadBuffer(
                            intArg0[i],
                            intArg3[i],
                            longArg0[i],
                            Objects.requireNonNull(dataPage),
                            intArg1[i],
                            intArg2[i]);
                    case KIND_COPY_BUFFER -> sink.onCopyBuffer(
                            intArg0[i],
                            longArg0[i],
                            intArg1[i],
                            longArg1[i],
                            longArg2[i]);
                    case KIND_READ_PIXELS -> sink.onReadPixels(
                            intArg0[i],
                            intArg1[i],
                            intArg2[i],
                            intArg3[i],
                            intArg4[i],
                            intArg5[i],
                            (ByteBuffer) Objects.requireNonNull(objArgs[i]));
                    case KIND_NEXT_STENCIL_REF -> sink.onNextStencilRef();
                    case KIND_EXTERNAL -> sink.onExternal(Objects.requireNonNull(objArgs[i]));
                    case KIND_CHILD_SEGMENT -> sink.onChildSegment((CommandSegment) Objects.requireNonNull(objArgs[i]));
                    default -> throw new IllegalStateException("未知的命令条目类型: " + entryKinds[i]);
                }
            }
        }

    }

}

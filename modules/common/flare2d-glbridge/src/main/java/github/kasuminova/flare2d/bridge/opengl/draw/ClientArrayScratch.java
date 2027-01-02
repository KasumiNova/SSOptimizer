package github.kasuminova.flare2d.bridge.opengl.draw;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.bridge.opengl.batch.LegacyFixedFunctionDraw;
import github.kasuminova.flare2d.bridge.opengl.batch.PointerSnapshot;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.ssoptimizer.util.buffer.ResizableDirectBuffer;
import github.kasuminova.ssoptimizer.util.math.MathBits;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Objects;

public final class ClientArrayScratch {

    private static final Logger LOGGER = Logger.getLogger(ClientArrayScratch.class);
    private static boolean      oversizedBatchLogged;

    private static @Nullable ByteBuffer pendingPosBytes;
    private static @Nullable ByteBuffer pendingUvBytes;
    private static @Nullable ByteBuffer pendingColorBytes;

    private static int pendingPosByteLen;
    private static int pendingUvByteLen;
    private static int pendingColorByteLen;

    private static final StreamingRingBuffer.BufferWriter SEPARATE_WRITER = ClientArrayScratch::writeSeparateToRing;

    private final ResizableDirectBuffer colorsOwner = new ResizableDirectBuffer();
    private final ResizableDirectBuffer xyOwner     = new ResizableDirectBuffer();
    private final ResizableDirectBuffer uvOwner     = new ResizableDirectBuffer();

    private @Nullable ByteBuffer  colors;
    private @Nullable ByteBuffer  xyBytes;
    private @Nullable ByteBuffer  uvBytes;
    private @Nullable FloatBuffer xy;
    private @Nullable FloatBuffer uv;

    public void ensureVertexCapacity(final int vertices) {
        final int colorRequired = Math.multiplyExact(vertices, 4);
        final int vecRequired = Math.multiplyExact(vertices, 2 * Float.BYTES);
        if (colors != null && xyBytes != null && uvBytes != null
                && colors.capacity() >= colorRequired
                && xyBytes.capacity() >= vecRequired
                && uvBytes.capacity() >= vecRequired) {
            return;
        }
        final int capacity = MathBits.nextPowerOfTwo(Math.max(32, vertices));
        final int colorCap = Math.multiplyExact(capacity, 4);
        final int vecCap = Math.multiplyExact(capacity, 2 * Float.BYTES);
        colors = colorsOwner.ensureCapacity(colorCap);
        xyBytes = xyOwner.ensureCapacity(vecCap);
        xy = xyBytes.asFloatBuffer();
        uvBytes = uvOwner.ensureCapacity(vecCap);
        uv = uvBytes.asFloatBuffer();
    }

    public void close() {
        colorsOwner.close();
        xyOwner.close();
        uvOwner.close();
        colors = null;
        xyBytes = null;
        uvBytes = null;
        xy = null;
        uv = null;
    }

    public void clear() {
        Objects.requireNonNull(colors).clear();
        Objects.requireNonNull(xy).clear();
        Objects.requireNonNull(uv).clear();
    }

    public void flip() {
        Objects.requireNonNull(colors).flip();
        Objects.requireNonNull(xy).flip();
        Objects.requireNonNull(uv).flip();
    }

    public void put(final float x, final float y, final float u, final float v, final int rgba) {
        Objects.requireNonNull(xy).put(x).put(y);
        Objects.requireNonNull(uv).put(u).put(v);
        Objects.requireNonNull(colors).put((byte) (rgba >>> 24)).put((byte) (rgba >>> 16)).put((byte) (rgba >>> 8)).put((byte) rgba);
    }

    public ByteBuffer colors() {
        return Objects.requireNonNull(colors);
    }

    public ByteBuffer xyBytes() {
        return Objects.requireNonNull(xyBytes);
    }

    public ByteBuffer uvBytes() {
        return Objects.requireNonNull(uvBytes);
    }

    public FloatBuffer xy() {
        return Objects.requireNonNull(xy);
    }

    public FloatBuffer uv() {
        return Objects.requireNonNull(uv);
    }

    /**
     * 确保当前处于兼容域，避免固定管线绘制在挂起的现代域状态下执行。
     */
    public static void ensureLegacyDomain() {
        BridgeSupport.flareHost().stateTracker().ensureLegacy();
    }

    /**
     * 结合当前驱动档案与覆写开关计算环形流缓冲可用的能力快照，在需规避持久映射的驱动上自动关闭 bufferStorage。
     */
    public static GlCapabilitiesProfile effectiveRingCapabilities(final FlareGlHost host) {
        final GlCapabilitiesProfile caps = host.capabilities();
        return BridgeSupport.isPersistentBufferMappingDisabled() ? caps.withoutBufferStorage() : caps;
    }

    /**
     * 绘制 2D 分离缓冲顶点数组（pos + uv + color）。
     * 在渲染线程队列路径且未处于显示列表编译时，将三段连续切片块拷贝到流式 VBO 再提交绘制；
     * 显示列表编译、非队列直调或超过单段容量时回退到客户端内存指针路径。
     * 方法退出前保证把 {@code GL_ARRAY_BUFFER} 精确恢复到调用前的执行侧绑定。
     */
    public static void drawSeparateArrays(final int mode,
                                          final int count,
                                          final ByteBuffer posBytes,
                                          final FloatBuffer positions,
                                          final ByteBuffer uvBytes,
                                          final FloatBuffer texCoords,
                                          final ByteBuffer colors,
                                          final boolean queued,
                                          final boolean resetClientVertexArrays,
                                          final boolean enableClientStates,
                                          final boolean compilingDisplayList,
                                          final @Nullable PointerSnapshot normal) {
        final GlBackend backend = GlBackend.lwjgl3();
        if (!queued) {
            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            applyNormalAndUnbindArrayBuffer(backend, 0, normal);
            if (enableClientStates) {
                LegacyFixedFunctionDraw.enableTexturedColorVertexArrays();
            }
            LegacyFixedFunctionDraw.setSeparate2dMemoryPointers(colors, positions, texCoords);
            LegacyFixedFunctionDraw.drawArraysOrCompileDisplayList(mode, count, compilingDisplayList);
            return;
        }
        ensureLegacyDomain();
        final int initialBinding = BridgeSupport.executedArrayBufferBinding();
        int currentBinding = initialBinding;
        try {
            if (resetClientVertexArrays) {
                LegacyFixedFunctionDraw.resetClientVertexArraysExt();
                currentBinding = 0;
            }
            if (enableClientStates) {
                LegacyFixedFunctionDraw.enableTexturedColorVertexArrays();
            }
            if (normal != null) {
                final int required = normal.data == null ? normal.vboId : 0;
                if (currentBinding != required) {
                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, required);
                    currentBinding = required;
                }
                normal.apply();
            }

            final long totalBytesL = (long) count * 20L;
            final StreamingRingBuffer ring = !compilingDisplayList && totalBytesL > 0L
                    ? acquireStreamRingBuffer()
                    : null;
            if (ring != null && totalBytesL <= ring.segmentSizeBytes()) {
                final int posByteLen = count * 8;
                final int uvByteLen = count * 8;
                final int colorByteLen = count * 4;
                pendingPosBytes = posBytes;
                pendingUvBytes = uvBytes;
                pendingColorBytes = colors;
                pendingPosByteLen = posByteLen;
                pendingUvByteLen = uvByteLen;
                pendingColorByteLen = colorByteLen;
                final int bindingBeforeUpload = currentBinding;
                final RingSlice slice;
                try {
                    // 标记绑定未知，防止 write 内部初始化或 orphan 抛异常后遗漏还原。
                    currentBinding = -1;
                    slice = ring.write((int) totalBytesL, 4, SEPARATE_WRITER);
                } finally {
                    pendingPosBytes = null;
                    pendingUvBytes = null;
                    pendingColorBytes = null;
                }
                final int vboId = slice.bufferId();
                currentBinding = ring.lastUploadBoundArrayBuffer() ? vboId : bindingBeforeUpload;
                if (currentBinding != vboId) {
                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, vboId);
                    currentBinding = vboId;
                }
                final long posOff = slice.byteOffset();
                final long uvOff = posOff + posByteLen;
                final long colorOff = uvOff + uvByteLen;
                LegacyFixedFunctionDraw.setSeparate2dVboPointers(posOff, uvOff, colorOff);
                backend.drawArrays(mode, 0, count);
            } else {
                if (ring != null && !oversizedBatchLogged) {
                    oversizedBatchLogged = true;
                    LOGGER.warn("[SSOptimizer] 客户端顶点数组单批字节数 (" + totalBytesL
                            + ") 超过流式 VBO 单段容量 (" + ring.segmentSizeBytes() + ")，回退客户端内存指针路径");
                }
                if (currentBinding != 0) {
                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                    currentBinding = 0;
                }
                LegacyFixedFunctionDraw.setSeparate2dMemoryPointers(colors, positions, texCoords);
                LegacyFixedFunctionDraw.drawArraysOrCompileDisplayList(mode, count, compilingDisplayList);
            }
        } finally {
            if (currentBinding != initialBinding) {
                backend.bindBuffer(GL15.GL_ARRAY_BUFFER, initialBinding);
            }
        }
    }

    /**
     * 绘制 2D 交错缓冲顶点数组（pos2f + uv2f + color4ub）。
     * 在渲染线程队列路径且未处于显示列表编译时上传至流式 VBO 并按字节偏移绑定指针；
     * 退出前保证将 {@code GL_ARRAY_BUFFER} 恢复至调用前的执行侧绑定。
     */
    public static void drawInterleavedArrays(final int mode,
                                             final ByteBuffer vertices,
                                             final int count,
                                             final int stride,
                                             final boolean queued,
                                             final boolean compilingDisplayList,
                                             final @Nullable PointerSnapshot normal) {
        final GlBackend backend = GlBackend.lwjgl3();
        if (!queued) {
            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            applyNormalAndUnbindArrayBuffer(backend, 0, normal);
            LegacyFixedFunctionDraw.enableTexturedColorVertexArrays();
            LegacyFixedFunctionDraw.setInterleaved2dMemoryPointers(vertices, stride);
            LegacyFixedFunctionDraw.drawArraysOrCompileDisplayList(mode, count, compilingDisplayList);
            return;
        }
        ensureLegacyDomain();
        final int initialBinding = BridgeSupport.executedArrayBufferBinding();
        int currentBinding = initialBinding;
        try {
            LegacyFixedFunctionDraw.enableTexturedColorVertexArrays();
            if (normal != null) {
                final int required = normal.data == null ? normal.vboId : 0;
                if (currentBinding != required) {
                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, required);
                    currentBinding = required;
                }
                normal.apply();
            }

            final long totalBytesL = (long) count * (long) stride;
            final StreamingRingBuffer ring = !compilingDisplayList && totalBytesL > 0L
                    ? acquireStreamRingBuffer()
                    : null;
            if (ring != null && totalBytesL <= ring.segmentSizeBytes()) {
                final int bindingBeforeUpload = currentBinding;
                currentBinding = -1;
                final RingSlice slice = ring.upload(vertices, 0, (int) totalBytesL, stride);
                final int vboId = slice.bufferId();
                currentBinding = ring.lastUploadBoundArrayBuffer() ? vboId : bindingBeforeUpload;
                if (currentBinding != vboId) {
                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, vboId);
                    currentBinding = vboId;
                }
                LegacyFixedFunctionDraw.setInterleavedPos2Uv2Color4Pointers(stride, slice.byteOffset());
                backend.drawArrays(mode, 0, count);
            } else {
                if (ring != null && !oversizedBatchLogged) {
                    oversizedBatchLogged = true;
                    LOGGER.warn("[SSOptimizer] 交错顶点数组单批字节数 (" + totalBytesL
                            + ") 超过流式 VBO 单段容量 (" + ring.segmentSizeBytes() + ")，回退客户端内存指针路径");
                }
                if (currentBinding != 0) {
                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                    currentBinding = 0;
                }
                LegacyFixedFunctionDraw.setInterleaved2dMemoryPointers(vertices, stride);
                LegacyFixedFunctionDraw.drawArraysOrCompileDisplayList(mode, count, compilingDisplayList);
            }
        } finally {
            if (currentBinding != initialBinding) {
                backend.bindBuffer(GL15.GL_ARRAY_BUFFER, initialBinding);
            }
        }
    }

    private static StreamingRingBuffer acquireStreamRingBuffer() {
        return BridgeSupport.flareHost().streamingBuffer();
    }

    private static void writeSeparateToRing(final ByteBuffer dst, final int dstOffset) {
        dst.put(dstOffset, Objects.requireNonNull(pendingPosBytes), 0, pendingPosByteLen);
        final int uvDst = dstOffset + pendingPosByteLen;
        dst.put(uvDst, Objects.requireNonNull(pendingUvBytes), 0, pendingUvByteLen);
        dst.put(uvDst + pendingUvByteLen, Objects.requireNonNull(pendingColorBytes), 0, pendingColorByteLen);
    }

    private static void applyNormalAndUnbindArrayBuffer(final GlBackend backend,
                                                        final int currentBinding,
                                                        final @Nullable PointerSnapshot normal) {
        int binding = currentBinding;
        if (normal != null) {
            final int required = normal.data == null ? normal.vboId : 0;
            if (binding != required) {
                backend.bindBuffer(GL15.GL_ARRAY_BUFFER, required);
                binding = required;
            }
            try {
                normal.apply();
            } finally {
                if (binding != 0) {
                    backend.bindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                }
            }
        } else if (binding != 0) {
            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        }
    }

}

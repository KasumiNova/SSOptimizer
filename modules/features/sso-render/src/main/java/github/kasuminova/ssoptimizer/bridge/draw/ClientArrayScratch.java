package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.ssoptimizer.bridge.batch.PointerSnapshot;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.util.math.MathBits;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.EXTDirectStateAccess;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

public final class ClientArrayScratch {
    private static final Logger LOGGER = Logger.getLogger(ClientArrayScratch.class);
    private static final int RING_SEGMENTS = 3;
    private static final int RING_SEGMENT_BYTES = 4 * 1024 * 1024;

    private static StreamingRingBuffer streamRingBuffer;
    private static Object streamRingContextToken;
    private static int streamRingDeviceEpoch = -1;
    private static boolean oversizedBatchLogged;

    private static ByteBuffer pendingPosBytes;
    private static ByteBuffer pendingUvBytes;
    private static ByteBuffer pendingColorBytes;
    private static int pendingPosByteLen;
    private static int pendingUvByteLen;
    private static int pendingColorByteLen;
    private static final StreamingRingBuffer.BufferWriter SEPARATE_WRITER = ClientArrayScratch::writeSeparateToRing;

    private ByteBuffer colors;
    private ByteBuffer xyBytes;
    private ByteBuffer uvBytes;
    private FloatBuffer xy;
    private FloatBuffer uv;

    public void ensureVertexCapacity(final int vertices) {
        if (colors != null && colors.capacity() >= vertices * 4) {
            return;
        }
        final int capacity = MathBits.nextPowerOfTwo(Math.max(32, vertices));
        colors = ByteBuffer.allocateDirect(capacity * 4).order(ByteOrder.nativeOrder());
        xyBytes = ByteBuffer.allocateDirect(capacity * 2 * Float.BYTES).order(ByteOrder.nativeOrder());
        uvBytes = ByteBuffer.allocateDirect(capacity * 2 * Float.BYTES).order(ByteOrder.nativeOrder());
        xy = xyBytes.asFloatBuffer();
        uv = uvBytes.asFloatBuffer();
    }

    public void clear() {
        colors.clear();
        xy.clear();
        uv.clear();
    }

    public void flip() {
        colors.flip();
        xy.flip();
        uv.flip();
    }

    public void put(final float x, final float y, final float u, final float v, final int rgba) {
        xy.put(x).put(y);
        uv.put(u).put(v);
        colors.put((byte) (rgba >>> 24)).put((byte) (rgba >>> 16)).put((byte) (rgba >>> 8)).put((byte) rgba);
    }

    public ByteBuffer colors() {
        return colors;
    }

    public ByteBuffer xyBytes() {
        return xyBytes;
    }

    public ByteBuffer uvBytes() {
        return uvBytes;
    }

    public FloatBuffer xy() {
        return xy;
    }

    public FloatBuffer uv() {
        return uv;
    }

    /** 确保当前处于兼容域，避免固定管线绘制在挂起的现代域状态下执行。 */
    public static void ensureLegacyDomain() {
        BridgeSupport.flareDevice().stateTracker().ensureLegacy();
    }

    /** 结合当前驱动档案计算环形流缓冲可用的能力快照，在需规避持久映射的驱动上自动关闭 bufferStorage。 */
    public static GlCapabilitiesProfile effectiveRingCapabilities(final FlareDevice device) {
        final GlCapabilitiesProfile caps = device.capabilities();
        if (!caps.bufferStorage() || !BridgeSupport.driverProfile().avoidPersistentBufferMapping()) {
            return caps;
        }
        return new GlCapabilitiesProfile(
                caps.gl33(),
                caps.baseInstance(),
                false,
                caps.directStateAccess(),
                caps.bindlessTexture(),
                caps.maxTextureImageUnits(),
                caps.maxCombinedTextureImageUnits(),
                caps.maxAttribStackDepth(),
                caps.maxTextureStackDepth(),
                caps.vendor(),
                caps.renderer()
        );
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
                                          final PointerSnapshot normal) {
        if (!queued) {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            applyNormalAndUnbindArrayBuffer(0, normal);
            if (enableClientStates) {
                enableColorVertexTexCoordArrays();
            }
            bindSeparatePointers(colors, positions, texCoords);
            drawArrays(mode, count, compilingDisplayList);
            return;
        }
        ensureLegacyDomain();
        final int initialBinding = BridgeSupport.executedArrayBufferBinding();
        int currentBinding = initialBinding;
        try {
            if (resetClientVertexArrays) {
                EXTDirectStateAccess.glClientAttribDefaultEXT(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
                GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
                currentBinding = 0;
            }
            if (enableClientStates) {
                enableColorVertexTexCoordArrays();
            }
            if (normal != null) {
                final int required = normal.data == null ? normal.vboId : 0;
                if (currentBinding != required) {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, required);
                    currentBinding = required;
                }
                normal.apply();
            }

            final long totalBytesL = (long) count * 20L;
            final StreamingRingBuffer ring = !compilingDisplayList && totalBytesL > 0L
                    ? acquireStreamRingBuffer() : null;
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
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vboId);
                    currentBinding = vboId;
                }
                final long posOff = slice.byteOffset();
                final long uvOff = posOff + posByteLen;
                final long colorOff = uvOff + uvByteLen;
                GL11.glVertexPointer(2, GL11.GL_FLOAT, 0, posOff);
                GL11.glTexCoordPointer(2, GL11.GL_FLOAT, 0, uvOff);
                GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, 0, colorOff);
                GL11.glDrawArrays(mode, 0, count);
            } else {
                if (ring != null && !oversizedBatchLogged) {
                    oversizedBatchLogged = true;
                    LOGGER.warn("[SSOptimizer] 客户端顶点数组单批字节数 (" + totalBytesL
                            + ") 超过流式 VBO 单段容量 (" + ring.segmentSizeBytes() + ")，回退客户端内存指针路径");
                }
                if (currentBinding != 0) {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                    currentBinding = 0;
                }
                bindSeparatePointers(colors, positions, texCoords);
                drawArrays(mode, count, compilingDisplayList);
            }
        } finally {
            if (currentBinding != initialBinding) {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, initialBinding);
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
                                             final PointerSnapshot normal) {
        if (!queued) {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            applyNormalAndUnbindArrayBuffer(0, normal);
            enableColorVertexTexCoordArrays();
            bindInterleavedPointers(vertices, stride);
            drawArrays(mode, count, compilingDisplayList);
            return;
        }
        ensureLegacyDomain();
        final int initialBinding = BridgeSupport.executedArrayBufferBinding();
        int currentBinding = initialBinding;
        try {
            enableColorVertexTexCoordArrays();
            if (normal != null) {
                final int required = normal.data == null ? normal.vboId : 0;
                if (currentBinding != required) {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, required);
                    currentBinding = required;
                }
                normal.apply();
            }

            final long totalBytesL = (long) count * (long) stride;
            final StreamingRingBuffer ring = !compilingDisplayList && totalBytesL > 0L
                    ? acquireStreamRingBuffer() : null;
            if (ring != null && totalBytesL <= ring.segmentSizeBytes()) {
                final int bindingBeforeUpload = currentBinding;
                currentBinding = -1;
                final RingSlice slice = ring.upload(vertices, 0, (int) totalBytesL, stride);
                final int vboId = slice.bufferId();
                currentBinding = ring.lastUploadBoundArrayBuffer() ? vboId : bindingBeforeUpload;
                if (currentBinding != vboId) {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vboId);
                    currentBinding = vboId;
                }
                final long base = slice.byteOffset();
                GL11.glVertexPointer(2, GL11.GL_FLOAT, stride, base);
                GL11.glTexCoordPointer(2, GL11.GL_FLOAT, stride, base + 8L);
                GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, stride, base + 16L);
                GL11.glDrawArrays(mode, 0, count);
            } else {
                if (ring != null && !oversizedBatchLogged) {
                    oversizedBatchLogged = true;
                    LOGGER.warn("[SSOptimizer] 交错顶点数组单批字节数 (" + totalBytesL
                            + ") 超过流式 VBO 单段容量 (" + ring.segmentSizeBytes() + ")，回退客户端内存指针路径");
                }
                if (currentBinding != 0) {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                    currentBinding = 0;
                }
                bindInterleavedPointers(vertices, stride);
                drawArrays(mode, count, compilingDisplayList);
            }
        } finally {
            if (currentBinding != initialBinding) {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, initialBinding);
            }
        }
    }

    private static StreamingRingBuffer acquireStreamRingBuffer() {
        final FlareDevice device = BridgeSupport.flareDevice();
        final Object token = BridgeSupport.mainGlContextToken();
        final int epoch = device.contextEpoch();
        if (streamRingBuffer == null) {
            streamRingBuffer = StreamingRingBuffer.create(
                    device.backend(),
                    () -> effectiveRingCapabilities(device),
                    RING_SEGMENT_BYTES * RING_SEGMENTS,
                    RING_SEGMENTS);
            streamRingContextToken = token;
            streamRingDeviceEpoch = epoch;
        } else if (streamRingContextToken != token || streamRingDeviceEpoch != epoch) {
            streamRingBuffer.onContextRecreated();
            streamRingContextToken = token;
            streamRingDeviceEpoch = epoch;
        }
        return streamRingBuffer;
    }

    private static void writeSeparateToRing(final ByteBuffer dst, final int dstOffset) {
        dst.put(dstOffset, pendingPosBytes, 0, pendingPosByteLen);
        final int uvDst = dstOffset + pendingPosByteLen;
        dst.put(uvDst, pendingUvBytes, 0, pendingUvByteLen);
        dst.put(uvDst + pendingUvByteLen, pendingColorBytes, 0, pendingColorByteLen);
    }

    private static void applyNormalAndUnbindArrayBuffer(final int currentBinding, final PointerSnapshot normal) {
        int binding = currentBinding;
        if (normal != null) {
            final int required = normal.data == null ? normal.vboId : 0;
            if (binding != required) {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, required);
                binding = required;
            }
            try {
                normal.apply();
            } finally {
                if (binding != 0) {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                }
            }
        } else if (binding != 0) {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        }
    }

    private static void enableColorVertexTexCoordArrays() {
        GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
    }

    private static void bindSeparatePointers(final ByteBuffer colors, final FloatBuffer xy, final FloatBuffer uv) {
        GL11.glColorPointer(4, true, 0, colors);
        GL11.glVertexPointer(2, 0, xy);
        GL11.glTexCoordPointer(2, 0, uv);
    }

    private static void bindInterleavedPointers(final ByteBuffer vertices, final int stride) {
        vertices.position(0);
        GL11.glVertexPointer(2, GL11.GL_FLOAT, stride, vertices);
        vertices.position(8);
        GL11.glTexCoordPointer(2, GL11.GL_FLOAT, stride, vertices);
        vertices.position(16);
        GL11.glColorPointer(4, true, stride, vertices);
    }

    private static void drawArrays(final int mode, final int count, final boolean compilingDisplayList) {
        if (compilingDisplayList) {
            // 显示列表编译期间按值录制顶点，避免列表引用后续被复用的客户端数组。
            GL11.glBegin(mode);
            try {
                for (int i = 0; i < count; i++) {
                    GL11.glArrayElement(i);
                }
            } finally {
                GL11.glEnd();
            }
        } else {
            GL11.glDrawArrays(mode, 0, count);
        }
    }
}

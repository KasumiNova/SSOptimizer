package github.kasuminova.flare2d.memory;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 {@link StreamingRingBuffer#write(int, int, StreamingRingBuffer.BufferWriter, RingSliceCursor)} 在持久映射、
 * 动态映射与 glBufferSubData 回退三条路径上与旧 {@code write(...)} 的字段与内容一致性，以及游标复用不互相污染。
 */
final class StreamingRingBufferCursorTest {

    @Test
    void cursorWriteMatchesLegacyWriteAcrossConsecutivePersistentWrites() {
        final CursorTestBackend backend = new CursorTestBackend(persistentCaps());
        final CursorTestBackend legacyBackend = new CursorTestBackend(persistentCaps());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(backend, backend::probeCapabilities, 256, 4);
             StreamingRingBuffer legacyRing = StreamingRingBuffer.create(legacyBackend, legacyBackend::probeCapabilities, 256, 4)) {
            final RingSliceCursor first = new RingSliceCursor();
            final RingSliceCursor second = new RingSliceCursor();
            final int[][] requests = {{16, 16}, {32, 16}, {48, 16}};
            final List<RingSlice> legacySlices = new ArrayList<>();
            for (int i = 0; i < requests.length; i++) {
                final int length = requests[i][0];
                final int stride = requests[i][1];
                final byte fill = (byte) (0x10 + i);
                final RingSliceCursor cursor = i == 0 ? first : second;
                ring.write(length, stride, (dst, baseOff) -> fillRange(dst, baseOff, length, fill), cursor);
                final RingSlice legacy = legacyRing.write(length, stride, (dst, baseOff) -> fillRange(dst, baseOff, length, fill));
                legacySlices.add(legacy);
                assertMatches(legacy, cursor);
                assertTrue(cursor.persistent(), "persistent 路径必须标记 persistent=true");
                // 持久映射写入不重新绑定 VBO，因此只有初始化首笔会置位 lastUploadBoundArrayBuffer。
                assertEquals(i == 0, ring.lastUploadBoundArrayBuffer());
            }
            // first 游标在第一笔写入后未被后续写入（写入 second）污染。
            final RingSlice firstLegacy = legacySlices.get(0);
            assertMatches(firstLegacy, first);
            assertTrue(first.persistent());
            assertEquals(0, first.byteOffset());
            assertEquals(0, first.baseElement());
            assertEquals(16, first.byteLength());
            // second 游标反映最后一笔写入。
            assertMatches(legacySlices.get(2), second);
            assertEquals(64, second.byteOffset());
            assertEquals(4, second.baseElement());
            assertEquals(48, second.byteLength());
            // 旧 write(...) 返回的独立不可变 record 不受后续 cursor 写入影响。
            assertEquals(0, firstLegacy.byteOffset());
            assertEquals(16, firstLegacy.byteLength());
            assertEquals(1, legacySlices.get(1).baseElement());
            assertEquals(16, legacySlices.get(1).byteOffset());
            // VBO 内容逐字节验证。
            final ByteBuffer vbo = backend.buffers.get(second.bufferId());
            for (int i = 0; i < 16; i++) {
                assertEquals((byte) 0x10, vbo.get(0 + i));
            }
            for (int i = 0; i < 32; i++) {
                assertEquals((byte) 0x11, vbo.get(16 + i));
            }
            for (int i = 0; i < 48; i++) {
                assertEquals((byte) 0x12, vbo.get(64 + i));
            }
            assertEquals(0, backend.bufferSubDataCount);
        }
    }

    @Test
    void cursorWriteMatchesLegacyWriteAcrossDynamicGl31MapWrites() {
        final CursorTestBackend backend = new CursorTestBackend(gl31NonPersistentCaps());
        final CursorTestBackend legacyBackend = new CursorTestBackend(gl31NonPersistentCaps());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(backend, backend::probeCapabilities, 256, 4);
             StreamingRingBuffer legacyRing = StreamingRingBuffer.create(legacyBackend, legacyBackend::probeCapabilities, 256, 4)) {
            final RingSliceCursor cursor = new RingSliceCursor();
            final int[][] requests = {{8, 8}, {60, 20}, {96, 48}};
            final List<RingSlice> legacySlices = new ArrayList<>();
            for (int i = 0; i < requests.length; i++) {
                final int length = requests[i][0];
                final int stride = requests[i][1];
                final byte fill = (byte) (0x20 + i);
                ring.write(length, stride, (dst, baseOff) -> fillRange(dst, baseOff, length, fill), cursor);
                final RingSlice legacy = legacyRing.write(length, stride, (dst, baseOff) -> fillRange(dst, baseOff, length, fill));
                legacySlices.add(legacy);
                assertMatches(legacy, cursor);
                assertFalse(cursor.persistent(), "dynamic 路径必须标记 persistent=false");
                assertTrue(ring.lastUploadBoundArrayBuffer());
            }
            assertEquals(0, first(legacySlices).byteOffset());
            assertEquals(20, legacySlices.get(1).byteOffset());
            assertEquals(1, legacySlices.get(1).baseElement());
            assertEquals(96, legacySlices.get(2).byteOffset());
            assertEquals(2, legacySlices.get(2).baseElement());
            assertEquals(0, first(legacySlices).baseElement());
            assertEquals(8, first(legacySlices).byteLength());
            assertEquals(3, backend.mapCount);
            assertEquals(3, backend.unmapCount);
            assertEquals(0, backend.bufferSubDataCount);
            final ByteBuffer vbo = backend.buffers.get(cursor.bufferId());
            for (int i = 0; i < 96; i++) {
                assertEquals((byte) 0x22, vbo.get(96 + i));
            }
        }
    }

    @Test
    void cursorWriteMatchesLegacyWriteAcrossFallbackSubDataWrites() {
        final CursorTestBackend backend = new CursorTestBackend(gl21Caps());
        final CursorTestBackend legacyBackend = new CursorTestBackend(gl21Caps());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(backend, backend::probeCapabilities, 256, 4);
             StreamingRingBuffer legacyRing = StreamingRingBuffer.create(legacyBackend, legacyBackend::probeCapabilities, 256, 4)) {
            final RingSliceCursor cursor = new RingSliceCursor();
            final int[] lengths = {16, 32, 64};
            for (int i = 0; i < lengths.length; i++) {
                final int length = lengths[i];
                final byte fill = (byte) (0x30 + i);
                ring.write(length, 16, (dst, baseOff) -> fillRange(dst, baseOff, length, fill), cursor);
                final RingSlice legacy = legacyRing.write(length, 16, (dst, baseOff) -> fillRange(dst, baseOff, length, fill));
                assertMatches(legacy, cursor);
                assertFalse(cursor.persistent());
                assertEquals(0, cursor.byteOffset());
                assertEquals(0, cursor.baseElement());
                assertEquals(length, cursor.byteLength());
                assertEquals(i + 1, backend.bufferSubDataCount);
                final ByteBuffer vbo = backend.buffers.get(cursor.bufferId());
                for (int b = 0; b < length; b++) {
                    assertEquals(fill, vbo.get(b));
                }
            }
            assertEquals(0, backend.mapCount);
            assertEquals(0, backend.unmapCount);
        }
    }

    @Test
    void cursorSetResetAndLegacyRecordImmutability() {
        final RingSliceCursor cursor = new RingSliceCursor();
        assertEquals(0, cursor.bufferId());
        assertEquals(0, cursor.byteOffset());
        assertEquals(0, cursor.byteLength());
        assertEquals(0, cursor.baseElement());
        assertFalse(cursor.persistent());
        assertSame(cursor, cursor.set(7, 64, 128, 4, true));
        assertEquals(7, cursor.bufferId());
        assertEquals(64, cursor.byteOffset());
        assertEquals(128, cursor.byteLength());
        assertEquals(4, cursor.baseElement());
        assertTrue(cursor.persistent());
        cursor.reset();
        assertEquals(0, cursor.bufferId());
        assertEquals(0, cursor.byteOffset());
        assertEquals(0, cursor.byteLength());
        assertEquals(0, cursor.baseElement());
        assertFalse(cursor.persistent());

        final RingSlice record = new RingSlice(1, 2, 3, 4, true);
        assertTrue(record instanceof RingSliceView);
        final RingSliceView view = record;
        assertEquals(1, view.bufferId());
        assertEquals(2, view.byteOffset());
        assertEquals(3, view.byteLength());
        assertEquals(4, view.baseElement());
        assertTrue(view.persistent());
        cursor.set(9, 99, 999, 9, false);
        assertEquals(1, record.bufferId());
        assertEquals(2, record.byteOffset());
        assertEquals(3, record.byteLength());
        assertEquals(4, record.baseElement());
        assertTrue(record.persistent());
        assertNotSame(cursor, record);
    }

    @Test
    void defaultCursorWriteDelegatesToLegacyWrite() {
        final RingSliceCursor cursor = new RingSliceCursor();
        final StreamingRingBuffer stub = new LegacyOnlyRingBuffer();
        stub.write(24, 8, (dst, baseOff) -> { }, cursor);
        assertEquals(42, cursor.bufferId());
        assertEquals(8, cursor.byteOffset());
        assertEquals(24, cursor.byteLength());
        assertEquals(1, cursor.baseElement());
        assertTrue(cursor.persistent());
    }

    @Test
    void legacyThreeArgWriteReturnMatchesCursorWriteWithoutExtraCursorAllocation() {
        final CursorTestBackend backend = new CursorTestBackend(persistentCaps());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(backend, backend::probeCapabilities, 1024, 4)) {
            final RingSliceCursor cursor = new RingSliceCursor();
            final RingSlice first = ring.write(16, 16, (dst, baseOff) -> fillRange(dst, baseOff, 16, (byte) 0x41));
            assertEquals(0, first.byteOffset());
            assertEquals(16, first.byteLength());
            assertEquals(0, first.baseElement());
            assertTrue(first.persistent());

            final RingSlice second = ring.write(32, 16, (dst, baseOff) -> fillRange(dst, baseOff, 32, (byte) 0x42));
            assertEquals(16, second.byteOffset());
            assertEquals(32, second.byteLength());
            assertEquals(1, second.baseElement());
            assertTrue(second.persistent());
            ring.write(32, 16, (dst, baseOff) -> fillRange(dst, baseOff, 32, (byte) 0x42), cursor);
            assertTrue(cursor.persistent());
            assertEquals(48, cursor.byteOffset());
            assertEquals(32, cursor.byteLength());
            assertEquals(3, cursor.baseElement());
            // 3 参 write 返回的 RingSlice 不受后续 cursor 写入影响。
            assertEquals(16, second.byteOffset());
            assertEquals(32, second.byteLength());
            assertEquals(1, second.baseElement());

            // 3 参 write 不得分配额外 RingSliceCursor：每次调用仅允许 1 个 RingSlice record 级别分配。
            final java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();
            if (bean instanceof com.sun.management.ThreadMXBean sun) {
                for (int w = 0; w < 200; w++) {
                    ring.write(16, 16, (dst, baseOff) -> { });
                }
                final long before = sun.getThreadAllocatedBytes(Thread.currentThread().getId());
                for (int i = 0; i < 1000; i++) {
                    ring.write(16, 16, (dst, baseOff) -> { });
                }
                final long after = sun.getThreadAllocatedBytes(Thread.currentThread().getId());
                // 每次约 40-56 字节的 RingSlice record；额外 RingSliceCursor 会让该值翻倍以上。
                final long perCall = (after - before) / 1000L;
                assertTrue(perCall < 200L, "每次 3 参 write 的分配字节过高，疑似额外 RingSliceCursor 分配: " + perCall);
            }
        }
    }

    @Test
    void legacyWriteKeepsIndependentReturnedSliceAcrossConsecutiveWrites() {
        final CursorTestBackend backend = new CursorTestBackend(persistentCaps());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(backend, backend::probeCapabilities, 256, 4)) {
            final RingSlice a = ring.write(16, 16, (dst, baseOff) -> fillRange(dst, baseOff, 16, (byte) 0x61));
            final RingSlice b = ring.write(32, 16, (dst, baseOff) -> fillRange(dst, baseOff, 32, (byte) 0x62));
            assertEquals(0, a.byteOffset());
            assertEquals(16, a.byteLength());
            assertEquals(16, b.byteOffset());
            assertEquals(32, b.byteLength());
            assertEquals(1, b.baseElement());
        }
    }

    private static RingSlice first(final List<RingSlice> slices) {
        return slices.get(0);
    }

    private static void assertMatches(final RingSlice legacy, final RingSliceView actual) {
        assertEquals(legacy.bufferId(), actual.bufferId(), "bufferId");
        assertEquals(legacy.byteOffset(), actual.byteOffset(), "byteOffset");
        assertEquals(legacy.byteLength(), actual.byteLength(), "byteLength");
        assertEquals(legacy.baseElement(), actual.baseElement(), "baseElement");
        assertEquals(legacy.persistent(), actual.persistent(), "persistent");
    }

    private static void fillRange(final ByteBuffer dst, final int baseOffset, final int length, final byte value) {
        for (int i = 0; i < length; i++) {
            dst.put(baseOffset + i, value);
        }
    }

    private static GlCapabilitiesProfile gl31NonPersistentCaps() {
        return new GlCapabilitiesProfile(true, false, false, false, false, false,
                8, 16, 16, 10, "Intel", "Intel UHD");
    }

    private static GlCapabilitiesProfile gl21Caps() {
        return new GlCapabilitiesProfile(false, false, false, false, false, false,
                8, 16, 16, 10, "Intel", "Intel HD");
    }

    private static GlCapabilitiesProfile persistentCaps() {
        return new GlCapabilitiesProfile(true, true, true, true, false, false,
                16, 32, 16, 10, "Fake", "Persistent");
    }

    /** 仅实现旧 write(...)，用于验证接口 default 重载委托语义。 */
    private static final class LegacyOnlyRingBuffer implements StreamingRingBuffer {
        @Override public RingSlice upload(byte[] data, int offset, int length) { return null; }
        @Override public RingSlice upload(byte[] data, int offset, int length, int elementStride) { return null; }
        @Override public RingSlice upload(ByteBuffer data, int srcOffset, int length, int elementStride) { return null; }
        @Override public RingSlice write(int length, int elementStride, BufferWriter writer) {
            return new RingSlice(42, 8, length, 8 / elementStride, true);
        }
        @Override public int ensureInitialized() { return 42; }
        @Override public int bufferId() { return 42; }
        @Override public boolean isPersistent() { return true; }
        @Override public int segmentSizeBytes() { return 64; }
        @Override public int segmentCount() { return 1; }
        @Override public int capacityBytes() { return 64; }
        @Override public boolean lastUploadBoundArrayBuffer() { return false; }
        @Override public void onContextRecreated() { }
        @Override public void close() { }
    }

    private static final class CursorTestBackend implements GlBackend {
        private final GlCapabilitiesProfile caps;
        private int nextBufferId = 100;
        private long nextSyncId = 1L;
        int currentArrayBuffer;
        int nextClientWaitStatus = GL32.GL_CONDITION_SATISFIED;
        final Map<Integer, ByteBuffer> buffers = new HashMap<>();
        final List<Long> bufferDataSizes = new ArrayList<>();
        int mapCount;
        int unmapCount;
        int bufferSubDataCount;

        CursorTestBackend(final GlCapabilitiesProfile caps) {
            this.caps = caps;
        }

        @Override public GlCapabilitiesProfile probeCapabilities() { return caps; }
        @Override public int createVertexArray() { return 1; }
        @Override public void bindVertexArray(int vao) { }
        @Override public void deleteVertexArray(int vao) { }
        @Override public void enableVertexAttribArray(int location) { }
        @Override public void vertexAttribPointer(int location, int components, int glType, boolean normalized, int strideBytes, long byteOffset) { }
        @Override public void vertexAttribIPointer(int location, int components, int glType, int strideBytes, long byteOffset) { }
        @Override public void vertexAttribDivisor(int location, int divisor) { }
        @Override public int createBuffer() { return nextBufferId++; }
        @Override public void bindBuffer(final int target, final int buffer) {
            if (target == GL15.GL_ARRAY_BUFFER) {
                currentArrayBuffer = buffer;
            }
        }
        @Override public void bufferData(final int target, final long sizeBytes, final int usage) {
            if (target == GL15.GL_ARRAY_BUFFER && currentArrayBuffer != 0) {
                bufferDataSizes.add(sizeBytes);
                buffers.put(currentArrayBuffer, ByteBuffer.allocate((int) sizeBytes).order(ByteOrder.nativeOrder()));
            }
        }
        @Override public void bufferData(final int target, final ByteBuffer data, final int usage) {
            bufferData(target, data.remaining(), usage);
        }
        @Override public void bufferStorage(final int target, final long sizeBytes, final int flags) {
            if (target == GL15.GL_ARRAY_BUFFER && currentArrayBuffer != 0) {
                buffers.put(currentArrayBuffer, ByteBuffer.allocate((int) sizeBytes).order(ByteOrder.nativeOrder()));
            }
        }
        @Override public ByteBuffer mapBufferRange(final int target, final long offset, final long length, final int accessFlags) {
            mapCount++;
            if (target != GL15.GL_ARRAY_BUFFER) {
                return null;
            }
            final ByteBuffer buf = buffers.get(currentArrayBuffer);
            if (buf == null) {
                return null;
            }
            return buf.slice((int) offset, (int) length).order(ByteOrder.nativeOrder());
        }
        @Override public void bufferSubData(final int target, final long offset, final ByteBuffer data) {
            bufferSubDataCount++;
            final ByteBuffer dst = buffers.get(currentArrayBuffer);
            if (dst != null) {
                final int len = data.remaining();
                final byte[] tmp = new byte[len];
                data.get(data.position(), tmp, 0, len);
                dst.put((int) offset, tmp, 0, len);
            }
        }
        @Override public void bufferSubData(final int target, final long offset, final byte[] data, final int srcOffset, final int length) {
            bufferSubDataCount++;
            final ByteBuffer dst = buffers.get(currentArrayBuffer);
            if (dst != null) {
                dst.put((int) offset, data, srcOffset, length);
            }
        }
        @Override public void unmapBuffer(final int target) { unmapCount++; }
        @Override public void bindBufferBase(int target, int index, int buffer) { }
        @Override public void copyBufferSubData(int readTarget, int writeTarget, long readOffset, long writeOffset, long sizeBytes) { }
        @Override public void deleteBuffer(int buffer) { buffers.remove(buffer); }
        @Override public long fenceSync() { return nextSyncId++; }
        @Override public int clientWaitSync(long sync, int flags, long timeoutNanos) { return nextClientWaitStatus; }
        @Override public void deleteSync(long sync) { }
        @Override public int compileShader(int shaderType, String source) { return 1; }
        @Override public int linkProgram(int vertexShader, int fragmentShader, List<String> fragDataOutputs) { return 1; }
        @Override public void deleteShader(int shader) { }
        @Override public int getUniformLocation(int program, String name) { return 1; }
        @Override public void uniform1i(int location, int value) { }
        @Override public void uniform4i(int location, int x, int y, int z, int w) { }
        @Override public int getUniformBlockIndex(int program, String blockName) { return 0; }
        @Override public void uniformBlockBinding(int program, int blockIndex, int bindingPoint) { }
        @Override public void uniform1f(int location, float value) { }
        @Override public void uniform2f(int location, float x, float y) { }
        @Override public void uniform3f(int location, float x, float y, float z) { }
        @Override public void uniform4f(int location, float x, float y, float z, float w) { }
        @Override public void uniformMatrix4fv(int location, boolean transpose, float[] matrix) { }
        @Override public void useProgram(int program) { }
        @Override public void deleteProgram(int program) { }
        @Override public void enable(int capability) { }
        @Override public void disable(int capability) { }
        @Override public void blendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) { }
        @Override public void blendEquationSeparate(int modeRgb, int modeAlpha) { }
        @Override public void alphaFunc(int func, float ref) { }
        @Override public void activeTexture(int textureUnit) { }
        @Override public int createTexture() { return 1; }
        @Override public void deleteTexture(int textureId) { }
        @Override public boolean isTexture(int textureId) { return textureId > 0; }
        @Override public void bindTexture(int target, int textureId) { }
        @Override public void bindTexture2d(int textureId) { }
        @Override public void texParameteri(int target, int pname, int param) { }
        @Override public void pixelStorei(int pname, int param) { }
        @Override public void texImage1dNull(int target, int level, int internalFormat, int width, int format, int type) { }
        @Override public void texSubImage1d(int target, int level, int xOffset, int width, int format, int type, ByteBuffer pixels) { }
        @Override public void texImage2dNull(int target, int level, int internalFormat, int width, int height, int format, int type) { }
        @Override public void texImage2d(int target, int level, int internalFormat, int width, int height, int format, int type, ByteBuffer pixels) { }
        @Override public void texSubImage2d(int target, int level, int xOffset, int yOffset, int width, int height, int format, int type, ByteBuffer pixels) { }
        @Override public void compressedTexImage2d(int target, int level, int internalFormat, int width, int height, ByteBuffer data) { }
        @Override public void generateMipmap(int target) { }
        @Override public void copyTexImage2d(int target, int level, int internalFormat, int x, int y, int width, int height, int border) { }
        @Override public void copyTexSubImage2d(int target, int level, int xOffset, int yOffset, int x, int y, int width, int height) { }
        @Override public int createFramebuffer() { return 1; }
        @Override public void bindFramebuffer(int target, int framebuffer) { }
        @Override public void deleteFramebuffer(int framebuffer) { }
        @Override public void framebufferTexture2d(int target, int attachment, int textarget, int texture, int level) { }
        @Override public void framebufferRenderbuffer(int target, int attachment, int renderbufferTarget, int renderbuffer) { }
        @Override public int checkFramebufferStatus(int target) { return GL30.GL_FRAMEBUFFER_COMPLETE; }
        @Override public void drawBuffers(int[] attachments) { }
        @Override public int createRenderbuffer() { return 1; }
        @Override public void bindRenderbuffer(int target, int renderbuffer) { }
        @Override public void renderbufferStorage(int target, int internalFormat, int width, int height) { }
        @Override public void renderbufferStorageMultisample(int target, int samples, int internalFormat, int width, int height) { }
        @Override public int getRenderbufferParameteri(int target, int pname) { return 0; }
        @Override public void deleteRenderbuffer(int renderbuffer) { }
        @Override public void blitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0, int dstX1, int dstY1, int mask, int filter) { }
        @Override public void viewport(int x, int y, int width, int height) { }
        @Override public void scissor(int x, int y, int width, int height) { }
        @Override public void clearColor(float red, float green, float blue, float alpha) { }
        @Override public void clearStencil(int value) { }
        @Override public void clear(int mask) { }
        @Override public void colorMask(boolean red, boolean green, boolean blue, boolean alpha) { }
        @Override public void colorMaski(int index, boolean red, boolean green, boolean blue, boolean alpha) { }
        @Override public void stencilMask(int mask) { }
        @Override public void stencilFunc(int func, int ref, int mask) { }
        @Override public void stencilOp(int sfail, int dpfail, int dppass) { }
        @Override public void drawBuffer(int mode) { }
        @Override public void readBuffer(int mode) { }
        @Override public void readPixels(int x, int y, int width, int height, int format, int type, ByteBuffer pixels) { }
        @Override public long getTextureHandleArb(int textureId) { return 0L; }
        @Override public void makeTextureHandleResidentArb(long handle) { }
        @Override public void makeTextureHandleNonResidentArb(long handle) { }
        @Override public int getError() { return GL11.GL_NO_ERROR; }
        @Override public boolean getBoolean(int pname) { return false; }
        @Override public String getString(int pname) { return ""; }
        @Override public int getInteger(int pname) { return 0; }
        @Override public void getIntegerv(int pname, int[] out) { }
        @Override public boolean isEnabled(int capability) { return false; }
        @Override public float getFloat(int pname) { return 0f; }
        @Override public void getFloatv(int pname, float[] out) { }
        @Override public void getBooleanv(int pname, boolean[] out) { }
        @Override public void drawArrays(int mode, int first, int count) { }
        @Override public void drawElements(int mode, int count, int type, long indicesOffset) { }
        @Override public void drawElementsBaseVertex(int mode, int count, int type, long indicesOffset, int baseVertex) { }
        @Override public void drawArraysInstanced(int mode, int first, int count, int instanceCount) { }
        @Override public void drawArraysInstancedBaseInstance(int mode, int first, int count, int instanceCount, int baseInstance) { }
    }
}

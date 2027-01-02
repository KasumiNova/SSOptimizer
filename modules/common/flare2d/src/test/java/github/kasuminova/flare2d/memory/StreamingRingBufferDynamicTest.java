package github.kasuminova.flare2d.memory;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import org.jspecify.annotations.Nullable;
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
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class StreamingRingBufferDynamicTest {

    private static final int EXPECTED_UNSYNC_FLAGS = GL30.GL_MAP_WRITE_BIT | GL30.GL_MAP_UNSYNCHRONIZED_BIT;

    @Test
    void alignUpAndGrowDynamicCapacityHandleBoundariesAndOverflow() {
        assertEquals(0, StreamingRingBufferImpl.alignUp(0, 20));
        assertEquals(20, StreamingRingBufferImpl.alignUp(20, 20));
        assertEquals(40, StreamingRingBufferImpl.alignUp(21, 20));
        assertEquals(96, StreamingRingBufferImpl.alignUp(80, 48));
        assertEquals(13, StreamingRingBufferImpl.alignUp(13, 1));
        assertEquals(-1, StreamingRingBufferImpl.alignUp(Integer.MAX_VALUE - 5, 16));

        assertEquals(256, StreamingRingBufferImpl.growDynamicCapacity(128, 200));
        assertEquals(512, StreamingRingBufferImpl.growDynamicCapacity(128, 512));
        assertEquals(Integer.MAX_VALUE, StreamingRingBufferImpl.growDynamicCapacity(1 << 30, Integer.MAX_VALUE));
    }

    @Test
    void gl31DynamicBufferAppendsLinearlyWithAlignmentAndOrphansFixedCapacityOnWrap() {
        final DynamicTestBackend backend = new DynamicTestBackend(gl31NonPersistentCaps());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(backend, backend::probeCapabilities, 256, 4)) {
            final RingSlice s1 = ring.upload(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, 0, 8, 8);
            assertFalse(s1.persistent());
            assertEquals(0, s1.byteOffset());
            assertEquals(0, s1.baseElement());
            assertTrue(ring.lastUploadBoundArrayBuffer());

            final ByteBuffer src = ByteBuffer.allocateDirect(60).order(ByteOrder.nativeOrder());
            src.putFloat(0, 12.5f);
            src.putFloat(56, 99.0f);
            src.position(4).limit(60);
            final RingSlice s2 = ring.upload(src, 0, 60, 20);
            assertEquals(4, src.position());
            assertEquals(60, src.limit());
            assertEquals(20, s2.byteOffset());
            assertEquals(1, s2.baseElement());

            final RingSlice s3 = ring.write(96, 48, (dst, off) -> {
                dst.putFloat(off, 7.25f);
                dst.putFloat(off + 92, 3.5f);
            });
            assertEquals(96, s3.byteOffset());
            assertEquals(2, s3.baseElement());

            assertEquals(List.of(256L), backend.bufferDataSizes);
            assertEquals(0, backend.bufferSubDataCount);
            assertEquals(3, backend.mapCount);
            assertEquals(3, backend.unmapCount);
            assertTrue(backend.mapAccessFlags.stream().allMatch(f -> f == EXPECTED_UNSYNC_FLAGS));

            final ByteBuffer vbo = Objects.requireNonNull(backend.buffers.get(s1.bufferId()));
            assertEquals(1, vbo.get(0));
            assertEquals(12.5f, vbo.getFloat(20));
            assertEquals(99.0f, vbo.getFloat(76));
            assertEquals(7.25f, vbo.getFloat(96));
            assertEquals(3.5f, vbo.getFloat(188));

            final RingSlice s4 = ring.write(80, 20, (dst, off) -> dst.putFloat(off, 55.0f));
            assertEquals(0, s4.byteOffset());
            assertEquals(0, s4.baseElement());
            assertEquals(List.of(256L, 256L), backend.bufferDataSizes);
            assertEquals(55.0f, Objects.requireNonNull(backend.buffers.get(s4.bufferId())).getFloat(0));
            assertEquals(4, backend.mapCount);
            assertEquals(4, backend.unmapCount);
        }
    }

    @Test
    void oversizedUploadExpandsDynamicCapacityAndSubsequentUploadsAppendWithinNewCapacity() {
        final DynamicTestBackend backend = new DynamicTestBackend(gl31NonPersistentCaps());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(backend, backend::probeCapabilities, 128, 2)) {
            final RingSlice big = ring.upload(new byte[300], 0, 300, 12);
            assertEquals(0, big.byteOffset());
            assertEquals(0, big.baseElement());
            assertEquals(512, ring.capacityBytes());
            assertEquals(List.of(128L, 512L), backend.bufferDataSizes);

            final RingSlice next = ring.upload(new byte[] {9, 8, 7, 6}, 0, 4, 4);
            assertEquals(300, next.byteOffset());
            assertEquals(75, next.baseElement());
            assertEquals(List.of(128L, 512L), backend.bufferDataSizes);
            assertEquals(9, Objects.requireNonNull(backend.buffers.get(next.bufferId())).get(300));
        }
    }

    @Test
    void mapBufferRangeNullDowngradesToFixedCapacityOrphanSubDataAndResetsOnContextRecreate() {
        final DynamicTestBackend backend = new DynamicTestBackend(gl31NonPersistentCaps());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(backend, backend::probeCapabilities, 256, 4)) {
            final RingSlice s1 = ring.upload(new byte[] {1, 2, 3, 4}, 0, 4, 4);
            assertEquals(0, s1.byteOffset());
            assertEquals(1, backend.mapCount);

            backend.failMapBufferRange = true;
            final RingSlice s2 = ring.write(16, 16, (dst, off) -> dst.putFloat(off, 33.0f));
            assertEquals(0, s2.byteOffset());
            assertEquals(0, s2.baseElement());
            assertEquals(2, backend.mapCount);
            assertEquals(1, backend.bufferSubDataCount);
            assertEquals(33.0f, Objects.requireNonNull(backend.buffers.get(s2.bufferId())).getFloat(0));

            final RingSlice s3 = ring.upload(new byte[] {5, 6, 7, 8}, 0, 4, 4);
            assertEquals(0, s3.byteOffset());
            assertEquals(2, backend.mapCount);
            assertEquals(2, backend.bufferSubDataCount);
            assertEquals(List.of(256L, 256L, 256L), backend.bufferDataSizes);

            backend.failMapBufferRange = false;
            ring.onContextRecreated();
            final RingSlice s4 = ring.upload(new byte[] {10, 11, 12, 13}, 0, 4, 4);
            final RingSlice s5 = ring.upload(new byte[] {14, 15, 16, 17}, 0, 4, 4);
            assertEquals(0, s4.byteOffset());
            assertEquals(4, s5.byteOffset());
            assertEquals(4, backend.mapCount);
        }
    }

    @Test
    void gl21ContextUsesFixedCapacityOrphanWithoutMapBufferRange() {
        final DynamicTestBackend backend = new DynamicTestBackend(gl21Caps());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(backend, backend::probeCapabilities, 256, 4)) {
            final RingSlice s1 = ring.upload(new byte[] {1, 2, 3, 4}, 0, 4, 4);
            final RingSlice s2 = ring.write(16, 16, (dst, off) -> dst.putFloat(off, 8.5f));
            assertEquals(0, s1.byteOffset());
            assertEquals(0, s2.byteOffset());
            assertEquals(0, backend.mapCount);
            assertEquals(2, backend.bufferSubDataCount);
            assertTrue(backend.bufferDataSizes.stream().allMatch(size -> size == 256L));
            assertEquals(8.5f, Objects.requireNonNull(backend.buffers.get(s2.bufferId())).getFloat(0));
        }
    }

    @Test
    void retiringPersistentBufferInitializesDynamicCapacityForLinearAppend() {
        final DynamicTestBackend backend = new DynamicTestBackend(persistentCaps());
        try (StreamingRingBuffer ring = StreamingRingBuffer.create(backend, backend::probeCapabilities, 128, 2)) {
            ring.upload(new byte[64], 0, 64, 4);
            ring.upload(new byte[64], 0, 64, 4);
            backend.nextClientWaitStatus = GL32.GL_TIMEOUT_EXPIRED;

            final RingSlice retiredFirst = ring.upload(new byte[] {7, 7, 7, 7}, 0, 4, 4);
            assertFalse(ring.isPersistent());
            assertEquals(0, retiredFirst.byteOffset());
            assertEquals(List.of(128L), backend.bufferDataSizes);

            final RingSlice retiredSecond = ring.upload(new byte[] {8, 8, 8, 8}, 0, 4, 4);
            assertEquals(4, retiredSecond.byteOffset());
            assertEquals(1, retiredSecond.baseElement());
            assertEquals(List.of(128L), backend.bufferDataSizes);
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

    private static final class DynamicTestBackend implements GlBackend {

        private final GlCapabilitiesProfile caps;

        private int  nextBufferId         = 100;
        private long nextSyncId           = 1L;
        int          currentArrayBuffer;
        boolean      failMapBufferRange;
        int          nextClientWaitStatus = GL32.GL_CONDITION_SATISFIED;

        final Map<Integer, ByteBuffer> buffers = new HashMap<>();

        final List<Long>    bufferDataSizes = new ArrayList<>();
        final List<Integer> mapAccessFlags  = new ArrayList<>();

        int mapCount;
        int unmapCount;
        int bufferSubDataCount;

        DynamicTestBackend(final GlCapabilitiesProfile caps) {
            this.caps = caps;
        }

        @Override
        public GlCapabilitiesProfile probeCapabilities() {
            return caps;
        }

        @Override
        public int createVertexArray() {
            return 1;
        }

        @Override
        public void bindVertexArray(int vao) {
        }

        @Override
        public void deleteVertexArray(int vao) {
        }

        @Override
        public void enableVertexAttribArray(int location) {
        }

        @Override
        public void vertexAttribPointer(int location, int components, int glType, boolean normalized, int strideBytes, long byteOffset) {
        }

        @Override
        public void vertexAttribIPointer(int location, int components, int glType, int strideBytes, long byteOffset) {
        }

        @Override
        public void vertexAttribDivisor(int location, int divisor) {
        }

        @Override
        public int createBuffer() {
            return nextBufferId++;
        }

        @Override
        public void bindBuffer(final int target, final int buffer) {
            if (target == GL15.GL_ARRAY_BUFFER) {
                currentArrayBuffer = buffer;
            }
        }

        @Override
        public void bufferData(final int target, final long sizeBytes, final int usage) {
            if (target == GL15.GL_ARRAY_BUFFER && currentArrayBuffer != 0) {
                bufferDataSizes.add(sizeBytes);
                buffers.put(currentArrayBuffer, ByteBuffer.allocate((int) sizeBytes).order(ByteOrder.nativeOrder()));
            }
        }

        @Override
        public void bufferData(final int target, final ByteBuffer data, final int usage) {
            bufferData(target, data.remaining(), usage);
        }

        @Override
        public void bufferStorage(final int target, final long sizeBytes, final int flags) {
            if (target == GL15.GL_ARRAY_BUFFER && currentArrayBuffer != 0) {
                buffers.put(currentArrayBuffer, ByteBuffer.allocate((int) sizeBytes).order(ByteOrder.nativeOrder()));
            }
        }

        @Override
        public @Nullable ByteBuffer mapBufferRange(final int target, final long offset, final long length, final int accessFlags) {
            mapCount++;
            mapAccessFlags.add(accessFlags);
            if (failMapBufferRange || target != GL15.GL_ARRAY_BUFFER) {
                return null;
            }
            final ByteBuffer buf = buffers.get(currentArrayBuffer);
            if (buf == null) {
                return null;
            }
            return buf.slice((int) offset, (int) length).order(ByteOrder.nativeOrder());
        }

        @Override
        public void bufferSubData(final int target, final long offset, final ByteBuffer data) {
            bufferSubDataCount++;
            final ByteBuffer dst = buffers.get(currentArrayBuffer);
            if (dst != null) {
                final int len = data.remaining();
                final byte[] tmp = new byte[len];
                data.get(data.position(), tmp, 0, len);
                dst.put((int) offset, tmp, 0, len);
            }
        }

        @Override
        public void bufferSubData(final int target, final long offset, final byte[] data, final int srcOffset, final int length) {
            bufferSubDataCount++;
            final ByteBuffer dst = buffers.get(currentArrayBuffer);
            if (dst != null) {
                dst.put((int) offset, data, srcOffset, length);
            }
        }

        @Override
        public void unmapBuffer(final int target) {
            unmapCount++;
        }

        @Override
        public void bindBufferBase(int target, int index, int buffer) {
        }

        @Override
        public void copyBufferSubData(int readTarget, int writeTarget, long readOffset, long writeOffset, long sizeBytes) {
        }

        @Override
        public void deleteBuffer(int buffer) {
            buffers.remove(buffer);
        }

        @Override
        public long fenceSync() {
            return nextSyncId++;
        }

        @Override
        public int clientWaitSync(long sync, int flags, long timeoutNanos) {
            return nextClientWaitStatus;
        }

        @Override
        public void deleteSync(long sync) {
        }

        @Override
        public int compileShader(int shaderType, String source) {
            return 1;
        }

        @Override
        public int linkProgram(int vertexShader, int fragmentShader, List<String> fragDataOutputs) {
            return 1;
        }

        @Override
        public void deleteShader(int shader) {
        }

        @Override
        public int getUniformLocation(int program, String name) {
            return 1;
        }

        @Override
        public void uniform1i(int location, int value) {
        }

        @Override
        public void uniform4i(int location, int x, int y, int z, int w) {
        }

        @Override
        public int getUniformBlockIndex(int program, String blockName) {
            return 0;
        }

        @Override
        public void uniformBlockBinding(int program, int blockIndex, int bindingPoint) {
        }

        @Override
        public void uniform1f(int location, float value) {
        }

        @Override
        public void uniform2f(int location, float x, float y) {
        }

        @Override
        public void uniform3f(int location, float x, float y, float z) {
        }

        @Override
        public void uniform4f(int location, float x, float y, float z, float w) {
        }

        @Override
        public void uniformMatrix4fv(int location, boolean transpose, float[] matrix) {
        }

        @Override
        public void useProgram(int program) {
        }

        @Override
        public void deleteProgram(int program) {
        }

        @Override
        public void enable(int capability) {
        }

        @Override
        public void disable(int capability) {
        }

        @Override
        public void blendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        }

        @Override
        public void blendEquationSeparate(int modeRgb, int modeAlpha) {
        }

        @Override
        public void alphaFunc(int func, float ref) {
        }

        @Override
        public void activeTexture(int textureUnit) {
        }

        @Override
        public int createTexture() {
            return 1;
        }

        @Override
        public void deleteTexture(int textureId) {
        }

        @Override
        public boolean isTexture(int textureId) {
            return textureId > 0;
        }

        @Override
        public void bindTexture(int target, int textureId) {
        }

        @Override
        public void bindTexture2d(int textureId) {
        }

        @Override
        public void texParameteri(int target, int pname, int param) {
        }

        @Override
        public void pixelStorei(int pname, int param) {
        }

        @Override
        public void texImage1dNull(int target, int level, int internalFormat, int width, int format, int type) {
        }

        @Override
        public void texSubImage1d(int target, int level, int xOffset, int width, int format, int type, ByteBuffer pixels) {
        }

        @Override
        public void texImage2dNull(int target, int level, int internalFormat, int width, int height, int format, int type) {
        }

        @Override
        public void texImage2d(int target, int level, int internalFormat, int width, int height, int format, int type,
                               @Nullable ByteBuffer pixels) {
        }

        @Override
        public void texSubImage2d(int target, int level, int xOffset, int yOffset, int width, int height, int format, int type, ByteBuffer pixels) {
        }

        @Override
        public void compressedTexImage2d(int target, int level, int internalFormat, int width, int height, ByteBuffer data) {
        }

        @Override
        public void generateMipmap(int target) {
        }

        @Override
        public void copyTexImage2d(int target, int level, int internalFormat, int x, int y, int width, int height, int border) {
        }

        @Override
        public void copyTexSubImage2d(int target, int level, int xOffset, int yOffset, int x, int y, int width, int height) {
        }

        @Override
        public int createFramebuffer() {
            return 1;
        }

        @Override
        public void bindFramebuffer(int target, int framebuffer) {
        }

        @Override
        public void deleteFramebuffer(int framebuffer) {
        }

        @Override
        public void framebufferTexture2d(int target, int attachment, int textarget, int texture, int level) {
        }

        @Override
        public void framebufferRenderbuffer(int target, int attachment, int renderbufferTarget, int renderbuffer) {
        }

        @Override
        public int checkFramebufferStatus(int target) {
            return GL30.GL_FRAMEBUFFER_COMPLETE;
        }

        @Override
        public void drawBuffers(int[] attachments) {
        }

        @Override
        public int createRenderbuffer() {
            return 1;
        }

        @Override
        public void bindRenderbuffer(int target, int renderbuffer) {
        }

        @Override
        public void renderbufferStorage(int target, int internalFormat, int width, int height) {
        }

        @Override
        public void renderbufferStorageMultisample(int target, int samples, int internalFormat, int width, int height) {
        }

        @Override
        public int getRenderbufferParameteri(int target, int pname) {
            return 0;
        }

        @Override
        public void deleteRenderbuffer(int renderbuffer) {
        }

        @Override
        public void blitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0, int dstX1, int dstY1, int mask, int filter) {
        }

        @Override
        public void viewport(int x, int y, int width, int height) {
        }

        @Override
        public void scissor(int x, int y, int width, int height) {
        }

        @Override
        public void clearColor(float red, float green, float blue, float alpha) {
        }

        @Override
        public void clearStencil(int value) {
        }

        @Override
        public void clear(int mask) {
        }

        @Override
        public void colorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        }

        @Override
        public void colorMaski(int index, boolean red, boolean green, boolean blue, boolean alpha) {
        }

        @Override
        public void stencilMask(int mask) {
        }

        @Override
        public void stencilFunc(int func, int ref, int mask) {
        }

        @Override
        public void stencilOp(int sfail, int dpfail, int dppass) {
        }

        @Override
        public void drawBuffer(int mode) {
        }

        @Override
        public void readBuffer(int mode) {
        }

        @Override
        public void readPixels(int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
        }

        @Override
        public long getTextureHandleArb(int textureId) {
            return 0L;
        }

        @Override
        public void makeTextureHandleResidentArb(long handle) {
        }

        @Override
        public void makeTextureHandleNonResidentArb(long handle) {
        }

        @Override
        public int getError() {
            return GL11.GL_NO_ERROR;
        }

        @Override
        public boolean getBoolean(int pname) {
            return false;
        }

        @Override
        public String getString(int pname) {
            return "";
        }

        @Override
        public int getInteger(int pname) {
            return 0;
        }

        @Override
        public void getIntegerv(int pname, int[] out) {
        }

        @Override
        public boolean isEnabled(int capability) {
            return false;
        }

        @Override
        public float getFloat(int pname) {
            return 0f;
        }

        @Override
        public void getFloatv(int pname, float[] out) {
        }

        @Override
        public void getBooleanv(int pname, boolean[] out) {
        }

        @Override
        public void drawArrays(int mode, int first, int count) {
        }

        @Override
        public void drawElements(int mode, int count, int type, long indicesOffset) {
        }

        @Override
        public void drawElementsBaseVertex(int mode, int count, int type, long indicesOffset, int baseVertex) {
        }

        @Override
        public void drawArraysInstanced(int mode, int first, int count, int instanceCount) {
        }

        @Override
        public void drawArraysInstancedBaseInstance(int mode, int first, int count, int instanceCount, int baseInstance) {
        }

    }

}

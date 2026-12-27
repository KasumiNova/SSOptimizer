package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.pipeline.PrimitiveTopology;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.Standard2DProfile;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.ColorMask;
import github.kasuminova.flare2d.state.CompareFunc;
import github.kasuminova.flare2d.state.StencilOp;
import github.kasuminova.flare2d.state.StencilState;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Tier2ReplayAndStateTest {
    private static final VertexLayout POS_UV_COLOR = VertexLayout.builder(20)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .ubyteNormalizedAttribute(2, 4, 16, 0)
            .build();

    private static final VertexLayout POS_UINT_ATTR = VertexLayout.builder(12)
            .floatAttribute(0, 2, 0, 0)
            .uintAttribute(1, 1, 8, 0)
            .build();

    @Test
    void tier2aReplaysStandard2dWithVboPointersMatrixAndRestoresStencilAndColorMask() {
        final RecordingGlBackend backend = new RecordingGlBackend(gl21Caps());
        try (FlareGlHost host = FlareGlHost.create(backend, 65536, 4)) {
            final RenderPipeline pipeline = host.registerPipeline(RenderPipelineDescriptor.builder("std2d-alpha-stencil")
                    .shader(ShaderSource.of("std2d", "vs", "fs"))
                    .vertexLayout(POS_UV_COLOR)
                    .primitiveTopology(PrimitiveTopology.TRIANGLES)
                    .blendMode(BlendMode.ALPHA)
                    .stencilState(StencilState.enabled(CompareFunc.NEVER, 1, 1, 0xFF,
                            StencilOp.REPLACE, StencilOp.REPLACE, StencilOp.REPLACE))
                    .colorMask(ColorMask.ALPHA_ONLY)
                    .standard2dProfile(Standard2DProfile.TEXTURED_COLOR_ALPHA_DISCARD)
                    .textureSlotCount(1)
                    .build());

            final float[] ortho = new float[16];
            ortho[0] = 2.0f / 128.0f;
            ortho[5] = 2.0f / 128.0f;
            ortho[10] = -1.0f;
            ortho[15] = 1.0f;

            final CommandEncoder encoder = host.createEncoder();
            encoder.uniformMatrix4f(pipeline, "uMvp", ortho);
            encoder.drawQuads(pipeline, BlendMode.ALPHA, 42, 1, (dst, off) -> {
                for (int i = 0; i < 4; i++) {
                    dst.putFloat(off + i * 20, i * 10.0f);
                    dst.putFloat(off + i * 20 + 4, i * 5.0f);
                    dst.putFloat(off + i * 20 + 8, 0.0f);
                    dst.putFloat(off + i * 20 + 12, 1.0f);
                    dst.putInt(off + i * 20 + 16, 0xFFFFFFFF);
                }
            });
            final CommandSegment seg = encoder.seal();
            host.stateTracker().onLegacyUseProgram(5);
            host.execute(seg);

            assertFalse(pipeline.isReady(), "Tier 2A 不应编译 GL 3.3 着色器或创建 VAO");
            assertEquals(0, backend.createdVaoCount, "Tier 2A 不应创建任何 VAO");
            assertTrue(backend.events.contains("useProgram(0)"));
            assertTrue(backend.events.contains("useProgram(5)"));
            assertTrue(backend.events.contains("enableClientState(" + GL11.GL_VERTEX_ARRAY + ")"));
            assertTrue(backend.events.contains("disableClientState(" + GL11.GL_VERTEX_ARRAY + ")"));
            assertTrue(backend.events.contains("enable(" + GL11.GL_ALPHA_TEST + ")"));
            assertTrue(backend.events.contains("stencilFunc(" + GL11.GL_NEVER + ",1,1)"));
            assertTrue(backend.events.contains("colorMask(false,false,false,true)"));
            assertTrue(backend.events.contains("loadMatrixf"));
            assertTrue(backend.events.contains("drawElements(" + GL11.GL_TRIANGLES + ",6)"));
            // 退出 execute 后必须把颜色掩码、模板测试与 AlphaTest 恢复为兼容域默认值
            assertTrue(backend.events.contains("colorMask(true,true,true,true)"));
            assertTrue(backend.events.contains("disable(" + GL11.GL_STENCIL_TEST + ")"));
            assertTrue(backend.events.contains("disable(" + GL11.GL_ALPHA_TEST + ")"));
            assertEquals(2, backend.createdBufferCount);
            assertTrue(backend.arrayBufferDataSizes.stream().allMatch(size -> size == 65536L));
        }
    }

    @Test
    void tier2aReusesSharedRingBufferWithLinearOffsetsOnGl31Fallback() {
        final RecordingGlBackend backend = new RecordingGlBackend(gl31IntelCaps());
        try (FlareGlHost host = FlareGlHost.create(backend, 4096, 4)) {
            host.setPersistentBufferMappingDisabled(true);
            host.setLegacyFallbackEnabled(true);
            final RenderPipeline pipeline = host.registerPipeline(RenderPipelineDescriptor.builder("std2d-linear")
                    .shader(ShaderSource.of("std2d", "vs", "fs"))
                    .vertexLayout(POS_UV_COLOR)
                    .primitiveTopology(PrimitiveTopology.TRIANGLES)
                    .blendMode(BlendMode.ALPHA)
                    .dynamicBlend(true)
                    .standard2dProfile(Standard2DProfile.TEXTURED_COLOR)
                    .textureSlotCount(1)
                    .build());

            final CommandEncoder encoder = host.createEncoder();
            encoder.drawQuads(pipeline, BlendMode.ALPHA, 10, 1, (dst, off) -> dst.putFloat(off, 1.0f));
            encoder.drawQuads(pipeline, BlendMode.ADDITIVE, 11, 1, (dst, off) -> dst.putFloat(off, 2.0f));
            host.execute(encoder.seal());

            assertEquals(2, backend.createdBufferCount);
            assertEquals(List.of(4096L), backend.arrayBufferDataSizes);
            assertEquals(List.of(0L, 80L), backend.vertexPointerOffsets);
            assertEquals(List.of(8L, 88L), backend.texCoordPointerOffsets);
            assertEquals(List.of(16L, 96L), backend.colorPointerOffsets);
            final ByteBuffer ringMem = backend.buffers.get(host.streamingBuffer().bufferId());
            assertEquals(1.0f, ringMem.getFloat(0));
            assertEquals(2.0f, ringMem.getFloat(80));
        }
    }

    @Test
    void tier2bPassesRingBaseOffsetToFloatAndIntegerVertexAttributes() {
        final RecordingGlBackend backend = new RecordingGlBackend(gl31IntelCaps());
        try (FlareGlHost host = FlareGlHost.create(backend, 4096, 4)) {
            host.setPersistentBufferMappingDisabled(true);
            host.setLegacyFallbackEnabled(true);
            final ShaderSource custom = ShaderSource.of("custom-int", "vs330", "fs330")
                    .withGl21Fallback("vs120", "fs120", List.of("aPos", "aFlags"));
            final RenderPipeline pipeline = host.registerPipeline(RenderPipelineDescriptor.builder("custom-tier2b-offset")
                    .shader(custom)
                    .vertexLayout(POS_UINT_ATTR)
                    .primitiveTopology(PrimitiveTopology.TRIANGLES)
                    .blendMode(BlendMode.ALPHA)
                    .dynamicBlend(true)
                    .build());

            final CommandEncoder encoder = host.createEncoder();
            encoder.drawArrays(pipeline, BlendMode.ALPHA, 0, 3, (dst, off) -> {
                dst.putFloat(off, 11.0f);
                dst.putInt(off + 8, 0x1234);
            });
            encoder.drawArrays(pipeline, BlendMode.ADDITIVE, 0, 3, (dst, off) -> {
                dst.putFloat(off, 22.0f);
                dst.putInt(off + 8, 0x5678);
            });
            host.execute(encoder.seal());

            assertEquals(1, backend.createdBufferCount);
            assertEquals(List.of(4096L), backend.arrayBufferDataSizes);
            assertEquals(List.of(0L, 36L), backend.vertexAttribPointerOffsets);
            assertEquals(List.of(8L, 44L), backend.vertexAttribIPointerOffsets);
            final ByteBuffer ringMem = backend.buffers.get(host.streamingBuffer().bufferId());
            assertEquals(11.0f, ringMem.getFloat(0));
            assertEquals(0x1234, ringMem.getInt(8));
            assertEquals(22.0f, ringMem.getFloat(36));
            assertEquals(0x5678, ringMem.getInt(44));
        }
    }

    @Test
    void tier2bCompilesGl21FallbackShaderOnVao0AndCleansUpVertexAttribs() {
        final RecordingGlBackend backend = new RecordingGlBackend(gl21Caps());
        try (FlareGlHost host = FlareGlHost.create(backend, 65536, 4)) {
            final ShaderSource custom = ShaderSource.of("custom", "vs330", "fs330")
                    .withGl21Fallback("vs120", "fs120", List.of("aPos", "aUv", "aColor"));
            final RenderPipeline pipeline = host.registerPipeline(RenderPipelineDescriptor.builder("custom-gl21")
                    .shader(custom)
                    .vertexLayout(POS_UV_COLOR)
                    .primitiveTopology(PrimitiveTopology.TRIANGLES)
                    .blendMode(BlendMode.ADDITIVE)
                    .textureSlotCount(1)
                    .build());

            final CommandEncoder encoder = host.createEncoder();
            encoder.uniform1f(pipeline, "uTime", 1.5f);
            encoder.drawArrays(pipeline, BlendMode.ADDITIVE, 7, 3, (dst, off) -> {
                for (int i = 0; i < 3; i++) {
                    dst.putFloat(off + i * 20, i);
                    dst.putFloat(off + i * 20 + 4, i);
                    dst.putFloat(off + i * 20 + 8, 0.0f);
                    dst.putFloat(off + i * 20 + 12, 0.0f);
                    dst.putInt(off + i * 20 + 16, 0xFFFFFFFF);
                }
            });
            host.execute(encoder.seal());

            assertFalse(pipeline.isReady());
            assertTrue(pipeline.isFallbackReady());
            assertEquals(0, backend.createdVaoCount, "Tier 2B 不应创建 VAO");
            assertEquals(List.of("aPos", "aUv", "aColor"), backend.lastAttribBindings);
            assertTrue(backend.events.contains("uniform1f(1.5)"));
            assertTrue(backend.events.contains("enableVertexAttribArray(0)"));
            assertTrue(backend.events.contains("disableVertexAttribArray(0)"));
            assertTrue(backend.events.contains("drawArrays(" + GL11.GL_TRIANGLES + ",0,3)"));
        }
    }

    private static GlCapabilitiesProfile gl21Caps() {
        return new GlCapabilitiesProfile(false, false, false, false, false, false,
                8, 16, 16, 10, "Intel", "Intel HD");
    }

    private static GlCapabilitiesProfile gl31IntelCaps() {
        return new GlCapabilitiesProfile(true, true, true, true, false, false,
                8, 16, 16, 10, "Intel", "Intel UHD");
    }

    private static final class RecordingGlBackend extends FakeGlBackendBase {
        final List<String> events = new ArrayList<>();
        final Map<Integer, ByteBuffer> buffers = new HashMap<>();
        final List<Long> arrayBufferDataSizes = new ArrayList<>();
        final List<Long> vertexPointerOffsets = new ArrayList<>();
        final List<Long> texCoordPointerOffsets = new ArrayList<>();
        final List<Long> colorPointerOffsets = new ArrayList<>();
        final List<Long> vertexAttribPointerOffsets = new ArrayList<>();
        final List<Long> vertexAttribIPointerOffsets = new ArrayList<>();
        List<String> lastAttribBindings = List.of();
        int createdVaoCount;
        int createdBufferCount;
        int currentArrayBuffer;

        RecordingGlBackend(final GlCapabilitiesProfile caps) {
            super(caps);
        }

        @Override
        public int createVertexArray() {
            createdVaoCount++;
            return super.createVertexArray();
        }

        @Override
        public int createBuffer() {
            createdBufferCount++;
            return super.createBuffer();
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
                arrayBufferDataSizes.add(sizeBytes);
                buffers.put(currentArrayBuffer, ByteBuffer.allocate((int) sizeBytes).order(ByteOrder.nativeOrder()));
            }
        }

        @Override
        public ByteBuffer mapBufferRange(final int target, final long offset, final long length, final int accessFlags) {
            if (target == GL15.GL_ARRAY_BUFFER) {
                final ByteBuffer buf = buffers.get(currentArrayBuffer);
                if (buf != null) {
                    return buf.slice((int) offset, (int) length).order(ByteOrder.nativeOrder());
                }
            }
            return null;
        }

        @Override
        public void bufferSubData(final int target, final long offset, final ByteBuffer data) {
            if (target == GL15.GL_ARRAY_BUFFER) {
                final ByteBuffer dst = buffers.get(currentArrayBuffer);
                if (dst != null) {
                    final int len = data.remaining();
                    final byte[] tmp = new byte[len];
                    data.get(data.position(), tmp, 0, len);
                    dst.put((int) offset, tmp, 0, len);
                }
            }
        }

        @Override
        public void vertexPointer(final int size, final int type, final int stride, final long byteOffset) {
            vertexPointerOffsets.add(byteOffset);
        }

        @Override
        public void texCoordPointer(final int size, final int type, final int stride, final long byteOffset) {
            texCoordPointerOffsets.add(byteOffset);
        }

        @Override
        public void colorPointer(final int size, final int type, final int stride, final long byteOffset) {
            colorPointerOffsets.add(byteOffset);
        }

        @Override
        public void vertexAttribPointer(final int location, final int components, final int glType,
                                        final boolean normalized, final int strideBytes, final long byteOffset) {
            vertexAttribPointerOffsets.add(byteOffset);
        }

        @Override
        public void vertexAttribIPointer(final int location, final int components, final int glType,
                                         final int strideBytes, final long byteOffset) {
            vertexAttribIPointerOffsets.add(byteOffset);
        }

        @Override
        public int linkProgram(final int vertexShader, final int fragmentShader,
                               final List<String> fragDataOutputs, final List<String> attributeBindings) {
            this.lastAttribBindings = List.copyOf(attributeBindings);
            return super.linkProgram(vertexShader, fragmentShader, fragDataOutputs);
        }

        @Override
        public void useProgram(final int program) {
            events.add("useProgram(" + program + ")");
        }

        @Override
        public void enable(final int capability) {
            events.add("enable(" + capability + ")");
        }

        @Override
        public void disable(final int capability) {
            events.add("disable(" + capability + ")");
        }

        @Override
        public void stencilFunc(final int func, final int ref, final int mask) {
            events.add("stencilFunc(" + func + "," + ref + "," + mask + ")");
        }

        @Override
        public void colorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
            events.add("colorMask(" + red + "," + green + "," + blue + "," + alpha + ")");
        }

        @Override
        public void enableClientState(final int array) {
            events.add("enableClientState(" + array + ")");
        }

        @Override
        public void disableClientState(final int array) {
            events.add("disableClientState(" + array + ")");
        }

        @Override
        public void enableVertexAttribArray(final int location) {
            events.add("enableVertexAttribArray(" + location + ")");
        }

        @Override
        public void disableVertexAttribArray(final int location) {
            events.add("disableVertexAttribArray(" + location + ")");
        }

        @Override
        public void uniform1f(final int location, final float value) {
            events.add("uniform1f(" + value + ")");
        }

        @Override
        public void loadMatrixf(final float[] matrix) {
            events.add("loadMatrixf");
        }

        @Override
        public void drawArrays(final int mode, final int first, final int count) {
            events.add("drawArrays(" + mode + "," + first + "," + count + ")");
        }

        @Override
        public void drawElements(final int mode, final int count, final int type, final long indicesOffset) {
            events.add("drawElements(" + mode + "," + count + ")");
        }
    }

    private abstract static class FakeGlBackendBase implements github.kasuminova.flare2d.backend.GlBackend {
        private final GlCapabilitiesProfile caps;
        private int nextId = 1;

        FakeGlBackendBase(final GlCapabilitiesProfile caps) {
            this.caps = caps;
        }

        @Override public GlCapabilitiesProfile probeCapabilities() { return caps; }
        @Override public int createVertexArray() { return nextId++; }
        @Override public void bindVertexArray(int vao) {}
        @Override public void deleteVertexArray(int vao) {}
        @Override public void enableVertexAttribArray(int location) {}
        @Override public void vertexAttribPointer(int location, int components, int glType, boolean normalized, int strideBytes, long byteOffset) {}
        @Override public void vertexAttribIPointer(int location, int components, int glType, int strideBytes, long byteOffset) {}
        @Override public void vertexAttribDivisor(int location, int divisor) {}
        @Override public int createBuffer() { return nextId++; }
        @Override public void bindBuffer(int target, int buffer) {}
        @Override public void bufferData(int target, long sizeBytes, int usage) {}
        @Override public void bufferData(int target, java.nio.ByteBuffer data, int usage) {}
        @Override public void bufferStorage(int target, long sizeBytes, int flags) {}
        @Override public java.nio.ByteBuffer mapBufferRange(int target, long offset, long length, int accessFlags) { return null; }
        @Override public void bufferSubData(int target, long offset, java.nio.ByteBuffer data) {}
        @Override public void bufferSubData(int target, long offset, byte[] data, int srcOffset, int length) {}
        @Override public void unmapBuffer(int target) {}
        @Override public void bindBufferBase(int target, int index, int buffer) {}
        @Override public void copyBufferSubData(int readTarget, int writeTarget, long readOffset, long writeOffset, long sizeBytes) {}
        @Override public void deleteBuffer(int buffer) {}
        @Override public long fenceSync() { return 1L; }
        @Override public int clientWaitSync(long sync, int flags, long timeoutNanos) { return 0; }
        @Override public void deleteSync(long sync) {}
        @Override public int compileShader(int shaderType, String source) { return nextId++; }
        @Override public int linkProgram(int vertexShader, int fragmentShader, List<String> fragDataOutputs) { return nextId++; }
        @Override public void deleteShader(int shader) {}
        @Override public int getUniformLocation(int program, String name) { return 1; }
        @Override public void uniform1i(int location, int value) {}
        @Override public void uniform4i(int location, int x, int y, int z, int w) {}
        @Override public int getUniformBlockIndex(int program, String blockName) { return 0; }
        @Override public void uniformBlockBinding(int program, int blockIndex, int bindingPoint) {}
        @Override public void uniform1f(int location, float value) {}
        @Override public void uniform2f(int location, float x, float y) {}
        @Override public void uniform3f(int location, float x, float y, float z) {}
        @Override public void uniform4f(int location, float x, float y, float z, float w) {}
        @Override public void uniformMatrix4fv(int location, boolean transpose, float[] matrix) {}
        @Override public void useProgram(int program) {}
        @Override public void deleteProgram(int program) {}
        @Override public void enable(int capability) {}
        @Override public void disable(int capability) {}
        @Override public void blendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {}
        @Override public void blendEquationSeparate(int modeRgb, int modeAlpha) {}
        @Override public void alphaFunc(int func, float ref) {}
        @Override public void activeTexture(int textureUnit) {}
        @Override public int createTexture() { return nextId++; }
        @Override public void deleteTexture(int textureId) {}
        @Override public boolean isTexture(int textureId) { return textureId > 0; }
        @Override public void bindTexture(int target, int textureId) {}
        @Override public void bindTexture2d(int textureId) {}
        @Override public void texParameteri(int target, int pname, int param) {}
        @Override public void pixelStorei(int pname, int param) {}
        @Override public void texImage1dNull(int target, int level, int internalFormat, int width, int format, int type) {}
        @Override public void texSubImage1d(int target, int level, int xOffset, int width, int format, int type, java.nio.ByteBuffer pixels) {}
        @Override public void texImage2dNull(int target, int level, int internalFormat, int width, int height, int format, int type) {}
        @Override public void texImage2d(int target, int level, int internalFormat, int width, int height, int format, int type, java.nio.ByteBuffer pixels) {}
        @Override public void texSubImage2d(int target, int level, int xOffset, int yOffset, int width, int height, int format, int type, java.nio.ByteBuffer pixels) {}
        @Override public void compressedTexImage2d(int target, int level, int internalFormat, int width, int height, java.nio.ByteBuffer data) {}
        @Override public void generateMipmap(int target) {}
        @Override public void copyTexImage2d(int target, int level, int internalFormat, int x, int y, int width, int height, int border) {}
        @Override public void copyTexSubImage2d(int target, int level, int xOffset, int yOffset, int x, int y, int width, int height) {}
        @Override public int createFramebuffer() { return nextId++; }
        @Override public void bindFramebuffer(int target, int framebuffer) {}
        @Override public void deleteFramebuffer(int framebuffer) {}
        @Override public void framebufferTexture2d(int target, int attachment, int textarget, int texture, int level) {}
        @Override public void framebufferRenderbuffer(int target, int attachment, int renderbufferTarget, int renderbuffer) {}
        @Override public int checkFramebufferStatus(int target) { return org.lwjgl.opengl.GL30.GL_FRAMEBUFFER_COMPLETE; }
        @Override public void drawBuffers(int[] attachments) {}
        @Override public int createRenderbuffer() { return nextId++; }
        @Override public void bindRenderbuffer(int target, int renderbuffer) {}
        @Override public void renderbufferStorage(int target, int internalFormat, int width, int height) {}
        @Override public void renderbufferStorageMultisample(int target, int samples, int internalFormat, int width, int height) {}
        @Override public int getRenderbufferParameteri(int target, int pname) { return 0; }
        @Override public void deleteRenderbuffer(int renderbuffer) {}
        @Override public void blitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0, int dstX1, int dstY1, int mask, int filter) {}
        @Override public void viewport(int x, int y, int width, int height) {}
        @Override public void scissor(int x, int y, int width, int height) {}
        @Override public void clearColor(float red, float green, float blue, float alpha) {}
        @Override public void clearStencil(int value) {}
        @Override public void clear(int mask) {}
        @Override public void colorMask(boolean red, boolean green, boolean blue, boolean alpha) {}
        @Override public void colorMaski(int index, boolean red, boolean green, boolean blue, boolean alpha) {}
        @Override public void stencilMask(int mask) {}
        @Override public void stencilFunc(int func, int ref, int mask) {}
        @Override public void stencilOp(int sfail, int dpfail, int dppass) {}
        @Override public void drawBuffer(int mode) {}
        @Override public void readBuffer(int mode) {}
        @Override public void readPixels(int x, int y, int width, int height, int format, int type, java.nio.ByteBuffer pixels) {}
        @Override public long getTextureHandleArb(int textureId) { return 0L; }
        @Override public void makeTextureHandleResidentArb(long handle) {}
        @Override public void makeTextureHandleNonResidentArb(long handle) {}
        @Override public int getError() { return GL11.GL_NO_ERROR; }
        @Override public boolean getBoolean(int pname) { return false; }
        @Override public String getString(int pname) { return ""; }
        @Override public int getInteger(int pname) { return 0; }
        @Override public void getIntegerv(int pname, int[] out) {}
        @Override public boolean isEnabled(int capability) { return false; }
        @Override public float getFloat(int pname) { return 0f; }
        @Override public void getFloatv(int pname, float[] out) {}
        @Override public void getBooleanv(int pname, boolean[] out) { java.util.Arrays.fill(out, true); }
        @Override public void drawArrays(int mode, int first, int count) {}
        @Override public void drawElements(int mode, int count, int type, long indicesOffset) {}
        @Override public void drawElementsBaseVertex(int mode, int count, int type, long indicesOffset, int baseVertex) {}
        @Override public void drawArraysInstanced(int mode, int first, int count, int instanceCount) {}
        @Override public void drawArraysInstancedBaseInstance(int mode, int first, int count, int instanceCount, int baseInstance) {}
    }
}

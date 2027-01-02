package github.kasuminova.flare2d.backend;

import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.ARBBaseInstance;
import org.lwjgl.opengl.ARBBindlessTexture;
import org.lwjgl.opengl.ARBBufferStorage;
import org.lwjgl.opengl.ARBCopyBuffer;
import org.lwjgl.opengl.ARBDrawElementsBaseVertex;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.ARBTimerQuery;
import org.lwjgl.opengl.ARBVertexArrayObject;
import org.lwjgl.opengl.ARBVertexBufferObject;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;

final class Lwjgl3GlBackend implements GlBackend {

    static final Lwjgl3GlBackend INSTANCE = new Lwjgl3GlBackend();

    private static final Logger LOGGER = LogManager.getLogger(Lwjgl3GlBackend.class);

    private static final int STACK_UPLOAD_LIMIT = 4096;

    private Lwjgl3GlBackend() {
    }

    @Override
    public GlCapabilitiesProfile probeCapabilities() {
        final GLCapabilities caps;
        try {
            caps = GL.getCapabilities();
        } catch (IllegalStateException e) {
            LOGGER.warn("当前线程未绑定 LWJGL 3 OpenGL 上下文，返回保守能力快照: {}", e.getMessage());
            return GlCapabilitiesProfile.UNKNOWN;
        }
        if (caps == null) {
            return GlCapabilitiesProfile.UNKNOWN;
        }
        final boolean gl12 = caps.OpenGL12;
        final boolean gl14 = caps.OpenGL14;
        final boolean gl30 = caps.OpenGL30;
        final boolean gl31 = caps.OpenGL31;
        final boolean gl33 = caps.OpenGL33;
        final boolean gl42 = caps.OpenGL42;
        final boolean gl43 = caps.OpenGL43;
        final boolean vertexArrayObject = caps.OpenGL30 || caps.GL_ARB_vertex_array_object;
        final boolean npotTexture = caps.OpenGL20 || caps.GL_ARB_texture_non_power_of_two;
        final boolean pixelBufferObject = caps.OpenGL21 || caps.GL_ARB_pixel_buffer_object || caps.GL_EXT_pixel_buffer_object;
        final boolean framebufferObject = caps.OpenGL30 || caps.GL_ARB_framebuffer_object || caps.GL_EXT_framebuffer_object;
        final boolean framebufferBlit = caps.OpenGL30 || caps.GL_ARB_framebuffer_object;
        final boolean framebufferSrgb = caps.OpenGL30 || caps.GL_ARB_framebuffer_sRGB || caps.GL_EXT_framebuffer_sRGB;
        final boolean baseInstance = caps.OpenGL42 || caps.GL_ARB_base_instance;
        final boolean drawElementsBaseVertex = caps.OpenGL32 || caps.GL_ARB_draw_elements_base_vertex;
        final boolean bufferStorage = caps.OpenGL44 || caps.GL_ARB_buffer_storage;
        final boolean directStateAccess = caps.OpenGL45 || caps.GL_ARB_direct_state_access;
        final boolean shaderStorageBuffer = caps.OpenGL43 || caps.GL_ARB_shader_storage_buffer_object;
        final boolean shadingLanguage420pack = caps.OpenGL42 || caps.GL_ARB_shading_language_420pack;
        final boolean arbBindlessTexture = caps.GL_ARB_bindless_texture;
        final boolean bindlessTexture = arbBindlessTexture || caps.GL_NV_bindless_texture;
        final boolean textureCompressionBptc = caps.OpenGL42 || caps.GL_ARB_texture_compression_bptc;
        final boolean textureCompressionS3tc = caps.GL_EXT_texture_compression_s3tc;
        final int maxTexSize = readPositiveInt(GL11.GL_MAX_TEXTURE_SIZE, 64);
        final int maxTexUnits = readPositiveInt(GL20.GL_MAX_TEXTURE_IMAGE_UNITS, 1);
        final int maxCombinedTexUnits = readPositiveInt(GL20.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS, maxTexUnits);
        final int maxDrawBuffers = readPositiveInt(GL20.GL_MAX_DRAW_BUFFERS, 1);
        final boolean hasUbo = gl31 || caps.GL_ARB_uniform_buffer_object;
        final int maxUboSize = hasUbo ? readPositiveInt(GL31.GL_MAX_UNIFORM_BLOCK_SIZE, 0) : 0;
        final int maxUboBindings = hasUbo ? readPositiveInt(GL31.GL_MAX_UNIFORM_BUFFER_BINDINGS, 0) : 0;
        final int maxSsboBindings = shaderStorageBuffer
                ? readPositiveInt(GL43.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS, 0)
                : 0;
        final int maxAttribStack = readPositiveInt(GL11.GL_MAX_ATTRIB_STACK_DEPTH, 16);
        final int maxTexStack = readPositiveInt(GL11.GL_MAX_TEXTURE_STACK_DEPTH, 10);
        final String vendor = Objects.requireNonNullElse(GL11.glGetString(GL11.GL_VENDOR), "");
        final String renderer = Objects.requireNonNullElse(GL11.glGetString(GL11.GL_RENDERER), "");
        final String version = Objects.requireNonNullElse(GL11.glGetString(GL11.GL_VERSION), "");
        return new GlCapabilitiesProfile(
                gl12,
                gl14,
                gl30,
                gl31,
                gl33,
                gl42,
                gl43,
                vertexArrayObject,
                npotTexture,
                pixelBufferObject,
                framebufferObject,
                framebufferBlit,
                framebufferSrgb,
                baseInstance,
                drawElementsBaseVertex,
                bufferStorage,
                directStateAccess,
                shaderStorageBuffer,
                shadingLanguage420pack,
                bindlessTexture,
                arbBindlessTexture,
                textureCompressionBptc,
                textureCompressionS3tc,
                maxTexSize,
                maxTexUnits,
                maxCombinedTexUnits,
                maxDrawBuffers,
                maxUboSize,
                maxUboBindings,
                maxSsboBindings,
                maxAttribStack,
                maxTexStack,
                vendor,
                renderer,
                version);
    }

    private static int readPositiveInt(final int pname, final int fallback) {
        final int value = GL11.glGetInteger(pname);
        return value > 0 ? value : fallback;
    }

    @Override
    public int createVertexArray() {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            return GL30.glGenVertexArrays();
        }
        if (caps.GL_ARB_vertex_array_object) {
            return ARBVertexArrayObject.glGenVertexArrays();
        }
        throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 OpenGL 3.0 或 GL_ARB_vertex_array_object");
    }

    @Override
    public void bindVertexArray(final int vao) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glBindVertexArray(vao);
        } else if (caps.GL_ARB_vertex_array_object) {
            ARBVertexArrayObject.glBindVertexArray(vao);
        } else if (vao != 0) {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 OpenGL 3.0 或 GL_ARB_vertex_array_object");
        }
    }

    @Override
    public void deleteVertexArray(final int vao) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glDeleteVertexArrays(vao);
        } else if (caps.GL_ARB_vertex_array_object) {
            ARBVertexArrayObject.glDeleteVertexArrays(vao);
        } else if (vao != 0) {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 OpenGL 3.0 或 GL_ARB_vertex_array_object");
        }
    }

    @Override
    public void enableVertexAttribArray(final int location) {
        GL20.glEnableVertexAttribArray(location);
    }

    @Override
    public void disableVertexAttribArray(final int location) {
        GL20.glDisableVertexAttribArray(location);
    }

    @Override
    public void vertexAttribPointer(final int location, final int components, final int glType,
                                    final boolean normalized, final int strideBytes, final long byteOffset) {
        GL20.glVertexAttribPointer(location, components, glType, normalized, strideBytes, byteOffset);
    }

    @Override
    public void vertexAttribIPointer(final int location, final int components, final int glType,
                                     final int strideBytes, final long byteOffset) {
        final GLCapabilities caps = GL.getCapabilities();
        if (!caps.OpenGL30) {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 OpenGL 3.0 (glVertexAttribIPointer)");
        }
        GL30.glVertexAttribIPointer(location, components, glType, strideBytes, byteOffset);
    }

    @Override
    public void vertexAttribDivisor(final int location, final int divisor) {
        final GLCapabilities caps = GL.getCapabilities();
        if (!caps.OpenGL33) {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 OpenGL 3.3 (glVertexAttribDivisor)");
        }
        GL33.glVertexAttribDivisor(location, divisor);
    }

    @Override
    public int createBuffer() {
        return GL15.glGenBuffers();
    }

    @Override
    public void bindBuffer(final int target, final int buffer) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL15) {
            GL15.glBindBuffer(target, buffer);
        } else if (caps.GL_ARB_vertex_buffer_object) {
            ARBVertexBufferObject.glBindBufferARB(target, buffer);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Buffer Object");
        }
    }

    @Override
    public void bufferData(final int target, final long sizeBytes, final int usage) {
        GL15.glBufferData(target, sizeBytes, usage);
    }

    @Override
    public void bufferData(final int target, final ByteBuffer data, final int usage) {
        Objects.requireNonNull(data, "data");
        GL15.glBufferData(target, data, usage);
    }

    @Override
    public void bufferStorage(final int target, final long sizeBytes, final int flags) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL44) {
            GL44.glBufferStorage(target, sizeBytes, flags);
        } else if (caps.GL_ARB_buffer_storage) {
            ARBBufferStorage.glBufferStorage(target, sizeBytes, flags);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 GL_ARB_buffer_storage 或 OpenGL 4.4");
        }
    }

    @Override
    public @Nullable ByteBuffer mapBufferRange(final int target, final long offset, final long length, final int accessFlags) {
        return GL30.glMapBufferRange(target, offset, length, accessFlags);
    }

    @Override
    public void bufferSubData(final int target, final long offset, final ByteBuffer data) {
        Objects.requireNonNull(data, "data");
        GL15.glBufferSubData(target, offset, data);
    }

    @Override
    public void bufferSubData(final int target, final long offset, final byte[] data, final int srcOffset, final int length) {
        Objects.requireNonNull(data, "data");
        if (srcOffset < 0 || length < 0 || srcOffset > data.length - length) {
            throw new IndexOutOfBoundsException("srcOffset=" + srcOffset + ", length=" + length + ", data.length=" + data.length);
        }
        if (length == 0) {
            return;
        }
        if (length <= STACK_UPLOAD_LIMIT) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                final ByteBuffer buf = stack.malloc(length);
                buf.put(data, srcOffset, length).flip();
                GL15.glBufferSubData(target, offset, buf);
            }
            return;
        }
        try (DirectBufferLease lease = DirectBufferPool.global().borrow(length)) {
            final ByteBuffer buf = lease.buffer();
            buf.put(data, srcOffset, length).flip();
            GL15.glBufferSubData(target, offset, buf);
        }
    }

    @Override
    public void unmapBuffer(final int target) {
        GL15.glUnmapBuffer(target);
    }

    @Override
    public void bindBufferBase(final int target, final int index, final int buffer) {
        GL30.glBindBufferBase(target, index, buffer);
    }

    @Override
    public void copyBufferSubData(final int readTarget, final int writeTarget,
                                  final long readOffset, final long writeOffset, final long sizeBytes) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL31) {
            GL31.glCopyBufferSubData(readTarget, writeTarget, readOffset, writeOffset, sizeBytes);
        } else if (caps.GL_ARB_copy_buffer) {
            ARBCopyBuffer.glCopyBufferSubData(readTarget, writeTarget, readOffset, writeOffset, sizeBytes);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 GL_ARB_copy_buffer 或 OpenGL 3.1");
        }
    }

    @Override
    public void deleteBuffer(final int buffer) {
        GL15.glDeleteBuffers(buffer);
    }

    @Override
    public long fenceSync() {
        return GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    @Override
    public int clientWaitSync(final long sync, final int flags, final long timeoutNanos) {
        return GL32.glClientWaitSync(sync, flags, timeoutNanos);
    }

    @Override
    public void deleteSync(final long sync) {
        GL32.glDeleteSync(sync);
    }

    @Override
    public boolean supportsTimerQuery() {
        final GLCapabilities caps = GL.getCapabilities();
        return caps.OpenGL33 || caps.GL_ARB_timer_query;
    }

    @Override
    public int createQuery() {
        return GL15.glGenQueries();
    }

    @Override
    public void deleteQuery(final int queryId) {
        if (queryId != 0) {
            GL15.glDeleteQueries(queryId);
        }
    }

    @Override
    public void recordTimestampQuery(final int queryId) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL33) {
            GL33.glQueryCounter(queryId, GL33.GL_TIMESTAMP);
        } else if (caps.GL_ARB_timer_query) {
            ARBTimerQuery.glQueryCounter(queryId, GL33.GL_TIMESTAMP);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 GL_TIMESTAMP 查询");
        }
    }

    @Override
    public boolean isQueryResultAvailable(final int queryId) {
        return GL15.glGetQueryObjecti(queryId, GL15.GL_QUERY_RESULT_AVAILABLE) != 0;
    }

    @Override
    public long getQueryResultUi64(final int queryId) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL33) {
            return GL33.glGetQueryObjectui64(queryId, GL15.GL_QUERY_RESULT);
        }
        if (caps.GL_ARB_timer_query) {
            return ARBTimerQuery.glGetQueryObjectui64(queryId, GL15.GL_QUERY_RESULT);
        }
        throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 64 位 GPU 查询结果读取");
    }

    @Override
    public int compileShader(final int shaderType, final String source) {
        Objects.requireNonNull(source, "source");
        final int shader = GL20.glCreateShader(shaderType);
        if (shader == 0) {
            throw new IllegalStateException("glCreateShader 返回 0，shaderType=" + shaderType);
        }
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) != GL11.GL_TRUE) {
            final String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("着色器编译失败 (type=" + shaderType + "): " + log);
        }
        return shader;
    }

    @Override
    public int linkProgram(final int vertexShader, final int fragmentShader, final List<String> fragDataOutputs) {
        return linkProgram(vertexShader, fragmentShader, fragDataOutputs, List.of());
    }

    @Override
    public int linkProgram(final int vertexShader,
                           final int fragmentShader,
                           final List<String> fragDataOutputs,
                           final List<String> attributeBindings) {
        final int program = GL20.glCreateProgram();
        if (program == 0) {
            throw new IllegalStateException("glCreateProgram 返回 0");
        }
        GL20.glAttachShader(program, vertexShader);
        GL20.glAttachShader(program, fragmentShader);
        if (attributeBindings != null && !attributeBindings.isEmpty()) {
            for (int i = 0; i < attributeBindings.size(); i++) {
                final String attrName = attributeBindings.get(i);
                if (attrName != null && !attrName.isEmpty()) {
                    GL20.glBindAttribLocation(program, i, attrName);
                }
            }
        }
        if (fragDataOutputs != null && !fragDataOutputs.isEmpty()) {
            for (int i = 0; i < fragDataOutputs.size(); i++) {
                final String outName = fragDataOutputs.get(i);
                if (outName != null && !outName.isEmpty()) {
                    GL30.glBindFragDataLocation(program, i, outName);
                }
            }
        }
        GL20.glLinkProgram(program);
        GL20.glDetachShader(program, vertexShader);
        GL20.glDetachShader(program, fragmentShader);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) != GL11.GL_TRUE) {
            final String log = GL20.glGetProgramInfoLog(program);
            GL20.glDeleteProgram(program);
            throw new IllegalStateException("着色器程序链接失败: " + log);
        }
        return program;
    }

    @Override
    public void deleteShader(final int shader) {
        GL20.glDeleteShader(shader);
    }

    @Override
    public int getUniformLocation(final int program, final String name) {
        Objects.requireNonNull(name, "name");
        return GL20.glGetUniformLocation(program, name);
    }

    @Override
    public void uniform1i(final int location, final int value) {
        GL20.glUniform1i(location, value);
    }

    @Override
    public void uniform4i(final int location, final int x, final int y, final int z, final int w) {
        GL20.glUniform4i(location, x, y, z, w);
    }

    @Override
    public int getUniformBlockIndex(final int program, final String blockName) {
        Objects.requireNonNull(blockName, "blockName");
        return GL31.glGetUniformBlockIndex(program, blockName);
    }

    @Override
    public void uniformBlockBinding(final int program, final int blockIndex, final int bindingPoint) {
        GL31.glUniformBlockBinding(program, blockIndex, bindingPoint);
    }

    @Override
    public void uniform1f(final int location, final float value) {
        GL20.glUniform1f(location, value);
    }

    @Override
    public void uniform2f(final int location, final float x, final float y) {
        GL20.glUniform2f(location, x, y);
    }

    @Override
    public void uniform3f(final int location, final float x, final float y, final float z) {
        GL20.glUniform3f(location, x, y, z);
    }

    @Override
    public void uniform4f(final int location, final float x, final float y, final float z, final float w) {
        GL20.glUniform4f(location, x, y, z, w);
    }

    @Override
    public void uniformMatrix4fv(final int location, final boolean transpose, final float[] matrix) {
        Objects.requireNonNull(matrix, "matrix");
        GL20.glUniformMatrix4fv(location, transpose, matrix);
    }

    @Override
    public void useProgram(final int program) {
        GL20.glUseProgram(program);
    }

    @Override
    public void deleteProgram(final int program) {
        GL20.glDeleteProgram(program);
    }

    @Override
    public void enable(final int capability) {
        GL11.glEnable(capability);
    }

    @Override
    public void disable(final int capability) {
        GL11.glDisable(capability);
    }

    @Override
    public void blendFuncSeparate(final int srcRgb, final int dstRgb, final int srcAlpha, final int dstAlpha) {
        GL14.glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    @Override
    public void blendEquationSeparate(final int modeRgb, final int modeAlpha) {
        GL20.glBlendEquationSeparate(modeRgb, modeAlpha);
    }

    @Override
    public void alphaFunc(final int func, final float ref) {
        GL11.glAlphaFunc(func, ref);
    }

    @Override
    public void activeTexture(final int textureUnit) {
        GL13.glActiveTexture(textureUnit);
    }

    @Override
    public int createTexture() {
        return GL11.glGenTextures();
    }

    @Override
    public void deleteTexture(final int textureId) {
        GL11.glDeleteTextures(textureId);
    }

    @Override
    public boolean isTexture(final int textureId) {
        return GL11.glIsTexture(textureId);
    }

    @Override
    public void bindTexture(final int target, final int textureId) {
        GL11.glBindTexture(target, textureId);
    }

    @Override
    public void bindTexture2d(final int textureId) {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
    }

    @Override
    public void texParameteri(final int target, final int pname, final int param) {
        GL11.glTexParameteri(target, pname, param);
    }

    @Override
    public void pixelStorei(final int pname, final int param) {
        GL11.glPixelStorei(pname, param);
    }

    @Override
    public void texImage1dNull(final int target, final int level, final int internalFormat,
                               final int width, final int format, final int type) {
        GL11.glTexImage1D(target, level, internalFormat, width, 0, format, type, (ByteBuffer) null);
    }

    @Override
    public void texSubImage1d(final int target, final int level, final int xOffset,
                              final int width, final int format, final int type, final ByteBuffer pixels) {
        Objects.requireNonNull(pixels, "pixels");
        GL11.glTexSubImage1D(target, level, xOffset, width, format, type, pixels);
    }

    @Override
    public void texImage2dNull(final int target, final int level, final int internalFormat,
                               final int width, final int height, final int format, final int type) {
        GL11.glTexImage2D(target, level, internalFormat, width, height, 0, format, type, (ByteBuffer) null);
    }

    @Override
    public void texImage2d(final int target, final int level, final int internalFormat,
                           final int width, final int height, final int format, final int type,
                           final @Nullable ByteBuffer pixels) {
        GL11.glTexImage2D(target, level, internalFormat, width, height, 0, format, type, pixels);
    }

    @Override
    public void texSubImage2d(final int target, final int level, final int xOffset, final int yOffset,
                              final int width, final int height, final int format, final int type,
                              final ByteBuffer pixels) {
        Objects.requireNonNull(pixels, "pixels");
        GL11.glTexSubImage2D(target, level, xOffset, yOffset, width, height, format, type, pixels);
    }

    @Override
    public void compressedTexImage2d(final int target, final int level, final int internalFormat,
                                     final int width, final int height, final ByteBuffer data) {
        Objects.requireNonNull(data, "data");
        GL13.glCompressedTexImage2D(target, level, internalFormat, width, height, 0, data);
    }

    @Override
    public void generateMipmap(final int target) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glGenerateMipmap(target);
        } else if (caps.GL_ARB_framebuffer_object) {
            ARBFramebufferObject.glGenerateMipmap(target);
        } else if (caps.GL_EXT_framebuffer_object) {
            EXTFramebufferObject.glGenerateMipmapEXT(target);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 glGenerateMipmap");
        }
    }

    @Override
    public void copyTexImage2d(final int target, final int level, final int internalFormat,
                               final int x, final int y, final int width, final int height, final int border) {
        GL11.glCopyTexImage2D(target, level, internalFormat, x, y, width, height, border);
    }

    @Override
    public void copyTexSubImage2d(final int target, final int level, final int xOffset, final int yOffset,
                                  final int x, final int y, final int width, final int height) {
        GL11.glCopyTexSubImage2D(target, level, xOffset, yOffset, x, y, width, height);
    }

    @Override
    public int createFramebuffer() {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            return GL30.glGenFramebuffers();
        }
        if (caps.GL_ARB_framebuffer_object) {
            return ARBFramebufferObject.glGenFramebuffers();
        }
        if (caps.GL_EXT_framebuffer_object) {
            return EXTFramebufferObject.glGenFramebuffersEXT();
        }
        throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Framebuffer Object");
    }

    @Override
    public void bindFramebuffer(final int target, final int framebuffer) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glBindFramebuffer(target, framebuffer);
        } else if (caps.GL_ARB_framebuffer_object) {
            ARBFramebufferObject.glBindFramebuffer(target, framebuffer);
        } else if (caps.GL_EXT_framebuffer_object) {
            EXTFramebufferObject.glBindFramebufferEXT(EXTFramebufferObject.GL_FRAMEBUFFER_EXT, framebuffer);
        } else if (framebuffer != 0) {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Framebuffer Object");
        }
    }

    @Override
    public void deleteFramebuffer(final int framebuffer) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glDeleteFramebuffers(framebuffer);
        } else if (caps.GL_ARB_framebuffer_object) {
            ARBFramebufferObject.glDeleteFramebuffers(framebuffer);
        } else if (caps.GL_EXT_framebuffer_object) {
            EXTFramebufferObject.glDeleteFramebuffersEXT(framebuffer);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Framebuffer Object");
        }
    }

    @Override
    public void framebufferTexture2d(final int target, final int attachment, final int textarget,
                                     final int texture, final int level) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glFramebufferTexture2D(target, attachment, textarget, texture, level);
        } else if (caps.GL_ARB_framebuffer_object) {
            ARBFramebufferObject.glFramebufferTexture2D(target, attachment, textarget, texture, level);
        } else if (caps.GL_EXT_framebuffer_object) {
            EXTFramebufferObject.glFramebufferTexture2DEXT(
                    EXTFramebufferObject.GL_FRAMEBUFFER_EXT, attachment, textarget, texture, level);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Framebuffer Object");
        }
    }

    @Override
    public void framebufferRenderbuffer(final int target, final int attachment,
                                        final int renderbufferTarget, final int renderbuffer) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glFramebufferRenderbuffer(target, attachment, renderbufferTarget, renderbuffer);
        } else if (caps.GL_ARB_framebuffer_object) {
            ARBFramebufferObject.glFramebufferRenderbuffer(target, attachment, renderbufferTarget, renderbuffer);
        } else if (caps.GL_EXT_framebuffer_object) {
            EXTFramebufferObject.glFramebufferRenderbufferEXT(
                    EXTFramebufferObject.GL_FRAMEBUFFER_EXT,
                    attachment,
                    EXTFramebufferObject.GL_RENDERBUFFER_EXT,
                    renderbuffer);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Framebuffer Object");
        }
    }

    @Override
    public int checkFramebufferStatus(final int target) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            return GL30.glCheckFramebufferStatus(target);
        }
        if (caps.GL_ARB_framebuffer_object) {
            return ARBFramebufferObject.glCheckFramebufferStatus(target);
        }
        if (caps.GL_EXT_framebuffer_object) {
            return EXTFramebufferObject.glCheckFramebufferStatusEXT(EXTFramebufferObject.GL_FRAMEBUFFER_EXT);
        }
        throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Framebuffer Object");
    }

    @Override
    public void drawBuffers(final int[] attachments) {
        Objects.requireNonNull(attachments, "attachments");
        GL20.glDrawBuffers(attachments);
    }

    @Override
    public int createRenderbuffer() {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            return GL30.glGenRenderbuffers();
        }
        if (caps.GL_ARB_framebuffer_object) {
            return ARBFramebufferObject.glGenRenderbuffers();
        }
        if (caps.GL_EXT_framebuffer_object) {
            return EXTFramebufferObject.glGenRenderbuffersEXT();
        }
        throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Renderbuffer Object");
    }

    @Override
    public void bindRenderbuffer(final int target, final int renderbuffer) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glBindRenderbuffer(target, renderbuffer);
        } else if (caps.GL_ARB_framebuffer_object) {
            ARBFramebufferObject.glBindRenderbuffer(target, renderbuffer);
        } else if (caps.GL_EXT_framebuffer_object) {
            EXTFramebufferObject.glBindRenderbufferEXT(EXTFramebufferObject.GL_RENDERBUFFER_EXT, renderbuffer);
        } else if (renderbuffer != 0) {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Renderbuffer Object");
        }
    }

    @Override
    public void renderbufferStorage(final int target, final int internalFormat, final int width, final int height) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glRenderbufferStorage(target, internalFormat, width, height);
        } else if (caps.GL_ARB_framebuffer_object) {
            ARBFramebufferObject.glRenderbufferStorage(target, internalFormat, width, height);
        } else if (caps.GL_EXT_framebuffer_object) {
            EXTFramebufferObject.glRenderbufferStorageEXT(
                    EXTFramebufferObject.GL_RENDERBUFFER_EXT, internalFormat, width, height);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Renderbuffer Object");
        }
    }

    @Override
    public void renderbufferStorageMultisample(final int target, final int samples,
                                               final int internalFormat, final int width, final int height) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glRenderbufferStorageMultisample(target, samples, internalFormat, width, height);
        } else if (caps.GL_ARB_framebuffer_object) {
            ARBFramebufferObject.glRenderbufferStorageMultisample(target, samples, internalFormat, width, height);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持多重采样 Renderbuffer");
        }
    }

    @Override
    public int getRenderbufferParameteri(final int target, final int pname) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            return GL30.glGetRenderbufferParameteri(target, pname);
        }
        if (caps.GL_ARB_framebuffer_object) {
            return ARBFramebufferObject.glGetRenderbufferParameteri(target, pname);
        }
        throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Renderbuffer 参数查询");
    }

    @Override
    public void deleteRenderbuffer(final int renderbuffer) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glDeleteRenderbuffers(renderbuffer);
        } else if (caps.GL_ARB_framebuffer_object) {
            ARBFramebufferObject.glDeleteRenderbuffers(renderbuffer);
        } else if (caps.GL_EXT_framebuffer_object) {
            EXTFramebufferObject.glDeleteRenderbuffersEXT(renderbuffer);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Renderbuffer Object");
        }
    }

    @Override
    public void blitFramebuffer(final int srcX0, final int srcY0, final int srcX1, final int srcY1,
                                final int dstX0, final int dstY0, final int dstX1, final int dstY1,
                                final int mask, final int filter) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL30) {
            GL30.glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
        } else if (caps.GL_ARB_framebuffer_object) {
            ARBFramebufferObject.glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 Framebuffer Blit");
        }
    }

    @Override
    public void viewport(final int x, final int y, final int width, final int height) {
        GL11.glViewport(x, y, width, height);
    }

    @Override
    public void scissor(final int x, final int y, final int width, final int height) {
        GL11.glScissor(x, y, width, height);
    }

    @Override
    public void clearColor(final float red, final float green, final float blue, final float alpha) {
        GL11.glClearColor(red, green, blue, alpha);
    }

    @Override
    public void clearStencil(final int value) {
        GL11.glClearStencil(value);
    }

    @Override
    public void clear(final int mask) {
        GL11.glClear(mask);
    }

    @Override
    public void colorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        GL11.glColorMask(red, green, blue, alpha);
    }

    @Override
    public void colorMaski(final int index, final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        GL30.glColorMaski(index, red, green, blue, alpha);
    }

    @Override
    public void stencilMask(final int mask) {
        GL11.glStencilMask(mask);
    }

    @Override
    public void stencilMaskSeparate(final int face, final int mask) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL20) {
            GL20.glStencilMaskSeparate(face, mask);
        } else if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            GL11.glStencilMask(mask);
        }
    }

    @Override
    public void stencilFunc(final int func, final int ref, final int mask) {
        GL11.glStencilFunc(func, ref, mask);
    }

    @Override
    public void stencilFuncSeparate(final int face, final int func, final int ref, final int mask) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL20) {
            GL20.glStencilFuncSeparate(face, func, ref, mask);
        } else if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            GL11.glStencilFunc(func, ref, mask);
        }
    }

    @Override
    public void stencilOp(final int sfail, final int dpfail, final int dppass) {
        GL11.glStencilOp(sfail, dpfail, dppass);
    }

    @Override
    public void stencilOpSeparate(final int face, final int sfail, final int dpfail, final int dppass) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL20) {
            GL20.glStencilOpSeparate(face, sfail, dpfail, dppass);
        } else if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            GL11.glStencilOp(sfail, dpfail, dppass);
        }
    }

    @Override
    public void drawBuffer(final int mode) {
        GL11.glDrawBuffer(mode);
    }

    @Override
    public void readBuffer(final int mode) {
        GL11.glReadBuffer(mode);
    }

    @Override
    public void readPixels(final int x, final int y, final int width, final int height,
                           final int format, final int type, final ByteBuffer pixels) {
        Objects.requireNonNull(pixels, "pixels");
        GL11.glReadPixels(x, y, width, height, format, type, pixels);
    }

    @Override
    public long getTextureHandleArb(final int textureId) {
        final GLCapabilities caps = GL.getCapabilities();
        if (!caps.GL_ARB_bindless_texture) {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 GL_ARB_bindless_texture");
        }
        return ARBBindlessTexture.glGetTextureHandleARB(textureId);
    }

    @Override
    public void makeTextureHandleResidentArb(final long handle) {
        final GLCapabilities caps = GL.getCapabilities();
        if (!caps.GL_ARB_bindless_texture) {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 GL_ARB_bindless_texture");
        }
        ARBBindlessTexture.glMakeTextureHandleResidentARB(handle);
    }

    @Override
    public void makeTextureHandleNonResidentArb(final long handle) {
        final GLCapabilities caps = GL.getCapabilities();
        if (!caps.GL_ARB_bindless_texture) {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 GL_ARB_bindless_texture");
        }
        ARBBindlessTexture.glMakeTextureHandleNonResidentARB(handle);
    }

    @Override
    public int getError() {
        return GL11.glGetError();
    }

    @Override
    public boolean getBoolean(final int pname) {
        return GL11.glGetBoolean(pname);
    }

    @Override
    public @Nullable String getString(final int pname) {
        return GL11.glGetString(pname);
    }

    @Override
    public int getInteger(final int pname) {
        return GL11.glGetInteger(pname);
    }

    @Override
    public void getIntegerv(final int pname, final int[] out) {
        Objects.requireNonNull(out, "out");
        GL11.glGetIntegerv(pname, out);
    }

    @Override
    public boolean isEnabled(final int capability) {
        return GL11.glIsEnabled(capability);
    }

    @Override
    public float getFloat(final int pname) {
        return GL11.glGetFloat(pname);
    }

    @Override
    public void getFloatv(final int pname, final float[] out) {
        Objects.requireNonNull(out, "out");
        GL11.glGetFloatv(pname, out);
    }

    @Override
    public void getBooleanv(final int pname, final boolean[] out) {
        Objects.requireNonNull(out, "out");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            final ByteBuffer buf = stack.malloc(out.length);
            GL11.glGetBooleanv(pname, buf);
            for (int i = 0; i < out.length; i++) {
                out[i] = buf.get(i) != 0;
            }
        }
    }

    @Override
    public void drawArrays(final int mode, final int first, final int count) {
        GL11.glDrawArrays(mode, first, count);
    }

    @Override
    public void drawElements(final int mode, final int count, final int type, final long indicesOffset) {
        GL11.glDrawElements(mode, count, type, indicesOffset);
    }

    @Override
    public void drawElementsBaseVertex(final int mode, final int count, final int type,
                                       final long indicesOffset, final int baseVertex) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL32) {
            GL32.glDrawElementsBaseVertex(mode, count, type, indicesOffset, baseVertex);
        } else if (caps.GL_ARB_draw_elements_base_vertex) {
            ARBDrawElementsBaseVertex.glDrawElementsBaseVertex(mode, count, type, indicesOffset, baseVertex);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 GL_ARB_draw_elements_base_vertex 或 OpenGL 3.2");
        }
    }

    @Override
    public void drawArraysInstanced(final int mode, final int first, final int count, final int instanceCount) {
        final GLCapabilities caps = GL.getCapabilities();
        if (!caps.OpenGL31) {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 OpenGL 3.1 (glDrawArraysInstanced)");
        }
        GL31.glDrawArraysInstanced(mode, first, count, instanceCount);
    }

    @Override
    public void drawArraysInstancedBaseInstance(final int mode, final int first, final int count,
                                                final int instanceCount, final int baseInstance) {
        final GLCapabilities caps = GL.getCapabilities();
        if (caps.OpenGL42) {
            GL42.glDrawArraysInstancedBaseInstance(mode, first, count, instanceCount, baseInstance);
        } else if (caps.GL_ARB_base_instance) {
            ARBBaseInstance.glDrawArraysInstancedBaseInstance(mode, first, count, instanceCount, baseInstance);
        } else {
            throw new UnsupportedOperationException("当前 OpenGL 上下文不支持 GL_ARB_base_instance 或 OpenGL 4.2");
        }
    }

    @Override
    public void clientActiveTexture(final int textureUnit) {
        GL13.glClientActiveTexture(textureUnit);
    }

    @Override
    public void enableClientState(final int array) {
        GL11.glEnableClientState(array);
    }

    @Override
    public void disableClientState(final int array) {
        GL11.glDisableClientState(array);
    }

    @Override
    public void vertexPointer(final int size, final int type, final int stride, final long byteOffset) {
        GL11.glVertexPointer(size, type, stride, byteOffset);
    }

    @Override
    public void texCoordPointer(final int size, final int type, final int stride, final long byteOffset) {
        GL11.glTexCoordPointer(size, type, stride, byteOffset);
    }

    @Override
    public void colorPointer(final int size, final int type, final int stride, final long byteOffset) {
        GL11.glColorPointer(size, type, stride, byteOffset);
    }

    @Override
    public long getPointer(final int pname) {
        return GL11.glGetPointer(pname);
    }

    @Override
    public int getVertexAttribI(final int location, final int pname) {
        return GL20.glGetVertexAttribi(location, pname);
    }

    @Override
    public long getVertexAttribPointer(final int location, final int pname) {
        return GL20.glGetVertexAttribPointer(location, pname);
    }

    @Override
    public void matrixMode(final int mode) {
        GL11.glMatrixMode(mode);
    }

    @Override
    public void pushMatrix() {
        GL11.glPushMatrix();
    }

    @Override
    public void popMatrix() {
        GL11.glPopMatrix();
    }

    @Override
    public void loadIdentity() {
        GL11.glLoadIdentity();
    }

    @Override
    public void loadMatrixf(final float[] matrix) {
        Objects.requireNonNull(matrix, "matrix");
        GL11.glLoadMatrixf(matrix);
    }

}

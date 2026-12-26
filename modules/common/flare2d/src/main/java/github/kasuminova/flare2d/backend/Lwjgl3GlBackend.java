package github.kasuminova.flare2d.backend;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.ARBBaseInstance;
import org.lwjgl.opengl.ARBBufferStorage;
import org.lwjgl.opengl.ARBDrawElementsBaseVertex;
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
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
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
        final boolean gl33 = caps.OpenGL33;
        final boolean baseInstance = caps.OpenGL42 || caps.GL_ARB_base_instance;
        final boolean drawElementsBaseVertex = caps.OpenGL32 || caps.GL_ARB_draw_elements_base_vertex;
        final boolean bufferStorage = caps.OpenGL44 || caps.GL_ARB_buffer_storage;
        final boolean directStateAccess = caps.OpenGL45 || caps.GL_ARB_direct_state_access;
        final boolean bindlessTexture = caps.GL_ARB_bindless_texture || caps.GL_NV_bindless_texture;
        final int maxTexUnits = readPositiveInt(GL20.GL_MAX_TEXTURE_IMAGE_UNITS, 1);
        final int maxCombinedTexUnits = readPositiveInt(GL20.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS, maxTexUnits);
        final int maxAttribStack = readPositiveInt(GL11.GL_MAX_ATTRIB_STACK_DEPTH, 16);
        final int maxTexStack = readPositiveInt(GL11.GL_MAX_TEXTURE_STACK_DEPTH, 10);
        final String vendor = Objects.requireNonNullElse(GL11.glGetString(GL11.GL_VENDOR), "");
        final String renderer = Objects.requireNonNullElse(GL11.glGetString(GL11.GL_RENDERER), "");
        return new GlCapabilitiesProfile(
                gl33,
                baseInstance,
                drawElementsBaseVertex,
                bufferStorage,
                directStateAccess,
                bindlessTexture,
                maxTexUnits,
                maxCombinedTexUnits,
                maxAttribStack,
                maxTexStack,
                vendor,
                renderer
        );
    }

    private static int readPositiveInt(final int pname, final int fallback) {
        final int value = GL11.glGetInteger(pname);
        return value > 0 ? value : fallback;
    }

    @Override
    public int createVertexArray() {
        return GL30.glGenVertexArrays();
    }

    @Override
    public void bindVertexArray(final int vao) {
        GL30.glBindVertexArray(vao);
    }

    @Override
    public void deleteVertexArray(final int vao) {
        GL30.glDeleteVertexArrays(vao);
    }

    @Override
    public void enableVertexAttribArray(final int location) {
        GL20.glEnableVertexAttribArray(location);
    }

    @Override
    public void vertexAttribPointer(final int location, final int components, final int glType,
                                    final boolean normalized, final int strideBytes, final long byteOffset) {
        GL20.glVertexAttribPointer(location, components, glType, normalized, strideBytes, byteOffset);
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
        GL15.glBindBuffer(target, buffer);
    }

    @Override
    public void bufferData(final int target, final long sizeBytes, final int usage) {
        GL15.glBufferData(target, sizeBytes, usage);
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
    public ByteBuffer mapBufferRange(final int target, final long offset, final long length, final int accessFlags) {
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
        final ByteBuffer buf = MemoryUtil.memAlloc(length);
        try {
            buf.put(data, srcOffset, length).flip();
            GL15.glBufferSubData(target, offset, buf);
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    @Override
    public void unmapBuffer(final int target) {
        GL15.glUnmapBuffer(target);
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
    public int linkProgram(final int vertexShader, final int fragmentShader) {
        final int program = GL20.glCreateProgram();
        if (program == 0) {
            throw new IllegalStateException("glCreateProgram 返回 0");
        }
        GL20.glAttachShader(program, vertexShader);
        GL20.glAttachShader(program, fragmentShader);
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
    public void uniform1f(final int location, final float value) {
        GL20.glUniform1f(location, value);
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
    public void bindTexture2d(final int textureId) {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, textureId);
    }

    @Override
    public void texParameteri(final int target, final int pname, final int param) {
        GL11.glTexParameteri(target, pname, param);
    }

    @Override
    public void colorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        GL11.glColorMask(red, green, blue, alpha);
    }

    @Override
    public void stencilFunc(final int func, final int ref, final int mask) {
        GL11.glStencilFunc(func, ref, mask);
    }

    @Override
    public void stencilOp(final int sfail, final int dpfail, final int dppass) {
        GL11.glStencilOp(sfail, dpfail, dppass);
    }

    @Override
    public int getInteger(final int pname) {
        return GL11.glGetInteger(pname);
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
}

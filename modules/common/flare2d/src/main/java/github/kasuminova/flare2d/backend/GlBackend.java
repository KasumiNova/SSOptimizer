package github.kasuminova.flare2d.backend;

import github.kasuminova.flare2d.ExperimentalFlareApi;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * 渲染线程专用的底层 OpenGL 原语抽象接口。
 *
 * <p>所有方法均要求在持有当前 OpenGL 上下文的渲染线程调用。
 * 通过该接口将状态机、管线、环形流缓冲与具体 OpenGL 绑定解耦，便于单元测试替换。
 */
@ExperimentalFlareApi
public interface GlBackend {

    /**
     * 探测当前 OpenGL 上下文的扩展支持与硬件上限。
     * 若当前线程尚未绑定上下文，返回 {@link GlCapabilitiesProfile#UNKNOWN}。
     */
    GlCapabilitiesProfile probeCapabilities();

    int createVertexArray();

    void bindVertexArray(int vao);

    void deleteVertexArray(int vao);

    void enableVertexAttribArray(int location);

    void vertexAttribPointer(int location, int components, int glType, boolean normalized, int strideBytes, long byteOffset);

    void vertexAttribIPointer(int location, int components, int glType, int strideBytes, long byteOffset);

    void vertexAttribDivisor(int location, int divisor);

    int createBuffer();

    void bindBuffer(int target, int buffer);

    void bufferData(int target, long sizeBytes, int usage);

    /**
     * 分配不可变缓冲存储，要求上下文支持 OpenGL 4.4 或 {@code GL_ARB_buffer_storage}。
     *
     * @throws UnsupportedOperationException 当前上下文不支持不可变缓冲存储
     */
    void bufferStorage(int target, long sizeBytes, int flags);

    /**
     * 映射缓冲区间并返回直接字节缓冲；驱动映射失败时返回 {@code null}。
     */
    ByteBuffer mapBufferRange(int target, long offset, long length, int accessFlags);

    void bufferSubData(int target, long offset, ByteBuffer data);

    void bufferSubData(int target, long offset, byte[] data, int srcOffset, int length);

    void unmapBuffer(int target);

    void bindBufferBase(int target, int index, int buffer);

    void copyBufferSubData(int readTarget, int writeTarget, long readOffset, long writeOffset, long sizeBytes);

    void deleteBuffer(int buffer);

    long fenceSync();

    int clientWaitSync(long sync, int flags, long timeoutNanos);

    void deleteSync(long sync);

    /**
     * 创建并编译单个着色器对象。
     *
     * @throws IllegalStateException 编译失败时自动销毁临时着色器并抛出包含编译日志的异常
     */
    int compileShader(int shaderType, String source);

    /**
     * 链接顶点与片元着色器为着色器程序。
     *
     * @throws IllegalStateException 链接失败时自动销毁临时程序并抛出包含链接日志的异常
     */
    default int linkProgram(final int vertexShader, final int fragmentShader) {
        return linkProgram(vertexShader, fragmentShader, List.of());
    }

    /**
     * 链接顶点与片元着色器为着色器程序，并在链接前按顺序绑定片元输出名称到对应颜色附件下标。
     *
     * @throws IllegalStateException 链接失败时自动销毁临时程序并抛出包含链接日志的异常
     */
    int linkProgram(int vertexShader, int fragmentShader, List<String> fragDataOutputs);

    void deleteShader(int shader);

    int getUniformLocation(int program, String name);

    void uniform1i(int location, int value);

    void uniform1f(int location, float value);

    void uniform4f(int location, float x, float y, float z, float w);

    void uniformMatrix4fv(int location, boolean transpose, float[] matrix);

    void useProgram(int program);

    void deleteProgram(int program);

    void enable(int capability);

    void disable(int capability);

    void blendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha);

    void blendEquationSeparate(int modeRgb, int modeAlpha);

    void alphaFunc(int func, float ref);

    void activeTexture(int textureUnit);

    void bindTexture2d(int textureId);

    void texParameteri(int target, int pname, int param);

    void texImage2dNull(int target, int level, int internalFormat, int width, int height, int format, int type);

    int createFramebuffer();

    void bindFramebuffer(int target, int framebuffer);

    void deleteFramebuffer(int framebuffer);

    void framebufferTexture2d(int target, int attachment, int textarget, int texture, int level);

    void framebufferRenderbuffer(int target, int attachment, int renderbufferTarget, int renderbuffer);

    int checkFramebufferStatus(int target);

    void drawBuffers(int[] attachments);

    int createRenderbuffer();

    void bindRenderbuffer(int target, int renderbuffer);

    void renderbufferStorage(int target, int internalFormat, int width, int height);

    void deleteRenderbuffer(int renderbuffer);

    void viewport(int x, int y, int width, int height);

    void scissor(int x, int y, int width, int height);

    void clearColor(float red, float green, float blue, float alpha);

    void clearStencil(int value);

    void clear(int mask);

    void colorMask(boolean red, boolean green, boolean blue, boolean alpha);

    void colorMaski(int index, boolean red, boolean green, boolean blue, boolean alpha);

    void stencilMask(int mask);

    void stencilFunc(int func, int ref, int mask);

    void stencilOp(int sfail, int dpfail, int dppass);

    void readBuffer(int mode);

    void readPixels(int x, int y, int width, int height, int format, int type, ByteBuffer pixels);

    long getTextureHandleArb(int textureId);

    void makeTextureHandleResidentArb(long handle);

    void makeTextureHandleNonResidentArb(long handle);

    /** 在需要建立未知兼容域基线前按需读取单个整数状态值。 */
    int getInteger(int pname);

    /** 读取多个整数状态值（例如视口矩形或裁剪矩形）。 */
    void getIntegerv(int pname, int[] out);

    /** 在需要建立未知兼容域基线前按需读取单个布尔开关状态。 */
    boolean isEnabled(int capability);

    /** 在需要建立未知兼容域基线前按需读取单个浮点状态值。 */
    float getFloat(int pname);

    /** 读取多个浮点状态值（例如清除颜色）。 */
    void getFloatv(int pname, float[] out);

    /** 在需要建立未知兼容域基线前按需读取 4 分量布尔状态（例如颜色写入掩码）。 */
    void getBooleanv(int pname, boolean[] out);

    void drawArrays(int mode, int first, int count);

    void drawElements(int mode, int count, int type, long indicesOffset);

    /**
     * 执行带顶点偏移的索引绘制，要求上下文支持 OpenGL 3.2 或 {@code GL_ARB_draw_elements_base_vertex}。
     *
     * @throws UnsupportedOperationException 当前上下文不支持 {@code baseVertex} 绘制
     */
    void drawElementsBaseVertex(int mode, int count, int type, long indicesOffset, int baseVertex);

    void drawArraysInstanced(int mode, int first, int count, int instanceCount);

    /**
     * 执行带起始实例偏移的实例化绘制，要求上下文支持 OpenGL 4.2 或 {@code GL_ARB_base_instance}。
     *
     * @throws UnsupportedOperationException 当前上下文不支持 {@code baseInstance} 绘制
     */
    void drawArraysInstancedBaseInstance(int mode, int first, int count, int instanceCount, int baseInstance);

    /**
     * 返回基于标准 LWJGL 3 的后端实现。
     */
    static GlBackend lwjgl3() {
        return Lwjgl3GlBackend.INSTANCE;
    }
}

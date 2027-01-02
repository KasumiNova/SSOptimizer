package github.kasuminova.flare2d.backend;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.jspecify.annotations.Nullable;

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

    default void disableVertexAttribArray(final int location) {
    }

    void vertexAttribPointer(int location, int components, int glType, boolean normalized, int strideBytes, long byteOffset);

    void vertexAttribIPointer(int location, int components, int glType, int strideBytes, long byteOffset);

    void vertexAttribDivisor(int location, int divisor);

    int createBuffer();

    void bindBuffer(int target, int buffer);

    void bufferData(int target, long sizeBytes, int usage);

    void bufferData(int target, ByteBuffer data, int usage);

    /**
     * 分配不可变缓冲存储，要求上下文支持 OpenGL 4.4 或 {@code GL_ARB_buffer_storage}。
     *
     * @throws UnsupportedOperationException 当前上下文不支持不可变缓冲存储
     */
    void bufferStorage(int target, long sizeBytes, int flags);

    /**
     * 映射缓冲区间并返回直接字节缓冲；驱动映射失败时返回 {@code null}。
     */
    @Nullable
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
     * 返回当前上下文是否支持异步 GPU 时间戳查询（OpenGL 3.3 或 {@code GL_ARB_timer_query}）。
     */
    default boolean supportsTimerQuery() {
        return false;
    }

    /**
     * 创建一个 GPU 查询对象 ID；不支持时返回 0。
     */
    default int createQuery() {
        return 0;
    }

    /**
     * 删除一个 GPU 查询对象。
     */
    default void deleteQuery(int queryId) {
    }

    /**
     * 向 GPU 命令流尾部写入一条异步 {@code GL_TIMESTAMP} 查询点。
     */
    default void recordTimestampQuery(int queryId) {
    }

    /**
     * 非阻塞检查指定查询对象结果是否已就绪。
     */
    default boolean isQueryResultAvailable(int queryId) {
        return false;
    }

    /**
     * 读取已就绪的 64 位无符号 GPU 纳秒计时结果。
     */
    default long getQueryResultUi64(int queryId) {
        return 0L;
    }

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

    /**
     * 链接顶点与片元着色器，支持在链接前按顺序绑定片元输出与顶点属性 location 名称（用于 GLSL 1.20 兼容路径）。
     */
    default int linkProgram(final int vertexShader,
                            final int fragmentShader,
                            final List<String> fragDataOutputs,
                            final List<String> attributeBindings) {
        return linkProgram(vertexShader, fragmentShader, fragDataOutputs);
    }

    void deleteShader(int shader);

    int getUniformLocation(int program, String name);

    void uniform1i(int location, int value);

    void uniform4i(int location, int x, int y, int z, int w);

    int getUniformBlockIndex(int program, String blockName);

    void uniformBlockBinding(int program, int blockIndex, int bindingPoint);

    void uniform1f(int location, float value);

    void uniform2f(int location, float x, float y);

    void uniform3f(int location, float x, float y, float z);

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

    int createTexture();

    void deleteTexture(int textureId);

    boolean isTexture(int textureId);

    void bindTexture(int target, int textureId);

    void bindTexture2d(int textureId);

    void texParameteri(int target, int pname, int param);

    void pixelStorei(int pname, int param);

    void texImage1dNull(int target, int level, int internalFormat, int width, int format, int type);

    void texSubImage1d(int target, int level, int xOffset, int width, int format, int type, ByteBuffer pixels);

    void texImage2dNull(int target, int level, int internalFormat, int width, int height, int format, int type);

    void texImage2d(int target, int level, int internalFormat, int width, int height, int format, int type, @Nullable ByteBuffer pixels);

    void texSubImage2d(int target, int level, int xOffset, int yOffset, int width, int height, int format, int type, ByteBuffer pixels);

    void compressedTexImage2d(int target, int level, int internalFormat, int width, int height, ByteBuffer data);

    void generateMipmap(int target);

    void copyTexImage2d(int target, int level, int internalFormat, int x, int y, int width, int height, int border);

    void copyTexSubImage2d(int target, int level, int xOffset, int yOffset, int x, int y, int width, int height);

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

    void renderbufferStorageMultisample(int target, int samples, int internalFormat, int width, int height);

    int getRenderbufferParameteri(int target, int pname);

    void deleteRenderbuffer(int renderbuffer);

    void blitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1,
                         int dstX0, int dstY0, int dstX1, int dstY1, int mask, int filter);

    void viewport(int x, int y, int width, int height);

    void scissor(int x, int y, int width, int height);

    void clearColor(float red, float green, float blue, float alpha);

    void clearStencil(int value);

    void clear(int mask);

    void colorMask(boolean red, boolean green, boolean blue, boolean alpha);

    void colorMaski(int index, boolean red, boolean green, boolean blue, boolean alpha);

    void stencilMask(int mask);

    default void stencilMaskSeparate(final int face, final int mask) {
        stencilMask(mask);
    }

    void stencilFunc(int func, int ref, int mask);

    default void stencilFuncSeparate(final int face, final int func, final int ref, final int mask) {
        stencilFunc(func, ref, mask);
    }

    void stencilOp(int sfail, int dpfail, int dppass);

    default void stencilOpSeparate(final int face, final int sfail, final int dpfail, final int dppass) {
        stencilOp(sfail, dpfail, dppass);
    }

    void drawBuffer(int mode);

    void readBuffer(int mode);

    void readPixels(int x, int y, int width, int height, int format, int type, ByteBuffer pixels);

    long getTextureHandleArb(int textureId);

    void makeTextureHandleResidentArb(long handle);

    void makeTextureHandleNonResidentArb(long handle);

    int getError();

    boolean getBoolean(int pname);

    @Nullable
    String getString(int pname);

    /**
     * 在需要建立未知兼容域基线前按需读取单个整数状态值。
     */
    int getInteger(int pname);

    /**
     * 读取多个整数状态值（例如视口矩形或裁剪矩形）。
     */
    void getIntegerv(int pname, int[] out);

    /**
     * 在需要建立未知兼容域基线前按需读取单个布尔开关状态。
     */
    boolean isEnabled(int capability);

    /**
     * 在需要建立未知兼容域基线前按需读取单个浮点状态值。
     */
    float getFloat(int pname);

    /**
     * 读取多个浮点状态值（例如清除颜色）。
     */
    void getFloatv(int pname, float[] out);

    /**
     * 在需要建立未知兼容域基线前按需读取 4 分量布尔状态（例如颜色写入掩码）。
     */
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
     * 供 Flare2D Tier 2A 兼容 VBO 回放路径使用的固定管线顶点数组开关与指针。
     */
    default void clientActiveTexture(final int textureUnit) {
    }

    default void enableClientState(final int array) {
    }

    default void disableClientState(final int array) {
    }

    default void vertexPointer(final int size, final int type, final int stride, final long byteOffset) {
    }

    default void texCoordPointer(final int size, final int type, final int stride, final long byteOffset) {
    }

    default void colorPointer(final int size, final int type, final int stride, final long byteOffset) {
    }

    default long getPointer(final int pname) {
        return 0L;
    }

    default int getVertexAttribI(final int location, final int pname) {
        return 0;
    }

    default long getVertexAttribPointer(final int location, final int pname) {
        return 0L;
    }

    default void matrixMode(final int mode) {
    }

    default void pushMatrix() {
    }

    default void popMatrix() {
    }

    default void loadIdentity() {
    }

    default void loadMatrixf(final float[] matrix) {
    }

    /**
     * 返回基于标准 LWJGL 3 的后端实现。
     */
    static GlBackend lwjgl3() {
        return Lwjgl3GlBackend.INSTANCE;
    }

}

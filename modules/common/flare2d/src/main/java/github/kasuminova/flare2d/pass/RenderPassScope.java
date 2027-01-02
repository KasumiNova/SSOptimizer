package github.kasuminova.flare2d.pass;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.StencilMode;

import java.nio.ByteBuffer;

/**
 * 渲染线程上的活动渲染通道作用域，统一管理通道内绘制、模板/多附件写掩码、SSBO 与高号纹理槽位，
 * 并在 {@link #close()} 时无条件精确还原所有修改过的 OpenGL 状态（不依赖 {@code glPushAttrib}）。
 */
@ExperimentalFlareApi
public interface RenderPassScope extends AutoCloseable {

    RenderPassDescriptor descriptor();

    boolean isOpen();

    /**
     * 设置指定颜色附件的 RGBA 写入掩码。
     */
    void setColorWriteMask(int attachmentIndex, boolean red, boolean green, boolean blue, boolean alpha);

    /**
     * 将本通道全部颜色附件的写入掩码统一设置为指定值。
     */
    void setAllColorWriteMasks(boolean red, boolean green, boolean blue, boolean alpha);

    /**
     * 以全写掩码清除通道模板缓冲为指定值。
     */
    void clearStencil(int value);

    /**
     * 配置模板写掩码、比较函数与测试动作，退出通道时自动还原旧模板状态。
     */
    void setStencilState(int writeMask, int func, int ref, int valueMask, int sfail, int dpfail, int dppass);

    /**
     * 将指定 SSBO 绑定到目标索引槽位，退出通道时自动解绑并恢复通用 SSBO 绑定。
     */
    void bindStorageBuffer(int bindingSlot, int bufferId);

    /**
     * 为指定已就绪管线更新 {@code vec4} uniform，必要时先激活其着色器程序。
     */
    void setUniform4f(RenderPipeline pipeline, String uniformName, float x, float y, float z, float w);

    /**
     * 为指定已就绪管线更新 {@code int} uniform，必要时先激活其着色器程序。
     */
    void setUniform1i(RenderPipeline pipeline, String uniformName, int value);

    /**
     * 为指定已就绪管线更新 {@code float} uniform，必要时先激活其着色器程序。
     */
    void setUniform1f(RenderPipeline pipeline, String uniformName, float value);

    /**
     * 为指定已就绪管线更新 {@code mat4} uniform，必要时先激活其着色器程序。
     */
    void setUniformMatrix4fv(RenderPipeline pipeline, String uniformName, boolean transpose, float[] matrix);

    /**
     * 准备并激活指定管线、状态与纹理槽位（支持 0..31 槽位；16..31 高号槽位在通道关闭时自动解绑）。
     */
    void preparePipeline(
                         RenderPipeline pipeline,
                         int vertexBufferId,
                         long baseByteOffset,
                         BlendMode blend,
                         StencilMode stencil,
                         AlphaTestMode alphaTest,
                         int[] textures,
                         int textureCount
    );

    /**
     * 使用当前已由 {@link #preparePipeline} 激活的管线与状态执行非实例化顶点数组绘制。
     */
    void drawArrays(int primitiveMode, int firstVertex, int vertexCount);

    /**
     * 使用已上传至环形流缓冲的 {@link RingSlice} 提交一次实例化绘制（支持 0..31 纹理槽位）。
     */
    void drawInstanced(
                       RenderPipeline pipeline,
                       RingSlice slice,
                       BlendMode blend,
                       StencilMode stencil,
                       AlphaTestMode alphaTest,
                       int[] textures,
                       int textureCount,
                       int instanceCount,
                       boolean useBaseInstance
    );

    /**
     * 使用已上传至环形流缓冲的 {@link RingSlice} 与索引缓冲提交一次索引绘制（支持 0..31 纹理槽位）。
     */
    void drawIndexed(
                     RenderPipeline pipeline,
                     RingSlice slice,
                     int elementBufferId,
                     int indexCount,
                     int indexType,
                     long indicesOffset,
                     int vertexOffsetInSlice,
                     boolean useBaseVertex,
                     BlendMode blend,
                     StencilMode stencil,
                     AlphaTestMode alphaTest,
                     int[] textures,
                     int textureCount
    );

    /**
     * 从当前通道目标帧缓冲读取像素到直接字节缓冲。
     */
    void readPixels(int x, int y, int width, int height, int format, int type, ByteBuffer dst);

    /**
     * 幂等关闭通道，刷出挂起批次并还原所有被本通道修改过的 OpenGL 状态。
     */
    @Override
    void close();

}

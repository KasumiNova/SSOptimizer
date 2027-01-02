package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

/**
 * {@link CommandSegment#replay(CommandSink)} 回放期间接收录制条目的回调接口。
 */
@ExperimentalFlareApi
public interface CommandSink {

    /**
     * 消费一条现代实例化绘制条目。
     * 传入的 {@code dataPage} 仅在所属命令段生命周期内有效，调用方不得修改其内容或持有跨帧引用。
     */
    void onDrawInstanced(
                         RenderPipeline pipeline,
                         @Nullable BlendMode blendOverride,
                         int textureId,
                         ByteBuffer dataPage,
                         int offset,
                         int byteLength,
                         int instanceCount
    );

    /**
     * 消费一条显式多纹理绑定表的现代实例化绘制条目。
     */
    default void onDrawInstancedMulti(
            RenderPipeline pipeline,
            @Nullable BlendMode blendOverride,
            int @Nullable [] textures,
            int textureCount,
            ByteBuffer dataPage,
            int offset,
            int byteLength,
            int instanceCount
    ) {
        throw new UnsupportedOperationException("当前 CommandSink 不支持显式多纹理实例化绘制");
    }

    /**
     * 消费一条开启声明式渲染通道条目。
     */
    void onBeginRenderPass(RenderPassDescriptor descriptor);

    /**
     * 消费一条结束声明式渲染通道条目。
     */
    void onEndRenderPass();

    /**
     * 消费一条非实例化顶点数组绘制条目。
     */
    void onDrawArrays(
                      RenderPipeline pipeline,
                      @Nullable BlendMode blendOverride,
                      int textureId,
                      ByteBuffer dataPage,
                      int offset,
                      int byteLength,
                      int vertexCount
    );

    /**
     * 消费一条显式多纹理绑定表的非实例化顶点数组绘制条目。
     */
    default void onDrawArraysMulti(RenderPipeline pipeline,
                                   @Nullable BlendMode blendOverride,
                                   int @Nullable [] textures,
                                   int textureCount,
                                   ByteBuffer dataPage,
                                   int offset,
                                   int byteLength,
                                   int vertexCount
    ) {
        throw new UnsupportedOperationException("当前 CommandSink 不支持显式多纹理顶点数组绘制");
    }

    /**
     * 消费一条使用设备共享静态 Quad EBO 的四边形绘制条目。
     */
    default void onDrawQuads(RenderPipeline pipeline,
                             @Nullable BlendMode blendOverride,
                             int textureId,
                             int @Nullable [] textures,
                             int textureCount,
                             ByteBuffer dataPage,
                             int offset,
                             int byteLength,
                             int quadCount
    ) {
        throw new UnsupportedOperationException("当前 CommandSink 不支持共享 Quad EBO 绘制");
    }

    /**
     * 消费一条索引绘制条目。
     */
    void onDrawIndexed(
                       RenderPipeline pipeline,
                       @Nullable BlendMode blendOverride,
                       int textureId,
                       int elementBufferId,
                       int indexCount,
                       int indexType,
                       long indicesOffset,
                       ByteBuffer dataPage,
                       int offset,
                       int byteLength,
                       int vertexCount
    );

    /**
     * 消费一条显式多纹理绑定表的索引绘制条目。
     */
    default void onDrawIndexedMulti(RenderPipeline pipeline,
                                    @Nullable BlendMode blendOverride,
                                    int @Nullable [] textures,
                                    int textureCount,
                                    int elementBufferId,
                                    int indexCount,
                                    int indexType,
                                    long indicesOffset,
                                    ByteBuffer dataPage,
                                    int offset,
                                    int byteLength,
                                    int vertexCount
    ) {
        throw new UnsupportedOperationException("当前 CommandSink 不支持显式多纹理索引绘制");
    }

    /**
     * 消费一条 1 分量浮点 Uniform 更新条目。
     */
    default void onUniform1f(RenderPipeline pipeline, String uniformName, float x) {
        throw new UnsupportedOperationException("当前 CommandSink 不支持 uniform1f");
    }

    /**
     * 消费一条 2 分量浮点 Uniform 更新条目。
     */
    default void onUniform2f(RenderPipeline pipeline, String uniformName, float x, float y) {
        throw new UnsupportedOperationException("当前 CommandSink 不支持 uniform2f");
    }

    /**
     * 消费一条 4 分量浮点 Uniform 更新条目。
     */
    default void onUniform4f(RenderPipeline pipeline, String uniformName, float x, float y, float z, float w) {
        throw new UnsupportedOperationException("当前 CommandSink 不支持 uniform4f");
    }

    /**
     * 消费一条 4x4 浮点矩阵 Uniform 更新条目。
     */
    default void onUniformMatrix4f(RenderPipeline pipeline, String uniformName, float[] matrix16) {
        throw new UnsupportedOperationException("当前 CommandSink 不支持 uniformMatrix4f");
    }

    /**
     * 消费一条缓冲子区间更新条目。
     */
    void onUploadBuffer(
                        int target,
                        int bufferId,
                        long dstOffset,
                        ByteBuffer dataPage,
                        int offset,
                        int byteLength
    );

    /**
     * 消费一条 GPU 缓冲复制条目。
     */
    void onCopyBuffer(int srcBufferId, long srcOffset, int dstBufferId, long dstOffset, long byteLength);

    /**
     * 消费一条像素读回条目。
     */
    void onReadPixels(int x, int y, int width, int height, int format, int type, ByteBuffer dst);

    /**
     * 消费一条推进动态模板参考值的条目。
     */
    default void onNextStencilRef() {
        throw new UnsupportedOperationException("当前 CommandSink 不支持动态模板参考值推进");
    }

    /**
     * 消费一条兼容域执行条目。
     */
    void onLegacy(Runnable legacyAction);

    /**
     * 消费一条推迟至离开现代域前执行的兼容域退出条目。
     */
    default void onDeferredLegacyExit(final @Nullable Object mergeKey, final Runnable exitAction) {
        onLegacy(exitAction);
    }

    /**
     * 消费一条外部宿主载荷条目。
     */
    default void onExternal(Object payload) {
        throw new UnsupportedOperationException("当前 CommandSink 不支持外部载荷条目");
    }

    /**
     * 消费一条嵌套子命令段条目。
     */
    default void onChildSegment(CommandSegment child) {
        child.replay(this);
    }

}

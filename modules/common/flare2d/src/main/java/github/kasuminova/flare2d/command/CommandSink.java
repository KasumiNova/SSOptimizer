package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;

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
            BlendMode blendOverride,
            int textureId,
            ByteBuffer dataPage,
            int offset,
            int byteLength,
            int instanceCount
    );

    /** 消费一条开启声明式渲染通道条目。 */
    void onBeginRenderPass(RenderPassDescriptor descriptor);

    /** 消费一条结束声明式渲染通道条目。 */
    void onEndRenderPass();

    /** 消费一条非实例化顶点数组绘制条目。 */
    void onDrawArrays(
            RenderPipeline pipeline,
            BlendMode blendOverride,
            int textureId,
            ByteBuffer dataPage,
            int offset,
            int byteLength,
            int vertexCount
    );

    /** 消费一条索引绘制条目。 */
    void onDrawIndexed(
            RenderPipeline pipeline,
            BlendMode blendOverride,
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

    /** 消费一条缓冲子区间更新条目。 */
    void onUploadBuffer(
            int target,
            int bufferId,
            long dstOffset,
            ByteBuffer dataPage,
            int offset,
            int byteLength
    );

    /** 消费一条 GPU 缓冲复制条目。 */
    void onCopyBuffer(int srcBufferId, long srcOffset, int dstBufferId, long dstOffset, long byteLength);

    /** 消费一条像素读回条目。 */
    void onReadPixels(int x, int y, int width, int height, int format, int type, ByteBuffer dst);

    /** 消费一条兼容域执行条目。 */
    void onLegacy(Runnable legacyAction);
}

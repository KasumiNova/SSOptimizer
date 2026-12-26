package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.ExperimentalFlareApi;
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

    /** 消费一条兼容域执行条目。 */
    void onLegacy(Runnable legacyAction);
}

package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;

/**
 * {@link CommandList#replay(CommandSink)} 回放期间接收录制条目的回调接口。
 */
@ExperimentalFlareApi
public interface CommandSink {

    /**
     * 消费一条现代实例化绘制条目。
     * 传入的 {@code instanceData} 数组仅在本次回调期间有效，调用方不应持有其长期引用。
     */
    void onDrawInstanced(
            RenderPipeline pipeline,
            BlendMode blendOverride,
            int textureId,
            byte[] instanceData,
            int offset,
            int byteLength,
            int instanceCount
    );

    /** 消费一条兼容域执行条目。 */
    void onLegacy(Runnable legacyAction);
}

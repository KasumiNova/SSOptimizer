package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;

/**
 * 线程独占录制的帧内渲染命令列表，支持帧间 {@link #reset()} 复用内部缓冲。
 *
 * <p>线程模型约束：单个实例同一时间仅允许一个录制线程写入，录制完成后交由渲染线程顺序回放；
 * 多个工作线程可各自持有独立实例并行录制，再由渲染线程按确定顺序批量提交。
 */
@ExperimentalFlareApi
public interface CommandList {

    /**
     * 录制一条实例化绘制条目，将 {@code instanceData[offset..offset+byteLength)} 复制进内部连续缓冲。
     * 当 {@code instanceCount == 0} 或 {@code byteLength == 0} 时为空操作。
     *
     * @param pipeline      目标渲染管线
     * @param blendOverride 动态混合模式覆盖；为 {@code null} 时使用管线默认混合模式
     * @param textureId     本批实例使用的 2D 纹理 ID
     * @param instanceData  包含紧凑实例字节流的源数组
     * @param offset        源数组起始字节偏移
     * @param byteLength    本次写入的字节长度，必须等于 {@code instanceCount * pipeline.descriptor().vertexLayout().strideBytes()}
     * @param instanceCount 实例数量
     * @throws IllegalArgumentException 参数越界、字节长度与步长不匹配，或向未开启 {@code dynamicBlend} 的管线传入不兼容混合覆盖
     */
    void drawInstanced(
            RenderPipeline pipeline,
            BlendMode blendOverride,
            int textureId,
            byte[] instanceData,
            int offset,
            int byteLength,
            int instanceCount
    );

    /**
     * 录制一条兼容域 OpenGL 动作。
     * 执行器回放该条目之前会先刷出前置现代合批并还原受污染的兼容域状态。
     */
    void recordLegacy(Runnable legacyAction);

    boolean isEmpty();

    int entryCount();

    /**
     * 清空已录制条目并释放对象引用，同时保留底层数组容量供下一帧复用。
     */
    void reset();

    /**
     * 按录制顺序向给定 {@link CommandSink} 回放全部条目。
     */
    void replay(CommandSink sink);

    /** 创建新的可复用命令列表实例。 */
    static CommandList create() {
        return new CommandListImpl();
    }
}

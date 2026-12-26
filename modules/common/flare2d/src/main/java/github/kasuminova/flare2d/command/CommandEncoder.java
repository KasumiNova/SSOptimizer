package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;

import java.nio.ByteBuffer;

/**
 * 录制线程独占的现代绘制命令编码器。
 *
 * <p>编码器维护可复用的 CPU 数据页：通过 {@link #drawInstanced(RenderPipeline, BlendMode, int, int, InstanceWriter)}
 * 允许调用方在数据页内原地打包实例数据，避免中间数组二次拷贝。
 * 调用 {@link #seal()} 后进入只读封口态，禁止继续写入，直至消费完成后调用 {@link #reset()} 复用。
 */
@ExperimentalFlareApi
public interface CommandEncoder {

    /**
     * 在编码器预留的 CPU 数据页区间内原地写入实例字节的回调。
     */
    @FunctionalInterface
    interface InstanceWriter {
        void write(ByteBuffer dst, int byteOffset);
    }

    /**
     * 预留连续 CPU 数据页空间并原地编码一条实例化绘制条目。
     * 若 {@code writer} 抛出异常，不推进写游标也不追加条目，编码器维持调用前状态。
     */
    void drawInstanced(
            RenderPipeline pipeline,
            BlendMode blendOverride,
            int textureId,
            int instanceCount,
            InstanceWriter writer
    );

    /**
     * 从已有字节数组复制并编码一条实例化绘制条目。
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
     * 在当前逻辑位置插入一条兼容域动作；回放时先刷出挂起的现代合批并还原兼容域状态后再执行。
     */
    void recordLegacy(Runnable legacyAction);

    /** 返回当前是否尚未录制任何条目。 */
    boolean isEmpty();

    /** 返回当前已录制的条目数。 */
    int entryCount();

    /** 返回编码器是否处于已封口只读态。 */
    boolean isSealed();

    /**
     * 封口当前编码内容并返回只读 {@link CommandSegment}。
     * 封口后禁止继续写入，重复调用返回同一只读视图直至 {@link #reset()}。
     */
    CommandSegment seal();

    /** 清空已录制条目并解除封口状态，保留内部数据页容量供下一轮复用。 */
    void reset();

    /** 创建新的独占命令编码器。 */
    static CommandEncoder create() {
        return new CommandEncoderImpl();
    }
}

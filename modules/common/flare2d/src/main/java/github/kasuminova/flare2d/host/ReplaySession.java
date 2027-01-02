package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.RingSliceView;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pass.RenderPassScope;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.StencilMode;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * 渲染线程专用的连续回放会话。
 *
 * <p>跨多个 {@link CommandSegment} 维持活跃管线、合并窗口与现代域状态，不再要求每个段退出时强制恢复兼容域状态；
 * 仅在遇到兼容域动作、显式调用 {@link #ensureLegacy()} 或整帧结束时刷出挂起合批并还原受污染的兼容域状态。
 *
 * <p>同时提供统一的现代管线准备、实例化绘制与索引绘制执行入口，消除各绘制器重复的着色器编译、VAO 绑定与状态差分逻辑。
 */
@ExperimentalFlareApi
public interface ReplaySession {

    /**
     * 连续回放单个已封口命令段并尝试与前序挂起批次合并。
     * 返回时保留现代域与未满合批窗口，不强制退出兼容域；
     * 调用方将 {@code segment} 的释放责任移交给会话，会话在其 CPU 数据页消费完毕或合批冲刷清理后调用 {@link CommandSegment#release()}。
     */
    void executeSegment(CommandSegment segment);

    /**
     * 按严格顺序连续回放多个命令段并跨段合批，返回时保留当前会话状态；
     * 会话负责在各段数据页消费完毕或异常中止时调用 {@link CommandSegment#release()}。
     */
    void executeSegments(List<CommandSegment> segments);

    /**
     * 刷出当前挂起的自动合批窗口，但保持在现代域内不触发兼容域还原。
     */
    void flushOpenBatch();

    /**
     * 开启一条声明式渲染通道并返回受控的 {@link RenderPassScope}。
     * 不允许在已有未关闭通道的情况下嵌套开启；调用方应使用 try-with-resources 确保关闭。
     */
    RenderPassScope beginRenderPass(RenderPassDescriptor descriptor);

    /**
     * 返回当前是否存在尚未关闭的渲染通道。
     */
    boolean hasActiveRenderPass();

    /**
     * 在当前上下文纪元下准备指定管线（按需编译着色器与配置 VAO 顶点属性），并自动维护状态跟踪器与未知基线捕获。
     * 若中途失败，使现代绑定缓存失效并向上传播原始异常。
     */
    void preparePipeline(RenderPipeline pipeline, int vertexBufferId, long baseByteOffset);

    /**
     * 使用已完成数据上传的 {@link RingSliceView} 直接提交一次实例化绘制。
     * 内部统一完成挂起批次刷出、管线准备、状态差分与实例化绘制调用。
     *
     * <p>传入的切片视图仅在本次调用期间被即时读取；实现方不得把视图实例保存为跨调用状态，
     * 调用方可安全传入线程私有的可复用 {@code RingSliceCursor}。
     */
    void submitInstanced(
                         RenderPipeline pipeline,
                         RingSliceView slice,
                         @Nullable BlendMode blend,
                         @Nullable StencilMode stencil,
                         @Nullable AlphaTestMode alphaTest,
                         int @Nullable [] textures,
                         int textureCount,
                         int instanceCount,
                         boolean useBaseInstance
    );

    default void submitInstanced(RenderPipeline pipeline,
                                 RingSlice slice,
                                 @Nullable BlendMode blend,
                                 @Nullable StencilMode stencil,
                                 @Nullable AlphaTestMode alphaTest,
                                 int @Nullable [] textures,
                                 int textureCount,
                                 int instanceCount,
                                 boolean useBaseInstance
    ) {
        submitInstanced(pipeline, (RingSliceView) slice, blend, stencil, alphaTest, textures, textureCount, instanceCount, useBaseInstance);
    }

    /**
     * 使用已完成数据上传的 {@link RingSliceView} 与指定索引缓冲提交一次索引绘制。
     * 内部统一完成挂起批次刷出、管线准备、状态差分、VAO 内 EBO 差分绑定与索引绘制调用。
     *
     * <p>传入的切片视图仅在本次调用期间被即时读取；实现方不得把视图实例保存为跨调用状态，
     * 调用方可安全传入线程私有的可复用 {@code RingSliceCursor}。
     *
     * @param vertexOffsetInSlice 相对于 {@code slice} 起始位置的非负顶点偏移；
     *                            上下文支持 {@code drawElementsBaseVertex} 时作为基础顶点偏移下发，
     *                            否则自动折叠为 VAO 顶点属性字节基址偏移
     */
    void submitIndexed(
                       RenderPipeline pipeline,
                       RingSliceView slice,
                       int elementBufferId,
                       int indexCount,
                       int indexType,
                       long indicesOffset,
                       int vertexOffsetInSlice,
                       boolean useBaseVertex,
                       @Nullable BlendMode blend,
                       @Nullable StencilMode stencil,
                       @Nullable AlphaTestMode alphaTest,
                       int @Nullable [] textures,
                       int textureCount
    );

    default void submitIndexed(RenderPipeline pipeline,
                               RingSlice slice,
                               int elementBufferId,
                               int indexCount,
                               int indexType,
                               long indicesOffset,
                               int vertexOffsetInSlice,
                               boolean useBaseVertex,
                               @Nullable BlendMode blend,
                               @Nullable StencilMode stencil,
                               @Nullable AlphaTestMode alphaTest,
                               int @Nullable [] textures,
                               int textureCount
    ) {
        submitIndexed(pipeline, (RingSliceView) slice, elementBufferId, indexCount, indexType, indicesOffset,
                vertexOffsetInSlice, useBaseVertex, blend, stencil, alphaTest, textures, textureCount);
    }

    /**
     * 刷出全部挂起合批并将受污染的现代域状态还原回兼容域。
     */
    void ensureLegacy();

    /**
     * 消费并归零当前提交周期内累计的回放统计（绘制、合批中断、上传字节、回绕、Fence 等待与状态切换）。
     * 仅限渲染线程在单次提交终结时调用。
     */
    default FlareReplayStatsSnapshot drainSubmissionStats() {
        return FlareReplayStatsSnapshot.EMPTY;
    }

    /**
     * 无分配清零当前提交周期内累计的回放统计，供关闭观测录制时保持渲染线程零分配并防止历史计数混入后续录制。
     */
    default void resetSubmissionStats() {
    }

    /**
     * 开关详细断批转移对与按管线流量统计（仅在观测开启时激活，常态关闭时零分配）。
     */
    default void setDetailedDiagnosticsEnabled(boolean enabled) {
    }

    /**
     * 消费并归零当前观测周期内累计的断批转移对与管线工作量 Top 榜单。
     */
    default FlareReplayDiagnosticsSnapshot drainDiagnostics(int topLimit) {
        return FlareReplayDiagnosticsSnapshot.EMPTY;
    }

    /**
     * 清零详细诊断累加器。
     */
    default void resetDiagnostics() {
    }

}

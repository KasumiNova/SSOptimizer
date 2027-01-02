package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pass.RenderTarget;
import github.kasuminova.flare2d.pass.RenderTargetDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.state.GlStateTracker;

import java.util.List;

/**
 * Flare2D 受限宿主控制接口，供渲染队列回放器、桥接解释层及尚未迁入声明式录制路径的内部扩展使用。
 *
 * <p>普通业务模块应只持有 {@link #publicDevice()} 返回的独立 {@link FlareDevice} 视图，
 * 不得直接依赖底层 {@link GlBackend}、{@link GlStateTracker}、{@link StreamingRingBuffer} 或 {@link ReplaySession}。
 */
@ExperimentalFlareApi
public interface FlareGlHost extends AutoCloseable {

    /**
     * 返回隔离了宿主权限的公开 {@link FlareDevice} 视图，调用方无法将其强转回 {@link FlareGlHost}。
     */
    FlareDevice publicDevice();

    /**
     * 返回底层 OpenGL 后端实现。
     */
    GlBackend backend();

    /**
     * 返回当前上下文纪元的能力快照。
     */
    GlCapabilitiesProfile capabilities();

    /**
     * 返回当前设备维护的双域 OpenGL 状态跟踪器。
     */
    GlStateTracker stateTracker();

    /**
     * 返回设备共享的 GPU 流式环形上传缓冲。
     */
    StreamingRingBuffer streamingBuffer();

    /**
     * 配置是否禁用共享流式环形缓冲的持久映射路径（供特定已知驱动缺陷规避使用）。
     */
    default void setPersistentBufferMappingDisabled(boolean disabled) {
    }

    /**
     * 配置是否启用二级兼容回放路径（Tier 2A 标准 2D VBO+EBO 与 Tier 2B GL 2.1 无 VAO 自定义着色器）。
     * 用于在 Windows Intel 等需规避 GL 3.3 兼容上下文缺陷的驱动上仍维持全量合批加速。
     */
    default void setLegacyFallbackEnabled(boolean enabled) {
    }

    /**
     * 返回当前是否启用了二级兼容回放路径。
     */
    default boolean isLegacyFallbackEnabled() {
        return false;
    }

    /**
     * 返回当前上下文实际生效的 Flare2D 回放层级标识（{@code TIER1} / {@code TIER2}）。
     */
    default String activeTierLabel() {
        return isLegacyFallbackEnabled() ? "TIER2" : "TIER1";
    }

    /**
     * 获取或按需扩容设备共享的静态四边形索引缓冲（每四边形 6 个 {@code GL_UNSIGNED_SHORT} 索引，单批上限 16383 个四边形）。
     * 仅限渲染线程调用；上下文重建时自动重置。
     */
    int sharedQuadEbo(int minQuads);

    /**
     * 返回渲染线程复用的帧级连续回放会话。
     */
    ReplaySession replaySession();

    /**
     * 注册一条声明式渲染管线，着色器编译与 VAO 创建推迟至渲染线程首次绘制时按上下文纪元懒执行。
     */
    RenderPipeline registerPipeline(RenderPipelineDescriptor descriptor);

    /**
     * 在持有 OpenGL 上下文的渲染线程中注销一条已注册管线并释放其着色器与 VAO 资源。
     */
    void unregisterPipeline(RenderPipeline pipeline);

    /**
     * 注册一个离屏渲染目标，FBO 与可选模板缓冲推迟至渲染线程首次使用时懒创建。
     */
    RenderTarget createRenderTarget(RenderTargetDescriptor descriptor);

    /**
     * 在持有 OpenGL 上下文的渲染线程中注销一个离屏渲染目标并释放其 FBO 与模板缓冲资源。
     */
    void destroyRenderTarget(RenderTarget target);

    /**
     * 创建可供录制线程独占复用的命令编码器。
     */
    CommandEncoder createEncoder();

    /**
     * 顺序执行单个命令段，无论正常完成还是异常退出都在返回前还原兼容域状态。
     */
    void execute(CommandSegment segment);

    /**
     * 顺序执行多个命令段并跨段合批，无论正常完成还是异常退出都在返回前还原兼容域状态。
     */
    void executeAll(CommandSegment[] segments, int count);

    /**
     * 顺序执行命令段列表并跨段合批，无论正常完成还是异常退出都在返回前还原兼容域状态。
     */
    void executeAll(List<CommandSegment> segments);

    /**
     * 返回当前上下文纪元编号。
     */
    int contextEpoch();

    /**
     * 通知宿主 OpenGL 上下文已重建：递增纪元、清空能力缓存与状态跟踪，并作废全部管线与环缓冲句柄。
     */
    void onContextRecreated();

    /**
     * 在有效 OpenGL 上下文中释放全部已注册管线与共享环形流缓冲。
     */
    @Override
    void close();

    /**
     * 使用标准 LWJGL 3 后端与默认环形缓冲配置创建宿主实例。
     */
    static FlareGlHost createLwjgl3() {
        return create(GlBackend.lwjgl3());
    }

    /**
     * 使用指定 {@link GlBackend} 与默认环形缓冲配置（24 MiB / 4 段）创建宿主实例。
     */
    static FlareGlHost create(final GlBackend backend) {
        return new FlareGlHostImpl(
                backend,
                FlareGlHostImpl.DEFAULT_RING_BUFFER_BYTES,
                FlareGlHostImpl.DEFAULT_RING_SEGMENTS,
                FlareGlHostImpl.DEFAULT_MAX_BATCH_INSTANCES
        );
    }

    /**
     * 使用指定 {@link GlBackend} 与环形缓冲容量/段数创建宿主实例。
     */
    static FlareGlHost create(final GlBackend backend, final int ringBufferBytes, final int ringSegments) {
        return new FlareGlHostImpl(
                backend,
                ringBufferBytes,
                ringSegments,
                FlareGlHostImpl.DEFAULT_MAX_BATCH_INSTANCES
        );
    }

    /**
     * 使用指定 {@link GlBackend}、环形缓冲容量/段数与单批最大实例上限创建宿主实例。
     */
    static FlareGlHost create(final GlBackend backend,
                              final int ringBufferBytes,
                              final int ringSegments,
                              final int maxBatchInstances) {
        return new FlareGlHostImpl(backend, ringBufferBytes, ringSegments, maxBatchInstances);
    }

}

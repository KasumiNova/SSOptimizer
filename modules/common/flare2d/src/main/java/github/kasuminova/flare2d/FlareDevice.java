package github.kasuminova.flare2d;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandList;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.state.GlStateTracker;

import java.util.List;

/**
 * Flare2D 通用渲染底座的顶层设备接口，统一管理底层 GL 后端、双域状态跟踪器、已注册管线与共享环形流缓冲。
 *
 * <p>线程模型约束：
 * <ul>
 *     <li>{@link #createCommandList()} 与 {@link #registerPipeline(RenderPipelineDescriptor)} 可在初始化或录制阶段调用；</li>
 *     <li>{@link #capabilities()}、{@link #unregisterPipeline(RenderPipeline)}、{@link #execute(CommandList)}、
 *     {@link #executeAll}、{@link #onContextRecreated()} 与 {@link #close()} 仅限持有 OpenGL 上下文的渲染线程调用。</li>
 * </ul>
 */
@ExperimentalFlareApi
public interface FlareDevice extends AutoCloseable {

    /** 返回当前设备绑定的底层 OpenGL 后端实现。 */
    GlBackend backend();

    /** 返回当前上下文纪元的能力快照，必要时在渲染线程执行一次懒探测。 */
    GlCapabilitiesProfile capabilities();

    /** 返回当前设备维护的双域 OpenGL 状态跟踪器。 */
    GlStateTracker stateTracker();

    /** 返回当前设备共享的 GPU 流式环形上传缓冲。 */
    StreamingRingBuffer streamingBuffer();

    /**
     * 注册一条声明式渲染管线。
     * 着色器编译与 VAO 创建推迟至渲染线程首次绘制该管线时按上下文纪元懒执行。
     */
    RenderPipeline registerPipeline(RenderPipelineDescriptor descriptor);

    /**
     * 从设备注销一条已注册管线并释放其在当前上下文中的着色器与 VAO 资源。
     * 仅限持有 OpenGL 上下文的渲染线程调用。
     */
    void unregisterPipeline(RenderPipeline pipeline);

    /** 创建可供录制线程独占复用的命令列表。 */
    CommandList createCommandList();

    /**
     * 按顺序执行单个命令列表，并在内部自动合并相邻的兼容绘制条目。
     * 无论正常完成还是异常退出，返回前都会调用 {@link GlStateTracker#ensureLegacy()} 还原受污染的兼容域状态。
     */
    void execute(CommandList list);

    /**
     * 按严格顺序回放 {@code lists[0..count-1]}，并跨相邻 {@link CommandList} 边界自动合批。
     * 遇到管线/混合变更、纹理槽位满或任意 {@code recordLegacy} 条目时立即刷出当前合批。
     * 无论正常完成还是异常退出，返回前都会调用 {@link GlStateTracker#ensureLegacy()} 还原受污染的兼容域状态。
     */
    void executeAll(CommandList[] lists, int count);

    /**
     * 按严格顺序回放列表集合，并跨相邻 {@link CommandList} 边界自动合批。
     * 无论正常完成还是异常退出，返回前都会调用 {@link GlStateTracker#ensureLegacy()} 还原受污染的兼容域状态。
     */
    void executeAll(List<CommandList> lists);

    /** 返回当前上下文纪元编号，每次 {@link #onContextRecreated()} 后递增。 */
    int contextEpoch();

    /**
     * 通知设备 OpenGL 上下文已重建：递增纪元编号、重置能力缓存与双域状态，并作废所有已注册管线与环形缓冲句柄。
     */
    void onContextRecreated();

    /** 在有效 OpenGL 上下文中释放全部已注册管线与环形流缓冲资源。 */
    @Override
    void close();

    /** 使用标准 LWJGL 3 后端与默认环形缓冲配置创建设备。 */
    static FlareDevice createLwjgl3() {
        return create(GlBackend.lwjgl3());
    }

    /** 使用指定 {@link GlBackend} 与默认环形缓冲配置（4 MiB / 4 段）创建设备。 */
    static FlareDevice create(final GlBackend backend) {
        return new FlareDeviceImpl(
                backend,
                FlareDeviceImpl.DEFAULT_RING_BUFFER_BYTES,
                FlareDeviceImpl.DEFAULT_RING_SEGMENTS,
                FlareDeviceImpl.DEFAULT_MAX_BATCH_INSTANCES
        );
    }

    /** 使用指定 {@link GlBackend} 与环形缓冲容量/段数创建设备。 */
    static FlareDevice create(final GlBackend backend, final int ringBufferBytes, final int ringSegments) {
        return new FlareDeviceImpl(
                backend,
                ringBufferBytes,
                ringSegments,
                FlareDeviceImpl.DEFAULT_MAX_BATCH_INSTANCES
        );
    }

    /** 使用指定 {@link GlBackend}、环形缓冲容量/段数与单批最大实例上限创建设备。 */
    static FlareDevice create(final GlBackend backend,
                              final int ringBufferBytes,
                              final int ringSegments,
                              final int maxBatchInstances) {
        return new FlareDeviceImpl(backend, ringBufferBytes, ringSegments, maxBatchInstances);
    }
}

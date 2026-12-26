package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.backend.GlBackend;

/**
 * 已注册的可执行渲染管线句柄，负责按上下文纪元懒编译着色器程序与配置 VAO。
 *
 * <p>线程模型约束：只读访问 {@link #descriptor()} 可跨线程安全调用；
 * {@link #prepare}、{@link #onContextRecreated()} 与 {@link #close()} 仅限渲染线程调用。
 */
@ExperimentalFlareApi
public interface RenderPipeline extends AutoCloseable {

    RenderPipelineDescriptor descriptor();

    boolean isReady();

    int programId();

    int vaoId();

    int preparedContextEpoch();

    /**
     * 查询并缓存当前已编译着色器程序中指定 uniform 的位置。
     * 未就绪时抛出 {@link IllegalStateException}；uniform 不存在时返回 {@code -1}。
     */
    int uniformLocation(String name);

    /**
     * 确保着色器程序已针对当前 {@code contextEpoch} 编译完成，且 VAO 已绑定至给定 VBO 与起始字节偏移。
     *
     * @return 若本次调用执行了程序编译或 VAO 属性重绑则返回 {@code true}；已就绪且无需变更时返回 {@code false}
     */
    boolean prepare(int vertexBufferId, long baseByteOffset, int contextEpoch);

    /** 上下文重建后作废旧句柄，供下次使用时自动重建。 */
    void onContextRecreated();

    /** 在有效 OpenGL 上下文中释放着色器程序与 VAO。 */
    @Override
    void close();

    /** 基于指定 {@link GlBackend} 与描述创建管线实例。 */
    static RenderPipeline create(final GlBackend backend, final RenderPipelineDescriptor descriptor) {
        return new RenderPipelineImpl(backend, descriptor);
    }
}

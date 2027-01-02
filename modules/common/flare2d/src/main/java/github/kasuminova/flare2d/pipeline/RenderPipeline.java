package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.backend.GlBackend;
import org.jspecify.annotations.Nullable;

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

    /**
     * 供 Tier 2B（GL 2.0/2.1 无 VAO 兼容路径）编译并准备 {@link ShaderSource#hasGl21Fallback()} 程序。
     *
     * @return 若本次调用执行了兼容程序编译则返回 {@code true}
     */
    default boolean prepareFallbackGl21(final int contextEpoch) {
        throw new UnsupportedOperationException("当前管线不支持 GL 2.1 兼容程序路径");
    }

    default boolean isFallbackReady() {
        return false;
    }

    default int fallbackProgramId() {
        return 0;
    }

    default int fallbackUniformLocation(final String name) {
        throw new IllegalStateException("GL 2.1 兼容管线尚未就绪");
    }

    /**
     * 上下文重建后作废旧句柄，供下次使用时自动重建。
     */
    void onContextRecreated();

    /**
     * 在有效 OpenGL 上下文中释放着色器程序与 VAO。
     */
    @Override
    void close();

    /**
     * 返回最近一次 {@link #prepare} 调用是否实际切换了当前 OpenGL 着色器程序。
     * 命中共享程序缓存时不会调用 {@code glUseProgram}，调用方据此决定是否同步程序绑定状态。
     */
    default boolean lastPrepareBoundProgram() {
        return true;
    }

    /**
     * 基于指定 {@link GlBackend} 与描述创建管线实例。
     */
    static RenderPipeline create(final GlBackend backend, final RenderPipelineDescriptor descriptor) {
        return new RenderPipelineImpl(backend, descriptor, null);
    }

    /**
     * 基于指定 {@link GlBackend}、描述与可选共享程序缓存创建管线实例。
     */
    static RenderPipeline create(final GlBackend backend,
                                 final RenderPipelineDescriptor descriptor,
                                 final @Nullable ShaderProgramCache programCache) {
        return new RenderPipelineImpl(backend, descriptor, programCache);
    }

}

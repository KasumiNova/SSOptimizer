package github.kasuminova.flare2d;

import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.pass.RenderTarget;
import github.kasuminova.flare2d.pass.RenderTargetDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.texture.CompressedMipLevel;
import github.kasuminova.flare2d.texture.Texture2DDescriptor;
import github.kasuminova.flare2d.texture.TextureFilter;
import github.kasuminova.flare2d.texture.TextureWrap;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * 面向业务模块与 SSOMod 的 Flare2D 公开设备接口。
 *
 * <p>仅开放只读能力快照、声明式管线生命周期与命令编码器申请能力，
 * 不直接暴露底层 {@code GlBackend}、{@code GlStateTracker}、回放会话与流式上传缓冲。
 *
 * <p>线程模型约束：
 * <ul>
 * <li>{@link #createEncoder()}、{@link #registerPipeline(RenderPipelineDescriptor)} 与 {@link #createRenderTarget(RenderTargetDescriptor)}
 * 可在初始化或录制阶段调用；</li>
 * <li>{@link #contextEpoch()} 可跨线程只读查询；</li>
 * <li>{@link #capabilities()}、{@link #unregisterPipeline(RenderPipeline)}、{@link #destroyRenderTarget(RenderTarget)} 与 {@link #close()} 仅限持有 OpenGL
 * 上下文的渲染线程调用。</li>
 * </ul>
 */
@ExperimentalFlareApi
public interface FlareDevice extends AutoCloseable {

    /**
     * 返回当前上下文纪元的只读能力快照，必要时在渲染线程执行一次懒探测。
     */
    GlCapabilitiesProfile capabilities();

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

    /**
     * 创建并注册一个离屏渲染目标；FBO 与可选模板缓冲推迟至首次进入通道时按上下文纪元懒创建。
     */
    RenderTarget createRenderTarget(RenderTargetDescriptor descriptor);

    /**
     * 从设备注销一个离屏渲染目标并释放其托管的 FBO 与模板缓冲资源。
     * 仅限持有 OpenGL 上下文的渲染线程调用。
     */
    void destroyRenderTarget(RenderTarget target);

    /**
     * 创建可供录制线程独占复用的命令编码器。
     */
    CommandEncoder createEncoder();

    /**
     * 返回当前上下文纪元编号，每次上下文重建后递增。
     */
    int contextEpoch();

    /**
     * 在渲染线程创建并上传未压缩 2D 纹理（{@code pixels} 为 {@code null} 时仅分配存储）。
     * 自动保护并恢复像素解包参数与既有纹理绑定。
     */
    default int uploadTexture2D(final Texture2DDescriptor descriptor, final ByteBuffer pixels) {
        throw new UnsupportedOperationException("当前 FlareDevice 未实现 uploadTexture2D");
    }

    /**
     * 在渲染线程创建并上传多级压缩 2D 纹理。
     */
    default int uploadCompressedTexture2D(final Texture2DDescriptor descriptor,
                                          final int glInternalFormat,
                                          final List<CompressedMipLevel> levels) {
        throw new UnsupportedOperationException("当前 FlareDevice 未实现 uploadCompressedTexture2D");
    }

    /**
     * 在渲染线程原地将既有 2D 纹理替换为压缩 mip 链。
     * 返回 {@code 0} 表示成功，{@code -1} 表示纹理已不存在，其余值表示 OpenGL 错误码。
     */
    default int replaceTexture2DCompressedInPlace(final int textureId,
                                                  final TextureFilter minFilter,
                                                  final TextureFilter magFilter,
                                                  final TextureWrap wrapS,
                                                  final TextureWrap wrapT,
                                                  final int glInternalFormat,
                                                  final List<CompressedMipLevel> levels) {
        throw new UnsupportedOperationException("当前 FlareDevice 未实现 replaceTexture2DCompressedInPlace");
    }

    /**
     * 在渲染线程销毁 2D 纹理。
     */
    default void deleteTexture2D(final int textureId) {
        throw new UnsupportedOperationException("当前 FlareDevice 未实现 deleteTexture2D");
    }

    /**
     * 在有效 OpenGL 上下文中释放全部已注册管线与设备托管资源。
     */
    @Override
    void close();

}

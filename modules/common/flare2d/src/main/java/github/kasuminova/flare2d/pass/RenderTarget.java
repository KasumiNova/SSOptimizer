package github.kasuminova.flare2d.pass;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.backend.GlBackend;

/**
 * 渲染通道的目标帧缓冲抽象，可表示默认屏幕后备缓冲或离屏多附件 FBO。
 *
 * <p>线程模型约束：尺寸与附件元数据可跨线程只读访问；
 * {@link #prepare(int)}、{@link #onContextRecreated()} 与 {@link #close()} 仅限渲染线程调用。
 */
@ExperimentalFlareApi
public interface RenderTarget extends AutoCloseable {

    /**
     * 返回是否指向 OpenGL 默认帧缓冲（FBO 0）。
     */
    boolean isDefaultBackbuffer();

    int width();

    int height();

    int colorAttachmentCount();

    /**
     * 返回指定下标颜色附件的底层纹理 ID（默认后备缓冲或尚未就绪的托管附件返回 {@code 0}）。
     */
    default int colorAttachmentTextureId(final int index) {
        return 0;
    }

    boolean hasStencilAttachment();

    /**
     * 返回底层帧缓冲 ID；默认后备缓冲或尚未就绪的离屏目标返回 {@code 0}。
     */
    int framebufferId();

    boolean isReady();

    int preparedContextEpoch();

    /**
     * 确保目标在指定上下文纪元下已完成 FBO 与可选模板缓冲创建并校验完整性。
     *
     * @return                       本次调用是否执行了底层 FBO 创建
     * @throws IllegalStateException FBO 完整性校验失败时自动回收临时资源并抛出异常
     */
    boolean prepare(int contextEpoch);

    /**
     * 返回离屏目标使用的颜色附件绘制列表快照；默认后备缓冲返回空数组。
     */
    int[] drawBufferAttachments();

    /**
     * 上下文重建后作废旧句柄，供下次进入通道时自动重建。
     */
    void onContextRecreated();

    /**
     * 在有效 OpenGL 上下文中释放托管的 FBO 与模板 Renderbuffer（不销毁外部传入的颜色纹理）。
     */
    @Override
    void close();

    /**
     * 创建指向默认帧缓冲（FBO 0）的轻量目标视图。
     */
    static RenderTarget defaultBackbuffer(final int width, final int height) {
        return new RenderTargetImpl.DefaultBackbufferTarget(width, height);
    }

    /**
     * 基于给定 {@link GlBackend} 与描述创建离屏渲染目标。
     */
    static RenderTarget createOffscreen(final GlBackend backend, final RenderTargetDescriptor descriptor) {
        return new RenderTargetImpl(backend, descriptor);
    }

}

package github.kasuminova.ssoptimizer.api.render;

import org.jspecify.annotations.Nullable;

import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * 提供给 SSOMod 的渲染线程原子提交通道与纹理生命周期查询接口。
 *
 * <p>绕过桥接层直接调用原生 OpenGL 的扩展渲染代码必须通过本接口调度到真实 GL 上下文线程执行，
 * 避免在游戏主线程直接触碰 OpenGL 上下文导致崩溃或与录制队列乱序。
 */
public interface RenderThreadExecutor {

    /**
     * 渲染线程分离已成为常驻能力，不再支持关闭。
     *
     * @return     渲染队列已安装时返回 {@code true}
     * @deprecated 渲染线程分离已常驻启用，本方法计划在后续版本移除。
     */
    @Deprecated(forRemoval = true)
    boolean isRenderThreadEnabled();

    /**
     * 向 GL 上下文线程异步提交一条原子渲染命令。
     *
     * <p>渲染线程分离开启时，会先刷新当前线程挂起的顶点流，再按队列顺序在渲染线程执行命令，
     * 同时使录制侧状态去重缓存失效，并在命令执行结束后通知渲染线程外部 GL 状态已变更。
     * 未开启分离时直接在当前线程同步执行。
     *
     * @param command 要执行的渲染命令，不能为空
     */
    void submit(Runnable command);

    /**
     * 在 GL 上下文线程同步执行任务并等待返回结果，适用于初始化与资源查询等低频操作。
     *
     * <p>渲染线程分离开启时，会先刷新当前线程挂起命令并在执行结束后通知渲染线程外部 GL 状态已变更，
     * 同时使录制侧状态去重缓存失效。
     *
     * @param  task 要执行的任务，不能为空
     * @param  <T>  返回值类型
     * @return      任务返回值
     */
    <T extends @Nullable Object> T invokeAndWait(Supplier<T> task);

    /**
     * 在 GL 上下文线程同步执行无返回值任务并等待完成，适用于销毁与显存资源释放等低频操作。
     *
     * <p>渲染线程分离开启时，会先刷新当前线程挂起命令并在执行结束后通知渲染线程外部 GL 状态已变更，
     * 同时使录制侧状态去重缓存失效。
     *
     * @param task 要执行的任务，不能为空
     */
    void runAndWait(Runnable task);

    /**
     * 注册纹理删除前监听器。
     *
     * <p>当本体即将调用 OpenGL {@code glDeleteTextures} 删除某个纹理时，会在真正删除之前于 GL 上下文线程回调已注册监听器，
     * 供 Bindless 句柄缓存等组件先释放常驻句柄并移除映射。单个监听器抛出异常时仅记录日志，不阻断后续监听器与纹理删除。
     *
     * @param  listener 接收即将删除的 OpenGL 纹理 ID 的回调，不能为空
     * @return          用于注销该监听器的幂等句柄
     */
    AutoCloseable registerTextureDeleteListener(IntConsumer listener);

    /**
     * 查询指定纹理 ID 当前是否处于待原地重新上传或压缩升级状态。
     *
     * <p>OpenGL {@code ARB_bindless_texture} 一旦为纹理创建句柄，该纹理状态将变为不可变，后续原地压缩上传会失败。
     * Bindless 渲染路径应避免为返回 {@code true} 的纹理创建常驻句柄。
     *
     * @param  textureId OpenGL 纹理对象 ID
     * @return           若该纹理计划在后续主循环中原地重新上传或压缩升级则返回 {@code true}
     */
    boolean isTexturePendingUpgrade(int textureId);

    /**
     * 按当前渲染模式安全删除一个 OpenGL 纹理对象，并在真正删除前触发纹理删除前监听。
     *
     * @param textureId OpenGL 纹理对象 ID，小于等于 0 时忽略
     */
    default void deleteTexture(int textureId) {
        throw new UnsupportedOperationException("RenderThreadExecutor 未实现 deleteTexture");
    }

    /**
     * 返回当前主窗口的像素缩放因子（HiDPI 下可能大于 1.0）。
     */
    default float displayPixelScaleFactor() {
        return 1.0f;
    }

}

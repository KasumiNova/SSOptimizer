package github.kasuminova.ssoptimizer.util.window;

import org.jspecify.annotations.Nullable;

/**
 * 宿主原生窗口系统向渲染模块与输入法模块提供的最小平台桥接接口。
 *
 * <p>实例由宿主在启动早期注册，供渲染线程与游戏主线程跨线程调用；
 * 实现必须保证窗口最小化查询、文本输入开关、候选框坐标更新与已提交文本轮询的线程安全性。</p>
 */
public interface WindowPlatformBridge {

    /**
     * 返回当前宿主窗口是否处于最小化状态。
     *
     * <p>允许在渲染线程或游戏主线程调用，窗口尚未创建时返回 {@code false}。</p>
     */
    boolean isWindowMinimized();

    /**
     * 开启或关闭宿主窗口的原生文本输入（IME）会话。
     *
     * <p>允许在游戏主线程调用；若底层平台要求在视频线程操作，实现须将其安全投递至视频线程执行。</p>
     */
    void setTextInputEnabled(boolean enabled);

    /**
     * 更新宿主输入法候选框对应的光标矩形区域（窗口左上角为原点的物理像素坐标）。
     *
     * <p>实现负责按当前窗口像素密度换算为平台逻辑坐标并在视频线程提交。</p>
     */
    void setTextInputArea(int pixelX, int pixelY, int pixelWidth, int pixelHeight, int cursorOffset);

    /**
     * 取出并移除一条已由输入法提交的文本，无待消费文本时返回 {@code null}。
     *
     * <p>仅限游戏主线程轮询消费。</p>
     */
    @Nullable
    String pollCommittedText();

    /**
     * 返回当前输入法预编辑串（无预编辑时返回空串）。
     */
    String currentPreeditText();

    /**
     * 返回输入法当前是否处于预编辑组合状态。
     */
    boolean isComposing();

    /**
     * 返回当前由宿主 SDL 事件驱动的输入法候选词状态快照；无候选词时返回 {@link ImeCandidateState#EMPTY}。
     */
    ImeCandidateState currentCandidateState();

    /**
     * 声明是否由外部输入法后端（例如 Linux Fcitx5 D-Bus）接管文本输入与候选框。
     *
     * <p>启用后，宿主不再对 SDL 窗口调用 {@code SDL_StartTextInput}，避免 Wayland {@code text-input-v3}
     * 抢占原始按键，并允许通过 {@link #setKeyEventFilter(WindowKeyEventFilter)} 同步拦截按键。</p>
     */
    void setExternalImeActive(boolean active);

    /**
     * 注册或清除外部输入法的按键拦截回调；传入 {@code null} 解除拦截。
     */
    void setKeyEventFilter(@Nullable WindowKeyEventFilter filter);

    /**
     * 轮询一次待消费的窗口焦点变化事件。
     *
     * <p>无新变化时返回 {@code null}，获得焦点返回 {@link Boolean#TRUE}，失去焦点返回 {@link Boolean#FALSE}。</p>
     */
    @Nullable
    Boolean pollWindowFocusChange();

    /**
     * 立即释放当前原生窗口与关联的图形上下文。
     *
     * <p>实现必须保证幂等；应在建窗所在的视频线程中调用，避免窗口在退出清理期间滞留无响应。</p>
     */
    void destroyWindow();

    /**
     * 返回当前窗口所在显示器（建窗前为主显示器）的实际刷新率（Hz），无法获取时返回 {@code 0.0}。
     *
     * <p>允许在游戏主线程或渲染线程调用。</p>
     */
    default double displayRefreshRateHz() {
        return 0.0;
    }

    /**
     * 返回当前窗口的垂直同步（SwapInterval）是否已启用。
     *
     * <p>允许在游戏主线程或渲染线程调用。</p>
     */
    default boolean isVSyncEnabled() {
        return false;
    }

    /**
     * 返回窗口呈递配置代次；当垂直同步开关、全屏切换、所在显示器或最小化恢复发生变化时递增。
     *
     * <p>帧步调器据此重新探测硬件垂直同步是否生效。允许在游戏主线程或渲染线程调用。</p>
     */
    default int displayPresentationEpoch() {
        return 0;
    }

    /**
     * 使用平台高精度内核定时器阻塞当前线程指定纳秒数。
     *
     * <p>允许在任意线程调用，不依赖图形上下文或视频线程归属。传入非正时长时应立即返回；
     * 单次平台阻塞不保证因 JVM {@link Thread#interrupt()} 提前唤醒，调用方应在调用前后检查中断状态。
     * 返回 {@code true} 表示当前桥接已执行平台休眠；返回 {@code false} 表示未提供平台实现，
     * 调用方应改用 JVM 休眠原语。</p>
     */
    default boolean sleepNanos(long nanos) {
        return false;
    }

    /**
     * 清零单次呈递周期内的缓冲交换与事件泵计时累加器。
     *
     * <p>仅在渲染/视频线程进入单帧呈递前调用。</p>
     */
    default void resetPresentTimingCounters() {
    }

    /**
     * 返回最近一次呈递周期内宿主 {@code swapBuffers} 累计耗时（纳秒）；未观测到调用或宿主未实现时返回 {@code -1L}。
     */
    default long lastSwapBuffersNanos() {
        return -1L;
    }

    /**
     * 返回最近一次呈递周期内宿主事件泵（{@code pump}）累计耗时（纳秒）；未观测到调用或宿主未实现时返回 {@code -1L}。
     */
    default long lastPumpEventsNanos() {
        return -1L;
    }

}

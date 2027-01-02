package github.kasuminova.flare2d.bridge.opengl.state;

/**
 * 窗口最小化与恢复阶段的呈递状态机。
 *
 * <p>在 Windows 渲染线程分离模式下，防止对已最小化（0x0 / iconic）窗口调用 {@code SwapBuffers}，
 * 并在窗口从最小化恢复后触发上下文表面重绑与若干帧串行同步，避免与 DWM / 驱动 SwapChain 重建竞态。</p>
 *
 * <p>线程模型：状态转移方法仅在渲染线程调用；{@link #shouldSyncCurrentFrame()} 与 {@link #isMinimizedObserved()}
 * 支持跨线程无锁读取；{@link #reset()} 可在安装/卸载或上下文重建时跨线程调用。</p>
 */
public final class DisplayPresentationGuard {

    public static final int DEFAULT_RESTORE_SYNC_FRAMES = 4;

    public enum PresentAction {
        /**
         * 窗口常态可见，正常异步呈递。
         */
        PRESENT_NORMAL,
        /**
         * 处于恢复同步期，呈递后执行 glFinish 并要求主线程等待本帧执行完成。
         */
        PRESENT_SYNC,
        /**
         * 窗口当前不可见或已最小化，跳过 SwapBuffers 以防损坏最小化表面。
         */
        SKIP_MINIMIZED,
        /**
         * 窗口刚从最小化恢复但本帧在重绑前录制，跳过该过渡帧并立即重绑上下文表面。
         */
        SKIP_AND_REBIND
    }

    private final int        restoreSyncFrames;
    private volatile boolean minimizedObserved;
    private volatile int     restoreSyncFramesRemaining;

    public DisplayPresentationGuard() {
        this(DEFAULT_RESTORE_SYNC_FRAMES);
    }

    public DisplayPresentationGuard(final int restoreSyncFrames) {
        if (restoreSyncFrames <= 0) {
            throw new IllegalArgumentException("restoreSyncFrames 必须大于 0，实际: " + restoreSyncFrames);
        }
        this.restoreSyncFrames = restoreSyncFrames;
    }

    /**
     * 在执行帧末呈递前根据当前窗口真实可呈递性决策动作，并推进状态机。
     */
    public PresentAction beforePresent(final boolean windowPresentable) {
        if (!windowPresentable) {
            minimizedObserved = true;
            restoreSyncFramesRemaining = 0;
            return PresentAction.SKIP_MINIMIZED;
        }
        if (minimizedObserved) {
            minimizedObserved = false;
            restoreSyncFramesRemaining = restoreSyncFrames;
            return PresentAction.SKIP_AND_REBIND;
        }
        final int remaining = restoreSyncFramesRemaining;
        if (remaining > 0) {
            restoreSyncFramesRemaining = remaining - 1;
            return PresentAction.PRESENT_SYNC;
        }
        return PresentAction.PRESENT_NORMAL;
    }

    /**
     * 在窗口消息泵执行完毕后观测最新窗口状态。
     *
     * @return 当窗口刚刚从最小化恢复为可呈递状态、需要立即执行上下文表面重绑时返回 {@code true}
     */
    public boolean onMessagesProcessed(final boolean windowPresentable) {
        if (!windowPresentable) {
            minimizedObserved = true;
            restoreSyncFramesRemaining = 0;
            return false;
        }
        if (minimizedObserved) {
            minimizedObserved = false;
            restoreSyncFramesRemaining = restoreSyncFrames;
            return true;
        }
        return false;
    }

    /**
     * 主录制线程查询当前是否处于恢复同步期，需等待本帧呈递完成后再录制下一帧。
     */
    public boolean shouldSyncCurrentFrame() {
        return restoreSyncFramesRemaining > 0;
    }

    public boolean isMinimizedObserved() {
        return minimizedObserved;
    }

    public int restoreSyncFramesRemaining() {
        return restoreSyncFramesRemaining;
    }

    public void reset() {
        minimizedObserved = false;
        restoreSyncFramesRemaining = 0;
    }

}

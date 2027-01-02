package github.kasuminova.ssoptimizer.common.loading.sound;

/**
 * 标记音频子系统已进入关闭阶段，阻止后台音乐轮询线程在 OpenAL 上下文销毁后继续重建音源。
 */
public final class SoundShutdownState {

    private static volatile boolean shuttingDown;

    private SoundShutdownState() {
    }

    public static void markShuttingDown() {
        shuttingDown = true;
    }

    public static boolean isShuttingDown() {
        return shuttingDown;
    }

}

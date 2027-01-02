package github.kasuminova.ssoptimizer.util.window;

/**
 * 供外部输入法前端（如 Linux Fcitx5 D-Bus 客户端）在视频线程事件泵中同步拦截按键的回调接口。
 */
@FunctionalInterface
public interface WindowKeyEventFilter {

    /**
     * 处理一次来自 SDL 窗口的原始键盘事件。
     *
     * @param  sdlScancode SDL3 物理扫描码
     * @param  sdlKeycode  SDL3 键码
     * @param  sdlMods     SDL3 修饰键掩码（无符号 16 位）
     * @param  pressed     {@code true} 表示按下，{@code false} 表示释放
     * @param  repeat      是否为系统连发按键
     * @param  timestampMs 事件时间戳（毫秒）
     * @return             {@code true} 表示事件已被外部输入法消费，宿主不应将其继续投递给游戏按键队列
     */
    boolean onKeyEvent(int sdlScancode, int sdlKeycode, int sdlMods,
                       boolean pressed, boolean repeat, long timestampMs);

}

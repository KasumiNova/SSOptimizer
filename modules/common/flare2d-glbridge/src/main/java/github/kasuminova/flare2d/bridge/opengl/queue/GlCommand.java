package github.kasuminova.flare2d.bridge.opengl.queue;

@FunctionalInterface
public interface GlCommand {

    /**
     * 仅在渲染线程执行一次，且只能读取构造时捕获的参数快照。
     */
    void execute();

    /**
     * 返回 true 表示本命令内部已隐含刷新管线（如 SwapBuffers 或 glFenceSync），可吸收紧邻其前的冗余 glFlush。
     */
    default boolean subsumesPrecedingFlush() {
        return false;
    }

}

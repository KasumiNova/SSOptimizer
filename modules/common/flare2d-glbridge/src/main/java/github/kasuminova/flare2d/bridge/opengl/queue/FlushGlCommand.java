package github.kasuminova.flare2d.bridge.opengl.queue;

import java.util.Objects;

/**
 * 标记显式 {@code glFlush} 命令，供渲染队列在紧邻 {@code SwapBuffers}、{@code glFenceSync}
 * 或重复 {@code glFlush} 时跳过冗余的驱动冲刷。
 */
public final class FlushGlCommand implements GlCommand {

    private final Runnable flushAction;

    public FlushGlCommand(final Runnable flushAction) {
        this.flushAction = Objects.requireNonNull(flushAction, "flushAction");
    }

    @Override
    public void execute() {
        flushAction.run();
    }

    @Override
    public boolean subsumesPrecedingFlush() {
        return true;
    }

}

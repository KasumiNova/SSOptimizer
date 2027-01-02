package github.kasuminova.flare2d.bridge.opengl.memory;

/**
 * 仅在持有 GL 上下文的线程调用。
 */
public interface RealSyncOps {

    Object fenceSync(int condition, int flags);

    void waitSync(Object sync, int flags, long timeout);

    int clientWaitSync(Object sync, int flags, long timeout);

    /**
     * 查询真实 GPU 同步对象的 {@code GL_SYNC_STATUS}（{@code GL_SIGNALED} 或 {@code GL_UNSIGNALED}）。
     */
    default int getSyncStatus(final Object sync) {
        final int waitResult = clientWaitSync(sync, 0, 0L);
        return waitResult == org.lwjgl.opengl.GL32.GL_ALREADY_SIGNALED
                || waitResult == org.lwjgl.opengl.GL32.GL_CONDITION_SATISFIED
                        ? org.lwjgl.opengl.GL32.GL_SIGNALED
                        : org.lwjgl.opengl.GL32.GL_UNSIGNALED;
    }

    void deleteSync(Object sync);

    /**
     * 在非相干持久映射写入后建立 CPU 写入对后续 GPU 命令的可见性。
     */
    void memoryBarrier(int barriers);

    /**
     * 将新建 fence 刷新到当前上下文命令流，供共享上下文服务端等待立即观测。
     */
    default void flush() {
    }

}

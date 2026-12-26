package github.kasuminova.flare2d.bridge.opengl.memory;

/** 仅在持有 GL 上下文的线程调用。 */
public interface RealSyncOps {
    public Object fenceSync(int condition, int flags);

    public void waitSync(Object sync, int flags, long timeout);

    public int clientWaitSync(Object sync, int flags, long timeout);

    public void deleteSync(Object sync);

    /** 在非相干持久映射写入后建立 CPU 写入对后续 GPU 命令的可见性。 */
    public void memoryBarrier(int barriers);

    /** 将新建 fence 刷新到当前上下文命令流，供共享上下文服务端等待立即观测。 */
    public default void flush() {
    }
}

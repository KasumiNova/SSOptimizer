package github.kasuminova.ssoptimizer.bridge.memory;

/** 仅在持有 GL 上下文的线程调用。 */
public interface RealSyncOps {
    public Object fenceSync(int condition, int flags);

    public void waitSync(Object sync, int flags, long timeout);

    public int clientWaitSync(Object sync, int flags, long timeout);

    public void deleteSync(Object sync);

    /** 在非相干持久映射写入后建立 CPU 写入对后续 GPU 命令的可见性。 */
    public void memoryBarrier(int barriers);
}

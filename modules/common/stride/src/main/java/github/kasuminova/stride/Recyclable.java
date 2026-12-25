package github.kasuminova.stride;

/**
 * 可池化复用任务标记接口。
 * 调度器仅在任务成功执行后回收，失败任务保留现场以供调用线程串行重跑。
 */
public interface Recyclable {
    void recycle();
}

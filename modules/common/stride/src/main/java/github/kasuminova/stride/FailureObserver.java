package github.kasuminova.stride;

/**
 * 调度器异常与回收观察回调，用于解耦具体日志框架。
 * {@link #onTaskFailure} 与 {@link #onRecycleFailure} 可能在多个工作线程上并发回调，实现类必须保证线程安全。
 */
public interface FailureObserver {

    FailureObserver NONE = new FailureObserver() {
    };

    default void onTaskFailure(final String schedulerName,
                               final boolean onWorker,
                               final int taskIndex,
                               final Throwable error) {
    }

    default void onRecycleFailure(final String schedulerName,
                                  final int taskIndex,
                                  final Throwable error) {
    }

    default void onRerunRecovered(final String schedulerName,
                                  final int recoveredCount,
                                  final Throwable firstError) {
    }

}

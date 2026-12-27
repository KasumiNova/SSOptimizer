package github.kasuminova.stride;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Enabled;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Stride 帧内并行调度器的 JFR 观测事件定义。 */
final class StrideJfrEvents {
    private StrideJfrEvents() {
    }

    @Name("stride.Batch")
    @Label("Stride Batch")
    @Category({"SSOptimizer", "Stride"})
    @Description("Parallel batch lifecycle from dispatch to join completion.")
    @StackTrace(false)
    @Enabled(false)
    static final class StrideBatchEvent extends Event {
        int schedulerId;
        long batchId;
        long parentBatchId;
        int taskCount;
        int workerCount;
        String outcome;
    }

    @Name("stride.Slice")
    @Label("Stride Work Slice")
    @Category({"SSOptimizer", "Stride"})
    @Description("Worker or caller thread work slice inside a Stride batch.")
    @StackTrace(false)
    @Enabled(false)
    static final class StrideSliceEvent extends Event {
        long batchId;
        String kind;
        int workCount;
        String result;
    }

    @Name("stride.Wait")
    @Label("Stride Wait")
    @Category({"SSOptimizer", "Stride"})
    @Description("Spin or park wait phase on caller or worker thread.")
    @StackTrace(false)
    @Enabled(false)
    static final class StrideWaitEvent extends Event {
        long batchId;
        String kind;
        int workCount;
        String result;
    }
}

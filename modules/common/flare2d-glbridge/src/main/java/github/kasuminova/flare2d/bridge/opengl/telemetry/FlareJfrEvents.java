package github.kasuminova.flare2d.bridge.opengl.telemetry;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Enabled;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Flare2D 渲染队列与桥接层的 JFR 观测事件定义。 */
public final class FlareJfrEvents {
    private FlareJfrEvents() {
    }

    @Name("flare2d.Submission")
    @Label("Flare2D Submission")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Render queue submission enqueue, rejection, or completion marker.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlareSubmissionEvent extends Event {
        public int queueId;
        public long submissionId;
        public long frameId;
        public String kind;
        public boolean tracked;
        public int depth;
        public String status;
    }

    @Name("flare2d.Replay")
    @Label("Flare2D Replay")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Single execution slice of a queued submission on the render thread.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlareReplayEvent extends Event {
        public int queueId;
        public long submissionId;
        public int sliceIndex;
        public String outcome;
    }

    @Name("flare2d.Present")
    @Label("Flare2D Present")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Host Display.update presentation call, skip, or surface rebind on the render thread.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlarePresentEvent extends Event {
        public long submissionId;
        public String action;
        public String outcome;
    }

    @Name("flare2d.Wait")
    @Label("Flare2D Wait")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Blocking wait on backpressure, sync GL readback, GPU fence, or window restore.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlareWaitEvent extends Event {
        public String reason;
        public long frameId;
        public String targetKind;
        public long targetId;
        public String result;
    }

    @Name("flare2d.Stats")
    @Label("Flare2D Submission Stats")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Per-submission replay counters settled once when the submission finishes.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlareStatsEvent extends Event {
        public long submissionId;
        public int draws;
        public int batches;
        public String breaksByReason;
        public long uploadedBytes;
        public int wraps;
        public int fencesCreated;
        public long fenceWaitNs;
        public int stateChanges;
        public int blockingCalls;
        public String topBlockingSite;
        public String topBlockingPname;
    }
}

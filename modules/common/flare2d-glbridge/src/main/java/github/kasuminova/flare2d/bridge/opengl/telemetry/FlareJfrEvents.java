package github.kasuminova.flare2d.bridge.opengl.telemetry;

import jdk.jfr.Category;
import jdk.jfr.Description;
import jdk.jfr.Enabled;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.Timespan;

/**
 * Flare2D 渲染队列与桥接层的 JFR 观测事件定义。
 */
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

        public int     queueId;
        public long    submissionId;
        public long    frameId;
        public String  kind   = "";
        public boolean tracked;
        public int     depth;
        public String  status = "";

    }

    @Name("flare2d.Replay")
    @Label("Flare2D Replay")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Single execution slice of a queued submission on the render thread.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlareReplayEvent extends Event {

        public int    queueId;
        public long   submissionId;
        public int    sliceIndex;
        public String outcome = "";
        @Timespan(Timespan.NANOSECONDS)
        public long   queueDelayNs;
        @Timespan(Timespan.NANOSECONDS)
        public long   lockWaitNs;
        @Timespan(Timespan.NANOSECONDS)
        public long   tailOverheadNs;

    }

    @Name("flare2d.Present")
    @Label("Flare2D Present")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Host Display.update presentation call, skip, or surface rebind on the render thread.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlarePresentEvent extends Event {

        public long   submissionId;
        public String action  = "";
        public String outcome = "";
        @Timespan(Timespan.NANOSECONDS)
        public long   swapBuffersNs;
        @Timespan(Timespan.NANOSECONDS)
        public long   pumpEventsNs;

    }

    @Name("flare2d.Wait")
    @Label("Flare2D Wait")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Blocking wait on backpressure, sync GL readback, GPU fence, or window restore.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlareWaitEvent extends Event {

        public String reason     = "";
        public long   frameId;
        public String targetKind = "";
        public long   targetId;
        public String result     = "";

    }

    @Name("flare2d.Stats")
    @Label("Flare2D Submission Stats")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Per-submission replay counters settled once when the submission finishes.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlareStatsEvent extends Event {

        public long   submissionId;
        public int    draws;
        public int    batches;
        public String breaksByReason   = "";
        public long   uploadedBytes;
        public int    wraps;
        public int    fencesCreated;
        public long   fenceWaitNs;
        public int    stateChanges;
        public int    blockingCalls;
        public String topBlockingSite  = "";
        public String topBlockingPname = "";

    }

    @Name("flare2d.GpuTiming")
    @Label("Flare2D GPU Timing")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Per-submission non-blocking GPU timestamp duration and stage breakdown.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlareGpuTimingEvent extends Event {

        public long    submissionId;
        public long    frameId;
        public long    cpuTotalNs;
        public long    cpuModernNs;
        public long    cpuBatchNs;
        public long    cpuOtherGlNs;
        public long    gpuTotalNs;
        public boolean stageSampled;
        public long    gpuModernNs;
        public long    gpuBatchNs;
        public long    gpuOtherGlNs;

    }

    @Name("flare2d.Diagnostics")
    @Label("Flare2D Batch & GPU Diagnostics")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Periodic top break transitions, per-pipeline workload, and GPU timing summary.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlareDiagnosticsEvent extends Event {

        public int    submissions;
        public String gpuSummary        = "";
        public String topPipelineBreaks = "";
        public String topStateBreaks    = "";
        public String topTextureBreaks  = "";
        public String topLegacyBreaks   = "";
        public String topPipelineWork   = "";

    }

    @Name("flare2d.SharedContext")
    @Label("Flare2D Shared GL Context Lifecycle")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("SharedDrawable creation, bind, release, and destruction on auxiliary threads.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlareSharedContextEvent extends Event {

        public String  action     = "";
        public String  threadName = "";
        public long    javaThreadId;
        public boolean sharedLockActive;
        public String  outcome    = "";

    }

    @Name("flare2d.AuxGlSync")
    @Label("Flare2D Aux Native GL Sync Slow Call")
    @Category({"SSOptimizer", "Flare2D"})
    @Description("Slow GL synchronization or shared-context lock wait on an auxiliary native GL thread.")
    @StackTrace(false)
    @Enabled(false)
    public static final class FlareAuxGlSyncEvent extends Event {

        public String operation  = "";
        public String threadName = "";
        public long   javaThreadId;
        @Timespan(Timespan.NANOSECONDS)
        public long   durationNs;
        @Timespan(Timespan.NANOSECONDS)
        public long   lockWaitNs;
        public String outcome    = "";

    }

}

package github.kasuminova.ssoptimizer.common.profiler;

import jdk.jfr.Category;
import jdk.jfr.DataAmount;
import jdk.jfr.Description;
import jdk.jfr.Enabled;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.Period;
import jdk.jfr.StackTrace;

/**
 * SSOptimizer 游戏端与通用运行时 JFR 事件词典 v1。
 */
public final class SsoJfrEvents {

    private SsoJfrEvents() {
    }

    @Name("sso.Session")
    @Label("SSOptimizer Session Metadata")
    @Category({"SSOptimizer", "Metadata"})
    @Description("Recording session metadata emitted at start and on every chunk boundary.")
    @Period("beginChunk")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoSessionEvent extends Event {

        public long   sessionId;
        public int    schemaVersion;
        public String build         = "";
        public String gameBuild     = "";
        public String namespace     = "";
        public String preset        = "";
        public String profileEvent  = "";
        public int    intervalMs;
        public String enabledGroups = "";
        public String thresholds    = "";

    }

    @Name("sso.Environment")
    @Label("SSOptimizer Environment Snapshot")
    @Category({"SSOptimizer", "Metadata"})
    @Description("Sanitized hardware, display, Flare2D tier, config digest, and mod list summary.")
    @Period("beginChunk")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoEnvironmentEvent extends Event {

        public long   sessionId;
        public String osName      = "";
        public String osArch      = "";
        public int    cpuCores;
        public String javaVersion = "";
        @Label("JVM switches and numeric tuning options")
        public String jvmOptions  = "";

        public String  glVendor      = "";
        public String  glRenderer    = "";
        public String  glVersion     = "";
        public String  flareTier     = "";
        public String  driverProfile = "";
        public boolean sharedContextLockActive;

        public String processAffinityMask = "";
        public int    affinityCores;

        public String processPriority = "";
        public String ecoQos          = "";

        public String mainThreadPriority   = "";
        public String renderThreadPriority = "";

        public int     widthPx;
        public int     heightPx;
        public float   uiScale;
        public boolean vsync;
        public int     maxFps;

        public String ssoFlagsDigest = "";
        public int    modCount;
        public String modListSha256  = "";
        public String modsSummary    = "";

    }

    @Name("sso.ModCodeSource")
    @Label("SSOptimizer Mod Code Source")
    @Category({"SSOptimizer", "Metadata"})
    @Description("Sanitized mod id, JAR basename, and package prefixes for mod attribution.")
    @Period("beginChunk")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoModCodeSourceEvent extends Event {

        public long   sessionId;
        public String modId           = "";
        public String modName         = "";
        public String modVersion      = "";
        public String jarName         = "";
        public String packagePrefixes = "";

    }

    @Name("sso.ModClass")
    @Label("SSOptimizer Mod Class")
    @Category({"SSOptimizer", "Metadata"})
    @Description("Archive owner of a runtime JVM class. Empty owner revokes an earlier attribution.")
    @Period("endChunk")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoModClassEvent extends Event {

        public long   sessionId;
        public String modId     = "";
        public String modName   = "";
        public String className = "";

    }

    @Name("sso.Phase")
    @Label("SSOptimizer Game Phase")
    @Category({"SSOptimizer", "Lifecycle"})
    @Description("Game phase boundary or span (startup, title, campaign, combat, save, load).")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoPhaseEvent extends Event {

        public long   phaseId;
        public long   parentPhaseId;
        public String kind     = "";
        public String boundary = "";

    }

    @Name("sso.LoadStage")
    @Label("SSOptimizer Load Stage")
    @Category({"SSOptimizer", "Lifecycle"})
    @Description("Sub-stage span during startup resource, spec, texture, audio, or script loading.")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoLoadStageEvent extends Event {

        public long   phaseId;
        public String stageKind = "";
        public int    itemCount;
        public String detailTag = "";

    }

    @Name("sso.SaveStage")
    @Label("SSOptimizer Save/Load Stage")
    @Category({"SSOptimizer", "Lifecycle"})
    @Description("Sub-stage span during campaign save or load serialization and IO.")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoSaveStageEvent extends Event {

        public long   phaseId;
        public String stageKind = "";
        public int    itemCount;
        public String detailTag = "";

    }

    @Name("sso.Frame")
    @Label("SSOptimizer Game Frame")
    @Category({"SSOptimizer", "Frame"})
    @Description("Single main-loop logic frame with authoritative combat simulation delta.")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoFrameEvent extends Event {

        public long    frameId;
        public long    phaseId;
        public long    simDeltaNs;
        public boolean paused;
        public float   timeScale;
        public String  status = "";

    }

    @Name("sso.Work")
    @Label("SSOptimizer Frame Work Span")
    @Category({"SSOptimizer", "Frame"})
    @Description("Coarse-grained frame work span such as render, advance, AI, collision, or frame limit sleep.")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoWorkEvent extends Event {

        public long   frameId;
        public String kind = "";
        public long   batchId;

    }

    @Name("sso.SceneStats")
    @Label("SSOptimizer Scene Workload Stats")
    @Category({"SSOptimizer", "Frame"})
    @Description("Low-overhead scene entity count snapshot for workload normalization.")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoSceneStatsEvent extends Event {

        public long frameId;
        public int  ships;
        public int  fighters;
        public int  projectiles;
        public int  missiles;
        public int  particles;

    }

    @Name("sso.MemoryPool")
    @Label("JVM Memory Pool")
    @Category({"SSOptimizer", "Memory"})
    @Description("An empty pool name denotes the JVM non-heap total. Unknown sizes are -1.")
    @Period("1 s")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoMemoryPoolEvent extends Event {

        public String  poolName = "";
        public boolean heap;
        @DataAmount
        public long    used;
        @DataAmount
        public long    committed;
        @DataAmount
        public long    max;
        @DataAmount
        public long    afterGcUsed;

    }

    @Name("sso.MemoryStats")
    @Label("SSOptimizer Memory Stats")
    @Category({"SSOptimizer", "Memory"})
    @Description("Low-frequency direct buffer, Flare2D ring buffer, and texture residency snapshot.")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoMemoryStatsEvent extends Event {

        public long frameId;
        public long directUsedBytes;
        public long directCount;
        public long ringAllocatedBytes;
        public long ringPeakBytes;
        public long texResidentBytes;

    }

    @Name("sso.Link")
    @Label("SSOptimizer Telemetry Link")
    @Category({"SSOptimizer", "Correlation"})
    @Description("Explicit correlation edge linking a frame or work owner to a target batch or submission.")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoLinkEvent extends Event {

        public long   frameId;
        public String targetKind = "";
        public long   ownerId;
        public long   targetId;
        public String role       = "";

    }

    @Name("sso.WaitTotal")
    @Label("SSOptimizer Exclusive Wait Total")
    @Category({"SSOptimizer", "Wait"})
    @Description("Per-frame or per-owner exclusive wait total grouped by thread and reason.")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoWaitTotalEvent extends Event {

        public String ownerKind = "";
        public long   ownerId;
        public long   threadKey;
        public String reason    = "";
        public long   exclusiveNs;
        public int    count;

    }

    @Name("sso.EntityRenderStats")
    @Label("SSOptimizer Entity Render Parallel Stats")
    @Category({"SSOptimizer", "Render"})
    @Description("Per-frame modern parallel entity dispatch, serial overlap, strong barrier, and fallback reason counts.")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoEntityRenderStatsEvent extends Event {

        public long   frameId;
        public int    intervals;
        public int    parallelSlots;
        public int    parallelItems;
        public int    safeSerialSlots;
        public int    strongBarriers;
        public int    encodeFallbacks;
        public int    shipParallel;
        public int    shipFallback;
        public String topFallbackReasons = "";
        public String topBarrierTypes    = "";

    }

    @Name("sso.ThreadPool")
    @Label("SSOptimizer Thread Pool Membership")
    @Category({"SSOptimizer", "Metadata"})
    @Description("Explicit pool attribution emitted for SSOptimizer-managed worker threads.")
    @Period("beginChunk")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoThreadPoolEvent extends Event {

        public long   sessionId;
        public long   javaThreadId;
        public String threadName = "";
        public String poolName   = "";
        public String role       = "";

    }

    @Name("sso.TexturePrepStats")
    @Label("SSOptimizer Texture Preparation Stats")
    @Category({"SSOptimizer", "Loading"})
    @Description("Startup texture preload budget, ready-pixel retention, budget drops, and main-thread consumption breakdown.")
    @StackTrace(false)
    @Enabled(false)
    public static final class SsoTexturePrepStatsEvent extends Event {

        public long   phaseId;
        public String trigger = "";

        @DataAmount
        public long budgetBytes;
        @DataAmount
        public long peakReadyBytes;
        @DataAmount
        public long currentReadyBytes;

        public int  preparedDeferred;
        public int  preparedReady;
        @DataAmount
        public long preparedReadyBytes;

        public int  droppedBeforeDecode;
        @DataAmount
        public long droppedBeforeDecodeBytes;
        public int  droppedAfterDecode;
        @DataAmount
        public long droppedAfterDecodeBytes;

        public int  consumedReadyHit;
        @DataAmount
        public long consumedReadyBytes;
        public int  consumedDeferred;
        public int  consumedReDecodeEager;
        public int  consumedReDecodeCompressed;
        public int  foregroundClaimed;
        public int  unconsumedCleared;
        @DataAmount
        public long unconsumedClearedBytes;

        public String topDroppedPrefixes    = "";
        public String topReDecodedPrefixes  = "";
        public String topUnconsumedPrefixes = "";

    }

}

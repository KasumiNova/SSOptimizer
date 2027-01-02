package github.kasuminova.sectorbench.metrics;

import github.kasuminova.sectorbench.config.BenchmarkConfig;
import github.kasuminova.sectorbench.config.BenchmarkMode;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

public final class BenchmarkReport {

    public static final int SCHEMA_VERSION = 1;

    public enum VramMetricKind {
        USED,
        FREE,
        UNAVAILABLE
    }

    public enum GcBeanKind {

        PAUSE,
        CYCLE;

        public static GcBeanKind classify(@Nullable String beanName) {
            if (beanName == null) {
                return PAUSE;
            }
            String lower = beanName.toLowerCase(Locale.ROOT);
            return (lower.contains("cycles") || lower.contains("concurrent gc")) ? CYCLE : PAUSE;
        }

    }

    public record ModEntry(String id, String name, String version, boolean utility) {
    }

    public record GcBeanDelta(String name, GcBeanKind kind, long countDelta, long timeMsDelta) {
    }

    public record VramReading(
            String provider,
            VramMetricKind metricKind,
            long totalMb,
            long startValueMb,
            long endValueMb
    ) {

        public static VramReading unavailable() {
            return new VramReading("N/A", VramMetricKind.UNAVAILABLE, -1L, -1L, -1L);
        }

        public boolean isAvailable() {
            return metricKind != VramMetricKind.UNAVAILABLE;
        }

    }

    public record EnvironmentSnapshot(
            String gameVersion,
            String osName,
            String osArch,
            int logicalProcessors,
            String javaVersion,
            String javaVendor,
            String vmName,
            List<String> jvmFlags,
            List<String> gcNames,
            long heapMaxMb,
            int screenWidthPx,
            int screenHeightPx,
            float screenWidthUi,
            float screenHeightUi,
            float uiScale,
            int configuredBattleSize,
            boolean vsyncSetting,
            int configuredMaxFps,
            boolean graphicsLibEnabled,
            String glVendor,
            String glRenderer,
            String glVersion,
            VramReading vram,
            int enabledModCount,
            String modListSha256,
            List<ModEntry> enabledMods
    ) {

        public static EnvironmentBuilder builder() {
            return new EnvironmentBuilder();
        }

    }

    public static final class EnvironmentBuilder {

        private String gameVersion = "";
        private String osName      = "";
        private String osArch      = "";
        private int    logicalProcessors;

        private String       javaVersion = "";
        private String       javaVendor  = "";
        private String       vmName      = "";
        private List<String> jvmFlags    = List.of();
        private List<String> gcNames     = List.of();
        private long         heapMaxMb;

        private int     screenWidthPx;
        private int     screenHeightPx;
        private float   screenWidthUi;
        private float   screenHeightUi;
        private float   uiScale = 1.0f;
        private int     configuredBattleSize;
        private boolean vsyncSetting;
        private int     configuredMaxFps;
        private boolean graphicsLibEnabled;

        private String      glVendor   = "Unknown";
        private String      glRenderer = "Unknown";
        private String      glVersion  = "Unknown";
        private VramReading vram       = VramReading.unavailable();

        private int    enabledModCount;
        private String modListSha256 = "";

        private List<ModEntry> enabledMods = List.of();

        private EnvironmentBuilder() {
        }

        public EnvironmentBuilder gameVersion(String v) {
            this.gameVersion = v;
            return this;
        }

        public EnvironmentBuilder osName(String v) {
            this.osName = v;
            return this;
        }

        public EnvironmentBuilder osArch(String v) {
            this.osArch = v;
            return this;
        }

        public EnvironmentBuilder logicalProcessors(int v) {
            this.logicalProcessors = v;
            return this;
        }

        public EnvironmentBuilder javaVersion(String v) {
            this.javaVersion = v;
            return this;
        }

        public EnvironmentBuilder javaVendor(String v) {
            this.javaVendor = v;
            return this;
        }

        public EnvironmentBuilder vmName(String v) {
            this.vmName = v;
            return this;
        }

        public EnvironmentBuilder jvmFlags(List<String> v) {
            this.jvmFlags = List.copyOf(v);
            return this;
        }

        public EnvironmentBuilder gcNames(List<String> v) {
            this.gcNames = List.copyOf(v);
            return this;
        }

        public EnvironmentBuilder heapMaxMb(long v) {
            this.heapMaxMb = v;
            return this;
        }

        public EnvironmentBuilder screenPixels(int w, int h) {
            this.screenWidthPx = w;
            this.screenHeightPx = h;
            return this;
        }

        public EnvironmentBuilder screenUi(float w, float h, float scale) {
            this.screenWidthUi = w;
            this.screenHeightUi = h;
            this.uiScale = scale;
            return this;
        }

        public EnvironmentBuilder configuredBattleSize(int v) {
            this.configuredBattleSize = v;
            return this;
        }

        public EnvironmentBuilder vsyncSetting(boolean v) {
            this.vsyncSetting = v;
            return this;
        }

        public EnvironmentBuilder configuredMaxFps(int v) {
            this.configuredMaxFps = v;
            return this;
        }

        public EnvironmentBuilder graphicsLibEnabled(boolean v) {
            this.graphicsLibEnabled = v;
            return this;
        }

        public EnvironmentBuilder glInfo(String vendor, String renderer, String version) {
            this.glVendor = vendor;
            this.glRenderer = renderer;
            this.glVersion = version;
            return this;
        }

        public EnvironmentBuilder vram(@Nullable VramReading v) {
            this.vram = v != null ? v : VramReading.unavailable();
            return this;
        }

        public EnvironmentBuilder mods(String sha256, List<ModEntry> mods) {
            this.modListSha256 = sha256;
            this.enabledMods = List.copyOf(mods);
            this.enabledModCount = this.enabledMods.size();
            return this;
        }

        public EnvironmentSnapshot build() {
            return new EnvironmentSnapshot(
                    gameVersion, osName, osArch, logicalProcessors, javaVersion, javaVendor, vmName,
                    jvmFlags, gcNames, heapMaxMb, screenWidthPx, screenHeightPx, screenWidthUi, screenHeightUi,
                    uiScale, configuredBattleSize, vsyncSetting, configuredMaxFps, graphicsLibEnabled,
                    glVendor, glRenderer, glVersion, vram, enabledModCount, modListSha256, enabledMods);
        }

    }

    public record ValidityFlags(
            boolean vsyncEnabled,
            boolean fpsCapDetected,
            boolean pausedDuringSample,
            boolean cameraModified,
            boolean timeAccelUsed,
            boolean abortedEarly
    ) {

        public boolean hasWarnings() {
            return vsyncEnabled || fpsCapDetected || pausedDuringSample
                    || cameraModified || timeAccelUsed || abortedEarly;
        }

    }

    public record ResourceSummary(
            long gcCountDelta,
            long gcTimeMsDelta,
            long maxSecondGcTimeMs,
            double avgHeapUsedMb,
            double peakHeapUsedMb,
            double peakNonHeapMb,
            double mainThreadCpuRatioPct,
            long gcCycleCountDelta,
            long gcCycleTimeMsDelta,
            List<GcBeanDelta> gcBeans
    ) {

        public ResourceSummary {
            gcBeans = gcBeans == null ? List.of() : List.copyOf(gcBeans);
        }

    }

    public record EntitySummary(
            double avgActiveDp,
            int peakActiveDp,
            double avgShipsAlive,
            int peakShipsAlive,
            double avgFighters,
            int peakFighters,
            double avgProjectiles,
            int peakProjectiles,
            double avgMissiles,
            int peakMissiles,
            double avgBeams,
            int peakBeams,
            double avgWrecks,
            int peakWrecks
    ) {
    }

    public record StageSummary(
            int stageIndex,
            String label,
            int targetDp,
            FrameSampleRecorder.FrameStats frameStats,
            EntitySummary entities,
            long gcTimeMs,
            double peakHeapUsedMb
    ) {
    }

    public record SecondSample(
            int elapsedSec,
            String phase,
            int stageIndex,
            String stageLabel,
            int targetDp,
            int activeDp,
            double fps,
            double p99FrameMs,
            double simSpeedPct,
            double heapUsedMb,
            long gcDeltaMs,
            int shipsAlive,
            int fighters,
            int wrecks,
            int projectiles,
            int missiles,
            int beams
    ) {
    }

    private final String timestampIso;
    private final String reportId;
    private final int    rosterPoolSize;
    private final double totalWallSeconds;

    private final BenchmarkMode       mode;
    private final BenchmarkConfig     config;
    private final EnvironmentSnapshot environment;
    private final ValidityFlags       validity;

    private final FrameSampleRecorder.FrameStats overallFrames;

    private final ResourceSummary    resources;
    private final EntitySummary      overallEntities;
    private final List<StageSummary> stages;
    private final List<SecondSample> timeline;

    private BenchmarkReport(Builder builder) {
        this.timestampIso = Objects.requireNonNull(builder.timestampIso, "timestampIso");
        this.reportId = Objects.requireNonNull(builder.reportId, "reportId");
        this.mode = Objects.requireNonNull(builder.mode, "mode");
        this.config = Objects.requireNonNull(builder.config, "config");
        this.rosterPoolSize = builder.rosterPoolSize;
        this.totalWallSeconds = builder.totalWallSeconds;
        this.environment = Objects.requireNonNull(builder.environment, "environment");
        this.validity = Objects.requireNonNull(builder.validity, "validity");
        this.overallFrames = Objects.requireNonNull(builder.overallFrames, "overallFrames");
        this.resources = Objects.requireNonNull(builder.resources, "resources");
        this.overallEntities = Objects.requireNonNull(builder.overallEntities, "overallEntities");
        this.stages = List.copyOf(builder.stages);
        this.timeline = List.copyOf(builder.timeline);
    }

    public static Builder builder() {
        return new Builder();
    }

    public String timestampIso() {
        return timestampIso;
    }

    public String reportId() {
        return reportId;
    }

    public BenchmarkMode mode() {
        return mode;
    }

    public BenchmarkConfig config() {
        return config;
    }

    public int rosterPoolSize() {
        return rosterPoolSize;
    }

    public double totalWallSeconds() {
        return totalWallSeconds;
    }

    public EnvironmentSnapshot environment() {
        return environment;
    }

    public ValidityFlags validity() {
        return validity;
    }

    public FrameSampleRecorder.FrameStats overallFrames() {
        return overallFrames;
    }

    public ResourceSummary resources() {
        return resources;
    }

    public EntitySummary overallEntities() {
        return overallEntities;
    }

    public List<StageSummary> stages() {
        return stages;
    }

    public List<SecondSample> timeline() {
        return timeline;
    }

    public static final class Builder {

        private @Nullable String timestampIso;
        private @Nullable String reportId;

        private int    rosterPoolSize;
        private double totalWallSeconds;

        private @Nullable BenchmarkMode       mode;
        private @Nullable BenchmarkConfig     config;
        private @Nullable EnvironmentSnapshot environment;
        private @Nullable ValidityFlags       validity;

        private FrameSampleRecorder.@Nullable FrameStats overallFrames;

        private @Nullable ResourceSummary resources;
        private @Nullable EntitySummary   overallEntities;

        private List<StageSummary> stages   = List.of();
        private List<SecondSample> timeline = List.of();

        private Builder() {
        }

        public Builder timestampIso(String v) {
            this.timestampIso = v;
            return this;
        }

        public Builder reportId(String v) {
            this.reportId = v;
            return this;
        }

        public Builder mode(BenchmarkMode v) {
            this.mode = v;
            return this;
        }

        public Builder config(BenchmarkConfig v) {
            this.config = v;
            return this;
        }

        public Builder rosterPoolSize(int v) {
            this.rosterPoolSize = v;
            return this;
        }

        public Builder totalWallSeconds(double v) {
            this.totalWallSeconds = v;
            return this;
        }

        public Builder environment(EnvironmentSnapshot v) {
            this.environment = v;
            return this;
        }

        public Builder validity(ValidityFlags v) {
            this.validity = v;
            return this;
        }

        public Builder overallFrames(FrameSampleRecorder.FrameStats v) {
            this.overallFrames = v;
            return this;
        }

        public Builder resources(ResourceSummary v) {
            this.resources = v;
            return this;
        }

        public Builder overallEntities(EntitySummary v) {
            this.overallEntities = v;
            return this;
        }

        public Builder stages(List<StageSummary> v) {
            this.stages = List.copyOf(v);
            return this;
        }

        public Builder timeline(List<SecondSample> v) {
            this.timeline = List.copyOf(v);
            return this;
        }

        public BenchmarkReport build() {
            return new BenchmarkReport(this);
        }

    }

}

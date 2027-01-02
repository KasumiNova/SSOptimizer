package github.kasuminova.ssoptimizer.common.profiler;

import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Recording;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 管理游戏内自动与手动录制。启停和导出状态由 stateLock 保护，后台压缩与退出等待均在锁外执行。
 */
public final class ProfilerRecorder {

    private static final Logger LOGGER = Logger.getLogger(ProfilerRecorder.class);

    private static final DateTimeFormatter FILE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private static final long MAX_RECORDING_SIZE_BYTES      = 256L * 1024L * 1024L;
    private static final long STRIDE_BATCH_THRESHOLD_MICROS = 250L;

    private final Object stateLock = new Object();

    private final Clock          clock;
    private final LongSupplier   nanoTimeSource;
    private final Supplier<Path> outputDirSupplier;

    private final Supplier<ProfilerSettings> settingsSupplier;

    private final Set<Path>       allocatedFiles = new HashSet<>();
    private final ExecutorService archives       = Executors.newSingleThreadExecutor(Thread.ofPlatform()
            .name("SSOptimizer-Profiler-Archive").daemon().priority(Thread.MIN_PRIORITY).factory());

    private GameFlowPhase currentPhase = GameFlowPhase.STARTUP;

    private int     saveLoadDepth;
    private boolean startupCycleActive;

    private volatile boolean awaitingTitleScreenReady;

    private SsoJfrEvents.@Nullable SsoLoadStageEvent titleScreenInitStage;

    private @Nullable Recording     activeRecording;
    private @Nullable ActiveSession activeSession;
    private @Nullable LastExport    lastExport;

    private AsyncProfilerLoader.@Nullable Capture activeCapture;

    public ProfilerRecorder(final Clock clock,
                            final LongSupplier nanoTimeSource,
                            final Supplier<Path> outputDirSupplier,
                            final Supplier<ProfilerSettings> settingsSupplier) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.nanoTimeSource = Objects.requireNonNull(nanoTimeSource, "nanoTimeSource");
        this.outputDirSupplier = Objects.requireNonNull(outputDirSupplier, "outputDirSupplier");
        this.settingsSupplier = Objects.requireNonNull(settingsSupplier, "settingsSupplier");
    }

    public enum SessionOrigin {

        AUTO_STARTUP("自动启动"),
        AUTO_GAMEPLAY("自动对局"),
        AUTO_SAVE_LOAD("自动存读档"),
        MANUAL("手动");

        private final String displayName;

        SessionOrigin(final String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        public boolean isAuto() {
            return this != MANUAL;
        }

    }

    public record ActiveSession(
            SessionOrigin origin,
            GameFlowPhase phase,
            ProfilerSettings settings,
            long startNanoTime,
            Path outputFile
    ) {

        public Path exportTarget() {
            final var compression = settings.compression();
            return compression == ProfilerSettings.Compression.NONE
                    ? outputFile
                    : JfrArchive.destination(outputFile, compression == ProfilerSettings.Compression.SHUFFLE);
        }

    }

    public record LastExport(
            @Nullable Path exportedFile,
            @Nullable Path pendingArchive,
            @Nullable Instant exportedAt,
            long durationMillis,
            @Nullable String errorMessage
    ) {

        public boolean isSuccess() {
            return errorMessage == null && exportedFile != null;
        }

    }

    /**
     * 异步压缩排队成功时 exportedFile 为空。最终文件以 Snapshot.lastExport 为准。
     */
    public record ActionResult(boolean success, String message, @Nullable Path exportedFile) {

        public static ActionResult ok(final String message, final @Nullable Path exportedFile) {
            return new ActionResult(true, message, exportedFile);
        }

        public static ActionResult failed(final String message) {
            return new ActionResult(false, message, null);
        }

    }

    public record Snapshot(
            boolean available,
            @Nullable String backendName,
            @Nullable String unavailableReason,
            GameFlowPhase currentPhase,
            @Nullable ActiveSession activeSession,
            long activeElapsedMillis,
            @Nullable LastExport lastExport,
            Path outputDirectory
    ) {

        public boolean isRecording() {
            return activeSession != null;
        }

    }

    private record Availability(boolean available, String detail) {
    }

    public void onAppDriverBegin() {
        synchronized (stateLock) {
            closeTitleScreenInitStageLocked(0);
            startupCycleActive = true;
            currentPhase = GameFlowPhase.STARTUP;
            GameFrameTelemetry.onEnterRootPhase(GameFlowPhase.STARTUP);
            final ProfilerSettings settings = settingsSupplier.get();
            if (settings.autoStartup() && activeSession == null) {
                startSessionLocked(SessionOrigin.AUTO_STARTUP, GameFlowPhase.STARTUP, settings);
            }
        }
    }

    public boolean isAwaitingTitleScreenReady() {
        return awaitingTitleScreenReady;
    }

    public void onTitleScreenFirstFrameRendered() {
        if (!awaitingTitleScreenReady) {
            return;
        }
        synchronized (stateLock) {
            if (!awaitingTitleScreenReady) {
                return;
            }
            closeTitleScreenInitStageLocked(1);
            if (activeSession != null && activeSession.origin() == SessionOrigin.AUTO_STARTUP) {
                stopActiveSessionLocked("主菜单首帧就绪");
            }
        }
    }

    public void onEnterState(final GameFlowPhase nextPhase) {
        Objects.requireNonNull(nextPhase, "nextPhase");
        if (nextPhase == GameFlowPhase.EXIT) {
            onExitGame();
            return;
        }
        if (nextPhase == GameFlowPhase.SAVE || nextPhase == GameFlowPhase.LOAD) {
            throw new IllegalArgumentException("存读档阶段应通过 onBeginSaveLoad / onEndSaveLoad 触发: " + nextPhase);
        }
        synchronized (stateLock) {
            final GameFlowPhase previousPhase = currentPhase;
            saveLoadDepth = 0;
            currentPhase = nextPhase;
            GameFrameTelemetry.onEnterRootPhase(nextPhase);
            switch (nextPhase) {
                case STARTUP -> {
                    closeTitleScreenInitStageLocked(0);
                    startupCycleActive = true;
                    if (activeSession != null && activeSession.origin() == SessionOrigin.AUTO_GAMEPLAY) {
                        stopActiveSessionLocked("切换回启动阶段");
                    }
                }
                case TITLE_SCREEN -> {
                    if (startupCycleActive && previousPhase == GameFlowPhase.STARTUP) {
                        startupCycleActive = false;
                        closeTitleScreenInitStageLocked(0);
                        titleScreenInitStage = GameFrameTelemetry.beginLoadStage("TITLE_SCREEN_INIT", "interactive");
                        awaitingTitleScreenReady = true;
                        if (activeSession != null
                                && activeSession.origin().isAuto()
                                && activeSession.origin() != SessionOrigin.AUTO_STARTUP) {
                            stopActiveSessionLocked("进入主菜单");
                        }
                    } else {
                        closeTitleScreenInitStageLocked(0);
                        if (activeSession != null && activeSession.origin().isAuto()) {
                            stopActiveSessionLocked("进入主菜单");
                        }
                    }
                }
                case CAMPAIGN, COMBAT -> {
                    startupCycleActive = false;
                    closeTitleScreenInitStageLocked(0);
                    if (activeSession != null && activeSession.origin().isAuto()) {
                        stopActiveSessionLocked("切换至" + nextPhase.displayName());
                    }
                    final ProfilerSettings settings = settingsSupplier.get();
                    if (settings.autoGameplay() && activeSession == null) {
                        startSessionLocked(SessionOrigin.AUTO_GAMEPLAY, nextPhase, settings);
                    }
                }
                case EXIT, SAVE, LOAD -> throw new IllegalArgumentException("不支持的主流程阶段: " + nextPhase);
            }
        }
    }

    private void closeTitleScreenInitStageLocked(final int itemCount) {
        awaitingTitleScreenReady = false;
        final SsoJfrEvents.SsoLoadStageEvent stage = titleScreenInitStage;
        if (stage != null) {
            titleScreenInitStage = null;
            GameFrameTelemetry.endLoadStage(stage, itemCount);
        }
    }

    public void onBeginSaveLoad(final GameFlowPhase phase) {
        requireSaveLoadPhase(phase);
        synchronized (stateLock) {
            closeTitleScreenInitStageLocked(0);
            saveLoadDepth++;
            if (saveLoadDepth > 1) {
                return;
            }
            GameFrameTelemetry.onBeginNestedPhase(phase);
            final ProfilerSettings settings = settingsSupplier.get();
            if (!settings.autoSaveLoad()) {
                return;
            }
            if (activeSession != null && activeSession.origin() == SessionOrigin.MANUAL) {
                return;
            }
            if (activeSession != null && activeSession.origin().isAuto()) {
                if (!stopActiveSessionLocked("开始" + phase.displayName()).success()) {
                    return;
                }
            }
            startSessionLocked(SessionOrigin.AUTO_SAVE_LOAD, phase, settings);
        }
    }

    public void onEndSaveLoad(final GameFlowPhase phase) {
        requireSaveLoadPhase(phase);
        synchronized (stateLock) {
            if (saveLoadDepth > 0) {
                saveLoadDepth--;
            }
            if (saveLoadDepth > 0) {
                return;
            }
            GameFrameTelemetry.onEndNestedPhase(phase);
            if (activeSession != null && activeSession.origin() == SessionOrigin.AUTO_SAVE_LOAD) {
                final ActionResult stopResult = stopActiveSessionLocked(phase.displayName() + "完成");
                if (stopResult.success()) {
                    final ProfilerSettings settings = settingsSupplier.get();
                    if (settings.autoGameplay() && isGameplayPhase(currentPhase) && activeSession == null) {
                        startSessionLocked(SessionOrigin.AUTO_GAMEPLAY, currentPhase, settings);
                    }
                }
            }
        }
    }

    public void onExitGame() {
        synchronized (stateLock) {
            if (!archives.isShutdown()) {
                closeTitleScreenInitStageLocked(0);
                saveLoadDepth = 0;
                currentPhase = GameFlowPhase.EXIT;
                if (activeSession != null) {
                    GameFrameTelemetry.onEnterRootPhase(GameFlowPhase.EXIT);
                    stopActiveSessionLocked("退出游戏");
                }
                archives.shutdown();
            }
        }
        // 正常退出与 JVM 钩子可能并发进入。两者都要等到最后一个任务完成，不能在中断时丢弃队列。
        boolean interrupted = false;
        while (!archives.isTerminated()) {
            try {
                archives.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
            } catch (final InterruptedException e) {
                interrupted = true;
                LOGGER.warn("[SSO-Profiler] 退出时收到中断，继续等待性能报告归档完成", e);
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    public void onConfigChanged(final ProfilerSettings settings) {
        Objects.requireNonNull(settings, "settings");
        synchronized (stateLock) {
            if (settings.autoGameplay()) {
                if (activeSession != null && activeSession.origin() == SessionOrigin.AUTO_GAMEPLAY) {
                    if (!activeSession.settings().equals(settings)) {
                        final ActionResult stopResult = stopActiveSessionLocked("采样参数已更新");
                        if (stopResult.success() && isGameplayPhase(currentPhase)) {
                            startSessionLocked(SessionOrigin.AUTO_GAMEPLAY, currentPhase, settings);
                        }
                    }
                } else if (saveLoadDepth == 0 && isGameplayPhase(currentPhase) && activeSession == null) {
                    startSessionLocked(SessionOrigin.AUTO_GAMEPLAY, currentPhase, settings);
                }
            } else if (activeSession != null && activeSession.origin() == SessionOrigin.AUTO_GAMEPLAY) {
                stopActiveSessionLocked("关闭自动分段分析");
            }
        }
    }

    public ActionResult startManual(final ProfilerSettings settings) {
        synchronized (stateLock) {
            final Availability availability = checkAvailability();
            if (!availability.available()) {
                return ActionResult.failed(availability.detail());
            }
            if (activeSession != null && activeSession.origin() == SessionOrigin.MANUAL) {
                return ActionResult.failed("手动性能录制已在进行中");
            }
            if (activeSession != null && activeSession.origin().isAuto()) {
                final ActionResult stopResult = stopActiveSessionLocked("切换为手动录制");
                if (!stopResult.success()) {
                    return stopResult;
                }
            }
            return startSessionLocked(SessionOrigin.MANUAL, currentPhase, settings);
        }
    }

    public ActionResult stopAndExport() {
        synchronized (stateLock) {
            if (activeSession == null) {
                return ActionResult.failed("当前没有进行中的性能录制");
            }
            return stopActiveSessionLocked("手动停止");
        }
    }

    public Snapshot snapshot() {
        synchronized (stateLock) {
            final Availability availability = checkAvailability();
            final long elapsedMillis = activeSession == null
                    ? 0L
                    : Math.max(0L, (nanoTimeSource.getAsLong() - activeSession.startNanoTime()) / 1_000_000L);
            return new Snapshot(
                    availability.available(),
                    availability.available() ? (activeRecording != null ? "JDK JFR" : availability.detail()) : null,
                    availability.available() ? null : availability.detail(),
                    currentPhase,
                    activeSession,
                    elapsedMillis,
                    lastExport,
                    outputDirSupplier.get().toAbsolutePath().normalize()
            );
        }
    }

    private ActionResult startSessionLocked(final SessionOrigin origin,
                                            final GameFlowPhase phase,
                                            final ProfilerSettings settings) {
        if (archives.isShutdown()) {
            return ActionResult.failed("性能分析器已停止");
        }
        final Availability availability = checkAvailability();
        if (!availability.available()) {
            LOGGER.warn("[SSO-Profiler] 无法启动采样 (" + origin.displayName() + "): " + availability.detail());
            return ActionResult.failed(availability.detail());
        }

        final Path outputFile = allocateOutputFileLocked(resolveFilePrefix(origin, phase));
        try {
            startJfrRecordingLocked(settings, outputFile);
        } catch (final IOException | LinkageError | RuntimeException e) {
            final String detail = switch (settings.event()) {
                case HARDWARE, CPU_CLOCK -> "请检查 Linux perf 权限与事件支持。 " + describeError(e);
                default -> describeError(e);
            };
            LOGGER.warn("[SSO-Profiler] 启动采样失败 (" + origin.displayName()
                    + ", phase=" + phase.filePrefix()
                    + ", event=" + settings.event().configValue() + "): " + detail, e);
            lastExport = new LastExport(null, null, clock.instant(), 0L, "启动性能录制失败: " + detail);
            return ActionResult.failed("启动性能录制失败: " + detail);
        }

        activeSession = new ActiveSession(
                origin,
                phase,
                settings,
                nanoTimeSource.getAsLong(),
                outputFile
        );
        LOGGER.info("[SSO-Profiler] 开始性能采样: backend=" + (activeRecording != null ? "JDK JFR" : availability.detail())
                + ", origin=" + origin.displayName()
                + ", phase=" + phase.filePrefix()
                + ", event=" + settings.event().configValue()
                + ", thresholds=" + formatSessionThresholds(settings)
                + ", output=" + outputFile);

        final String message = "已开始" + origin.displayName() + "录制 ("
                + settings.event().displayName() + ")，预计导出 "
                + formatFileName(activeSession.exportTarget());
        return ActionResult.ok(message, null);
    }

    private ActionResult stopActiveSessionLocked(final String reason) {
        final ActiveSession session = activeSession;
        if (session == null) {
            return ActionResult.failed("当前没有进行中的性能录制");
        }
        activeSession = null;
        final long durationMillis = Math.max(0L, (nanoTimeSource.getAsLong() - session.startNanoTime()) / 1_000_000L);
        try {
            final Path exported = stopJfrRecordingLocked(session.outputFile());
            LOGGER.info("[SSO-Profiler] 性能采样已停止 (" + reason + ", origin=" + session.origin().displayName()
                    + ", duration=" + durationMillis + "ms): " + exported);
            if (session.settings().compression() != ProfilerSettings.Compression.NONE) {
                final Path pendingTarget = session.exportTarget();
                final LastExport pending = new LastExport(null, pendingTarget, null, durationMillis, null);
                lastExport = pending;
                try {
                    archives.execute(() -> archive(session, pending));
                } catch (final RuntimeException | LinkageError e) {
                    final LastExport failed = archiveFailure(exported, durationMillis, e);
                    lastExport = failed;
                    final String errMsg = failed.errorMessage();
                    return ActionResult.ok(errMsg != null ? errMsg : "压缩失败，已保留原始报告", exported);
                }
                return ActionResult.ok("已停止录制，正在后台压缩为 " + formatFileName(pendingTarget), null);
            }
            lastExport = new LastExport(exported, null, clock.instant(), durationMillis, null);
            return ActionResult.ok("性能报告已导出: " + formatFileName(exported), exported);
        } catch (final IOException | LinkageError | RuntimeException e) {
            final String detail = describeError(e);
            final String failureMessage = "停止并导出性能报告失败: " + detail;
            lastExport = new LastExport(null, null, clock.instant(), durationMillis, failureMessage);
            LOGGER.warn("[SSO-Profiler] 停止并导出性能报告失败 (" + reason
                    + ", origin=" + session.origin().displayName()
                    + ", target=" + session.outputFile() + "): " + detail, e);
            return ActionResult.failed(failureMessage);
        }
    }

    private void archive(final ActiveSession session, final LastExport pending) {
        LastExport result;
        try {
            final Path file = JfrArchive.compress(session.outputFile(),
                    session.settings().compression() == ProfilerSettings.Compression.SHUFFLE);
            result = new LastExport(file, null, clock.instant(), pending.durationMillis(), null);
            LOGGER.info("[SSO-Profiler] 性能报告压缩完成: " + file);
        } catch (final IOException | RuntimeException | LinkageError e) {
            result = archiveFailure(session.outputFile(), pending.durationMillis(), e);
        }
        synchronized (stateLock) {
            // 新分段可能已停止，或用户刚导出了未压缩的报告。
            if (lastExport == pending) {
                lastExport = result;
            }
        }
    }

    private LastExport archiveFailure(final Path source, final long durationMillis, final Throwable failure) {
        LOGGER.warn("[SSO-Profiler] 压缩失败，已保留原始报告 " + source, failure);
        return new LastExport(source, null, clock.instant(), durationMillis,
                "压缩失败，已保留 " + formatFileName(source) + " · " + describeError(failure));
    }

    private void startJfrRecordingLocked(final ProfilerSettings settings, final Path outputFile) throws IOException {
        final String platform = AsyncProfilerLoader.PLATFORM;
        if (!settings.event().supportedOn(platform)) {
            throw new IllegalArgumentException("当前平台不支持" + settings.event().displayName() + "，请切换录制模式");
        }
        final Path parent = outputFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        GameFrameTelemetry.ensurePeriodicMetadataRegistered();
        final Recording recording = new Recording();
        boolean reserved = false;
        try {
            final boolean async = platform != null && settings.event() != ProfileEvent.EVENTS;
            final String enabledGroups = configureRecording(recording, settings, async);
            GameFrameTelemetry.prepareSession(settings.event(), settings.intervalMs(),
                    enabledGroups, formatSessionThresholds(settings));
            SharedFrameWorkers.clearTelemetrySummary();
            Files.createFile(outputFile);
            reserved = true;
            if (!async) {
                // 先绑定目标，即使 JVM 的 JFR 退出钩子先停止录制，也会写出同一份文件。
                recording.setDestination(outputFile);
                recording.start();
                activeRecording = recording;
                return;
            }

            // 这里的 Recording 只生成事件配置。真正的 JDK 录制由 AP JfrSync 启停。
            final var jfrSettings = recording.getSettings();
            final String name = recording.getName();
            recording.close();
            activeCapture = AsyncProfilerLoader.startGame(settings, outputFile, jfrSettings);
            // JFC 只传递事件设置。JfrSync 的 JDK 录制需另设滚动上限，AP 自身的块由其在停止时追加。
            final Recording master = FlightRecorder.getFlightRecorder().getRecordings().stream()
                    .filter(candidate -> outputFile.equals(candidate.getDestination()))
                    .findFirst().orElseThrow(() -> new IllegalStateException("找不到联合录制的 JDK 会话"));
            master.setName(name);
            master.setMaxSize(MAX_RECORDING_SIZE_BYTES);
        } catch (final IOException | LinkageError | RuntimeException failure) {
            GameFrameTelemetry.endSession();
            try {
                recording.close();
                if (activeCapture != null) {
                    activeCapture.close();
                }
            } catch (final RuntimeException | LinkageError cleanup) {
                failure.addSuppressed(cleanup);
            } finally {
                activeCapture = null;
            }
            if (reserved) {
                try {
                    Files.deleteIfExists(outputFile);
                } catch (final IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }

    private Path stopJfrRecordingLocked(final Path outputFile) throws IOException {
        final Recording recording = activeRecording;
        final AsyncProfilerLoader.Capture capture = activeCapture;
        activeRecording = null;
        activeCapture = null;
        try (recording; capture) {
            SharedFrameWorkers.flushTelemetrySummary(GameFrameTelemetry.currentFrameId());
            // 关闭已绑定目标的 Recording 时 JDK 同步写出，关闭 capture 时 AP 还会追加自己的块。
        } finally {
            GameFrameTelemetry.endSession();
        }
        if (Files.size(outputFile) == 0) {
            throw new IOException("导出的 JFR 为空，请检查磁盘空间和目录权限");
        }
        return outputFile;
    }

    static String configureRecording(final Recording recording, final ProfilerSettings settings, final boolean async) {
        final ProfileEvent event = settings.event();
        final Duration period = Duration.ofMillis(settings.intervalMs());
        recording.setName("SSOptimizer-" + event.configValue());
        recording.setToDisk(true);
        recording.setMaxSize(MAX_RECORDING_SIZE_BYTES);
        recording.setDumpOnExit(false);

        // Windows 使用 JDK 自身的执行栈与阈值事件。AP 通过 JfrSync 提交执行、分配和锁竞争栈。
        if (!async && event != ProfileEvent.EVENTS) {
            switch (event) {
                case CPU, CPU_ONLY -> {
                    recording.enable("jdk.ExecutionSample").withPeriod(period).withStackTrace();
                    recording.enable("jdk.NativeMethodSample").withPeriod(period).withStackTrace();
                }
                case ALLOC -> {
                    final int rate = Math.max(50, 300 / settings.intervalMs());
                    recording.enable("jdk.ObjectAllocationSample").with("throttle", rate + "/s").withStackTrace();
                }
                case LOCK -> {
                    recording.enable("jdk.JavaMonitorEnter").withThreshold(period).withStackTrace();
                    recording.enable("jdk.ThreadPark").withThreshold(period).withStackTrace();
                }
                default -> throw new IllegalArgumentException("JDK JFR 不支持" + event.displayName());
            }
        }
        if (event == ProfileEvent.CPU || event == ProfileEvent.WALL || event == ProfileEvent.CPU_CLOCK
                || event == ProfileEvent.NATIVE_LOCK) {
            recording.enable("jdk.ThreadPark").withThreshold(period).withStackTrace();
            recording.enable("jdk.ThreadSleep").withThreshold(period).withStackTrace();
            recording.enable("jdk.JavaMonitorWait").withThreshold(period).withStackTrace();
            recording.enable("jdk.JavaMonitorEnter").withThreshold(period).withStackTrace();
        }
        recording.enable("jdk.Compilation").withThreshold(Duration.ofMillis(10));
        recording.enable("jdk.GarbageCollection").withThreshold(Duration.ZERO);
        recording.enable("jdk.CPULoad").withPeriod(Duration.ofSeconds(1));
        recording.enable("jdk.ThreadCPULoad").withPeriod(Duration.ofSeconds(1));
        recording.enable("jdk.CPUInformation").with("period", "beginChunk");
        recording.enable("jdk.PhysicalMemory").withPeriod(Duration.ofSeconds(1));
        recording.enable("jdk.ResidentSetSize").withPeriod(Duration.ofSeconds(1));
        recording.enable("jdk.GCHeapMemoryUsage").withPeriod(Duration.ofSeconds(1));
        recording.enable("sso.MemoryPool").withPeriod(Duration.ofSeconds(1)).withoutStackTrace();
        recording.enable("jdk.GCHeapConfiguration").with("period", "beginChunk");
        recording.enable("jdk.GCHeapSummary");

        recording.enable("jdk.ActiveSetting");
        recording.enable("jdk.GCPhasePause").withThreshold(Duration.ZERO);
        recording.enable("jdk.SafepointBegin").withThreshold(Duration.ZERO);
        recording.enable("jdk.ThreadStart");
        recording.enable("jdk.ThreadEnd");

        recording.enable("sso.Session").with("period", "beginChunk").withoutStackTrace();
        recording.enable("sso.Environment").with("period", "beginChunk").withoutStackTrace();
        recording.enable("sso.ModCodeSource").with("period", "beginChunk").withoutStackTrace();
        recording.enable("sso.ModClass").with("period", "endChunk").withoutStackTrace();
        recording.enable("sso.ThreadPool").with("period", "beginChunk").withoutStackTrace();
        recording.enable("sso.Phase").withoutStackTrace();

        recording.enable("sso.LoadStage").withThreshold(Duration.ZERO).withoutStackTrace();
        recording.enable("sso.SaveStage").withThreshold(Duration.ZERO).withoutStackTrace();
        recording.enable("sso.TexturePrepStats").withoutStackTrace();
        recording.enable("sso.Frame").withThreshold(Duration.ZERO).withoutStackTrace();
        recording.enable("sso.Work").withThreshold(Duration.ZERO).withoutStackTrace();
        recording.enable("sso.SceneStats").withoutStackTrace();
        recording.enable("sso.MemoryStats").withoutStackTrace();
        recording.enable("sso.EntityRenderStats").withoutStackTrace();
        recording.enable("sso.Link").withoutStackTrace();
        recording.enable("sso.WaitTotal").withoutStackTrace();
        recording.enable("flare2d.Submission").withoutStackTrace();
        recording.enable("flare2d.Replay").withThreshold(Duration.ZERO).withoutStackTrace();
        recording.enable("flare2d.Present").withThreshold(Duration.ZERO).withoutStackTrace();
        recording.enable("flare2d.Wait").withThreshold(Duration.ZERO).withStackTrace();
        recording.enable("flare2d.Stats").withoutStackTrace();
        recording.enable("flare2d.GpuTiming").withoutStackTrace();
        recording.enable("flare2d.Diagnostics").withoutStackTrace();
        recording.enable("flare2d.SharedContext").withThreshold(Duration.ZERO).withoutStackTrace();
        recording.enable("flare2d.AuxGlSync").withThreshold(Duration.ZERO).withoutStackTrace();
        recording.enable("stride.BatchSummary").withoutStackTrace();
        recording.enable("stride.Batch")
                .withThreshold(settings.strideSliceDetail()
                        ? Duration.ZERO
                        : Duration.ofNanos(STRIDE_BATCH_THRESHOLD_MICROS * 1_000L))
                .withoutStackTrace();

        final StringBuilder groups = new StringBuilder("standard,jvm_pause,thread_lifecycle");
        groups.append(async ? ",async_profiler" : ",jdk");
        groups.append(",frame,flare2d,flare2d_wait,flare2d_shared,stride_summary,stride_batch");
        if (settings.strideSliceDetail()) {
            recording.enable("stride.Slice").withThreshold(Duration.ZERO).withoutStackTrace();
            recording.enable("stride.Wait").withThreshold(Duration.ZERO).withoutStackTrace();
            groups.append(",stride_slice");
        }
        return groups.toString();
    }

    private static String formatSessionThresholds(final ProfilerSettings settings) {
        final StringBuilder thresholds = new StringBuilder("intervalMs=").append(settings.intervalMs());
        if (AsyncProfilerLoader.PLATFORM != null) {
            switch (settings.event()) {
                case CPU, WALL, CPU_CLOCK -> {
                    thresholds.append(",wallIntervalMs=").append(settings.effectiveWallIntervalMs());
                    if (settings.event() == ProfileEvent.CPU_CLOCK) {
                        thresholds.append(",cpuIntervalUs=").append(settings.cpuIntervalUs());
                    }
                }
                case ALLOC, LIVE, NATIVE_MEMORY -> thresholds.append(",allocationIntervalKb=")
                        .append(settings.allocationIntervalKb());
                case HARDWARE -> thresholds.append(",hardwareEvent=").append(settings.hardwareEvent())
                        .append(",hardwarePeriod=").append(settings.hardwarePeriod());
                default -> {
                    /* 其余模式只使用 intervalMs。 */ }
            }
        }
        thresholds.append(",strideBatchThresholdUs=")
                .append(settings.strideSliceDetail() ? 0L : STRIDE_BATCH_THRESHOLD_MICROS);
        return thresholds.toString();
    }

    private static Availability checkAvailability() {
        try {
            if (!FlightRecorder.isAvailable()) {
                return new Availability(false, "当前 JVM 未启用 JDK Flight Recorder");
            }
            return new Availability(true, AsyncProfilerLoader.PLATFORM == null
                    ? "JDK JFR · 执行与事件"
                    : "async-profiler + JFR");
        } catch (final LinkageError | RuntimeException e) {
            LOGGER.warn("[SSO-Profiler] JDK Flight Recorder 不可用", e);
            return new Availability(false, "JDK Flight Recorder 不可用: " + describeError(e));
        }
    }

    private Path allocateOutputFileLocked(final String prefix) {
        final Path outputDir = outputDirSupplier.get().toAbsolutePath().normalize();
        final String timestamp = FILE_TIME_FORMATTER.format(LocalDateTime.ofInstant(clock.instant(), clock.getZone()));
        for (int attempt = 1;; attempt++) {
            final String baseName = attempt == 1
                    ? prefix + "_" + timestamp
                    : prefix + "_" + timestamp + "-" + attempt;
            final Path candidate = outputDir.resolve(baseName + ".jfr");
            if (!allocatedFiles.contains(candidate) && !Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)
                    && !Files.exists(JfrArchive.destination(candidate, false), LinkOption.NOFOLLOW_LINKS)
                    && !Files.exists(JfrArchive.destination(candidate, true), LinkOption.NOFOLLOW_LINKS)) {
                allocatedFiles.add(candidate);
                return candidate;
            }
        }
    }

    private static boolean isGameplayPhase(final GameFlowPhase phase) {
        return phase == GameFlowPhase.CAMPAIGN || phase == GameFlowPhase.COMBAT;
    }

    private static void requireSaveLoadPhase(final GameFlowPhase phase) {
        Objects.requireNonNull(phase, "phase");
        if (phase != GameFlowPhase.SAVE && phase != GameFlowPhase.LOAD) {
            throw new IllegalArgumentException("仅允许 SAVE 或 LOAD 阶段，实际: " + phase);
        }
    }

    private static String resolveFilePrefix(final SessionOrigin origin, final GameFlowPhase phase) {
        return switch (origin) {
            case AUTO_STARTUP -> GameFlowPhase.STARTUP.filePrefix();
            case AUTO_GAMEPLAY, AUTO_SAVE_LOAD -> phase.filePrefix();
            case MANUAL -> "manual_" + phase.filePrefix();
        };
    }

    private static String describeError(final Throwable throwable) {
        final String message = throwable.getMessage();
        return message != null && !message.isBlank() ? message : throwable.getClass().getSimpleName();
    }

    private static String formatFileName(final Path path) {
        final Path fileName = path.getFileName();
        return fileName != null ? fileName.toString() : path.toString();
    }

}

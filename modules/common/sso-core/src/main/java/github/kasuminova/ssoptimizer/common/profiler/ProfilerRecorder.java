package github.kasuminova.ssoptimizer.common.profiler;

import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Recording;
import org.apache.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 基于 JDK Flight Recorder 的性能分析会话状态机，协调自动录制、手动录制与配置热更新，输出 {@code .jfr} 文件。
 * 线程安全：所有状态读写与录制启停均受内部锁串行化保护。
 */
public final class ProfilerRecorder {
    private static final Logger LOGGER = Logger.getLogger(ProfilerRecorder.class);
    private static final DateTimeFormatter FILE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final long MAX_RECORDING_SIZE_BYTES = 256L * 1024L * 1024L;
    private static final long STRIDE_BATCH_FRAME_THRESHOLD_MICROS = 250L;

    private final Object stateLock = new Object();
    private final Clock clock;
    private final LongSupplier nanoTimeSource;
    private final Supplier<Path> outputDirSupplier;
    private final Supplier<ProfilerSettings> settingsSupplier;
    private final Set<Path> allocatedFiles = new HashSet<>();

    private GameFlowPhase currentPhase = GameFlowPhase.STARTUP;
    private int saveLoadDepth;
    private Recording activeRecording;
    private ActiveSession activeSession;
    private LastExport lastExport;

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

    public record ActiveSession(SessionOrigin origin,
                                GameFlowPhase phase,
                                ProfilerPreset preset,
                                ProfileEvent event,
                                int intervalMs,
                                long startNanoTime,
                                Path outputFile) {
    }

    public record LastExport(Path exportedFile,
                             Instant exportedAt,
                             long durationMillis,
                             String errorMessage) {
        public boolean isSuccess() {
            return errorMessage == null && exportedFile != null;
        }
    }

    public record ActionResult(boolean success, String message, Path exportedFile) {
        public static ActionResult ok(final String message, final Path exportedFile) {
            return new ActionResult(true, message, exportedFile);
        }

        public static ActionResult failed(final String message) {
            return new ActionResult(false, message, null);
        }
    }

    public record Snapshot(boolean available,
                           String backendName,
                           String unavailableReason,
                           GameFlowPhase currentPhase,
                           ActiveSession activeSession,
                           long activeElapsedMillis,
                           LastExport lastExport,
                           Path outputDirectory) {
        public boolean isRecording() {
            return activeSession != null;
        }
    }

    private record Availability(boolean available, String detail) {
    }

    public void onAppDriverBegin() {
        synchronized (stateLock) {
            currentPhase = GameFlowPhase.STARTUP;
            GameFrameTelemetry.onEnterRootPhase(GameFlowPhase.STARTUP);
            final ProfilerSettings settings = settingsSupplier.get();
            if (settings.autoStartup() && activeSession == null) {
                startSessionLocked(SessionOrigin.AUTO_STARTUP, GameFlowPhase.STARTUP, settings);
            }
        }
    }

    public void onEnterState(final GameFlowPhase nextPhase) {
        Objects.requireNonNull(nextPhase, "nextPhase");
        if (nextPhase == GameFlowPhase.SAVE || nextPhase == GameFlowPhase.LOAD) {
            throw new IllegalArgumentException("存读档阶段应通过 onBeginSaveLoad / onEndSaveLoad 触发: " + nextPhase);
        }
        synchronized (stateLock) {
            saveLoadDepth = 0;
            currentPhase = nextPhase;
            GameFrameTelemetry.onEnterRootPhase(nextPhase);
            switch (nextPhase) {
                case STARTUP -> {
                    if (activeSession != null && activeSession.origin() == SessionOrigin.AUTO_GAMEPLAY) {
                        stopActiveSessionLocked("切换回启动阶段");
                    }
                }
                case TITLE_SCREEN -> {
                    if (activeSession != null && activeSession.origin().isAuto()) {
                        stopActiveSessionLocked("进入主菜单");
                    }
                }
                case CAMPAIGN, COMBAT -> {
                    if (activeSession != null && activeSession.origin().isAuto()) {
                        stopActiveSessionLocked("切换至" + nextPhase.displayName());
                    }
                    final ProfilerSettings settings = settingsSupplier.get();
                    if (settings.autoGameplay() && activeSession == null) {
                        startSessionLocked(SessionOrigin.AUTO_GAMEPLAY, nextPhase, settings);
                    }
                }
                case EXIT -> stopAnySessionOnExitLocked();
                case SAVE, LOAD -> throw new IllegalArgumentException("不支持的主流程阶段: " + nextPhase);
            }
        }
    }

    public void onBeginSaveLoad(final GameFlowPhase phase) {
        requireSaveLoadPhase(phase);
        synchronized (stateLock) {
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
            saveLoadDepth = 0;
            currentPhase = GameFlowPhase.EXIT;
            stopAnySessionOnExitLocked();
        }
    }

    public void onConfigChanged(final ProfilerSettings settings) {
        Objects.requireNonNull(settings, "settings");
        synchronized (stateLock) {
            if (settings.autoGameplay()) {
                if (activeSession != null && activeSession.origin() == SessionOrigin.AUTO_GAMEPLAY) {
                    if (activeSession.preset() != settings.preset()
                            || activeSession.event() != settings.event()
                            || activeSession.intervalMs() != settings.intervalMs()) {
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

    public ActionResult startManual() {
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
            return startSessionLocked(SessionOrigin.MANUAL, currentPhase, settingsSupplier.get());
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
                    availability.available() ? availability.detail() : null,
                    availability.available() ? null : availability.detail(),
                    currentPhase,
                    activeSession,
                    elapsedMillis,
                    lastExport,
                    outputDirSupplier.get().toAbsolutePath().normalize()
            );
        }
    }

    private void stopAnySessionOnExitLocked() {
        if (activeSession != null) {
            stopActiveSessionLocked("退出游戏");
        }
    }

    private ActionResult startSessionLocked(final SessionOrigin origin,
                                            final GameFlowPhase phase,
                                            final ProfilerSettings settings) {
        final Availability availability = checkAvailability();
        if (!availability.available()) {
            LOGGER.warn("[SSO-Profiler] 无法启动采样 (" + origin.displayName() + "): " + availability.detail());
            return ActionResult.failed(availability.detail());
        }

        final Path outputFile = allocateOutputFileLocked(resolveFilePrefix(origin, phase));
        try {
            startJfrRecordingLocked(settings.event(), settings.preset(), settings.intervalMs(), outputFile);
        } catch (final IOException | RuntimeException e) {
            final String detail = describeError(e);
            LOGGER.warn("[SSO-Profiler] 启动采样失败 (" + origin.displayName()
                    + ", phase=" + phase.filePrefix()
                    + ", preset=" + settings.preset().configValue()
                    + ", event=" + settings.event().configValue() + "): " + detail, e);
            lastExport = new LastExport(null, clock.instant(), 0L, "启动性能录制失败: " + detail);
            return ActionResult.failed("启动性能录制失败: " + detail);
        }

        activeSession = new ActiveSession(
                origin,
                phase,
                settings.preset(),
                settings.event(),
                settings.intervalMs(),
                nanoTimeSource.getAsLong(),
                outputFile
        );
        LOGGER.info("[SSO-Profiler] 开始性能采样: backend=" + availability.detail()
                + ", origin=" + origin.displayName()
                + ", phase=" + phase.filePrefix()
                + ", preset=" + settings.preset().configValue()
                + ", event=" + settings.event().configValue()
                + ", interval=" + settings.intervalMs() + "ms"
                + ", output=" + outputFile);

        final String message = "已开始" + origin.displayName() + "录制 ("
                + settings.preset().displayName() + " / "
                + settings.event().configValue() + " / " + settings.intervalMs() + "ms / jfr) -> "
                + formatFileName(outputFile);
        return ActionResult.ok(message, null);
    }

    private ActionResult stopActiveSessionLocked(final String reason) {
        final ActiveSession session = activeSession;
        activeSession = null;
        final long durationMillis = Math.max(0L, (nanoTimeSource.getAsLong() - session.startNanoTime()) / 1_000_000L);
        try {
            final Path exported = stopJfrRecordingLocked(session.outputFile());
            lastExport = new LastExport(exported, clock.instant(), durationMillis, null);
            LOGGER.info("[SSO-Profiler] 性能采样已停止 (" + reason + ", origin=" + session.origin().displayName()
                    + ", duration=" + durationMillis + "ms): " + exported);
            return ActionResult.ok("性能报告已导出: " + formatFileName(exported), exported);
        } catch (final IOException | RuntimeException e) {
            final String detail = describeError(e);
            final String failureMessage = "停止并导出性能报告失败: " + detail;
            lastExport = new LastExport(null, clock.instant(), durationMillis, failureMessage);
            LOGGER.warn("[SSO-Profiler] 停止并导出性能报告失败 (" + reason
                    + ", origin=" + session.origin().displayName()
                    + ", target=" + session.outputFile() + "): " + detail, e);
            return ActionResult.failed(failureMessage);
        }
    }

    private void startJfrRecordingLocked(final ProfileEvent event,
                                         final ProfilerPreset preset,
                                         final int intervalMs,
                                         final Path outputFile) throws IOException {
        final Path parent = outputFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        closeActiveRecordingQuietly();
        GameFrameTelemetry.ensurePeriodicMetadataRegistered();
        final Recording recording = new Recording();
        try {
            final String enabledGroups = configureRecording(recording, event, preset, intervalMs);
            final String thresholds = formatSessionThresholds(preset, intervalMs);
            GameFrameTelemetry.prepareSession(
                    event,
                    preset,
                    intervalMs,
                    enabledGroups,
                    thresholds
            );
            SharedFrameWorkers.clearTelemetrySummary();
            recording.start();
        } catch (final RuntimeException e) {
            GameFrameTelemetry.endSession();
            recording.close();
            throw new IOException("启动 JFR 性能录制失败: " + describeError(e), e);
        }
        activeRecording = recording;
    }

    private Path stopJfrRecordingLocked(final Path outputFile) throws IOException {
        final Recording recording = activeRecording;
        activeRecording = null;
        if (recording == null) {
            throw new IOException("当前没有正在运行的 JFR 录制会话");
        }
        final Path normalized = outputFile.toAbsolutePath().normalize();
        final Path parent = normalized.getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            SharedFrameWorkers.flushTelemetrySummary(GameFrameTelemetry.currentFrameId());
            GameFrameTelemetry.emitModClasses();
            recording.stop();
            recording.dump(normalized);
            return normalized;
        } finally {
            GameFrameTelemetry.endSession();
            recording.close();
        }
    }

    private void closeActiveRecordingQuietly() {
        if (activeRecording == null) {
            return;
        }
        try {
            activeRecording.close();
        } catch (final RuntimeException e) {
            LOGGER.warn("[SSO-Profiler] 关闭遗留 JFR 录制会话失败", e);
        } finally {
            activeRecording = null;
        }
    }

    private static String configureRecording(final Recording recording,
                                             final ProfileEvent event,
                                             final ProfilerPreset preset,
                                             final int intervalMs) {
        final Duration period = Duration.ofMillis(intervalMs);
        recording.setName("SSOptimizer-" + preset.configValue() + "-" + event.configValue());
        recording.setToDisk(true);
        recording.setMaxSize(MAX_RECORDING_SIZE_BYTES);
        recording.setDumpOnExit(false);

        switch (event) {
            case CPU -> {
                recording.enable("jdk.ExecutionSample").withPeriod(period).withStackTrace();
                recording.enable("jdk.NativeMethodSample").withPeriod(period).withStackTrace();
                recording.enable("jdk.Compilation").withThreshold(Duration.ofMillis(10));
                recording.enable("jdk.GarbageCollection").withThreshold(Duration.ZERO);
                recording.enable("jdk.CPULoad").withPeriod(Duration.ofSeconds(1));
            }
            case WALL -> {
                recording.enable("jdk.ExecutionSample").withPeriod(period).withStackTrace();
                recording.enable("jdk.NativeMethodSample").withPeriod(period).withStackTrace();
                recording.enable("jdk.ThreadPark").withThreshold(period).withStackTrace();
                recording.enable("jdk.ThreadSleep").withThreshold(period).withStackTrace();
                recording.enable("jdk.JavaMonitorWait").withThreshold(period).withStackTrace();
                recording.enable("jdk.JavaMonitorEnter").withThreshold(period).withStackTrace();
                recording.enable("jdk.Compilation").withThreshold(Duration.ofMillis(10));
            }
            case ALLOC -> {
                final int rate = Math.max(50, 300 / Math.max(1, intervalMs));
                recording.enable("jdk.ObjectAllocationSample").with("throttle", rate + "/s").withStackTrace();
                recording.enable("jdk.GarbageCollection").withThreshold(Duration.ZERO);
            }
            case LOCK -> {
                recording.enable("jdk.JavaMonitorEnter").withThreshold(period).withStackTrace();
                recording.enable("jdk.ThreadPark").withThreshold(period).withStackTrace();
            }
        }

        // 所有档位均补齐低开销 JVM 停顿、线程生命周期与活动设置元数据，避免统计缺口。
        recording.enable("jdk.ActiveSetting");
        recording.enable("jdk.GCPhasePause").withThreshold(Duration.ZERO);
        recording.enable("jdk.SafepointBegin").withThreshold(Duration.ZERO);
        recording.enable("jdk.ThreadStart");
        recording.enable("jdk.ThreadEnd");

        recording.enable("sso.Session").with("period", "beginChunk").withoutStackTrace();
        recording.enable("sso.Environment").with("period", "beginChunk").withoutStackTrace();
        recording.enable("sso.ModCodeSource").with("period", "beginChunk").withoutStackTrace();
        recording.enable("sso.ModClass").withoutStackTrace();
        recording.enable("sso.Phase").withoutStackTrace();

        final StringBuilder groups = new StringBuilder("basic,jvm_pause,thread_lifecycle");
        if (preset.includesFrameEvents()) {
            recording.enable("sso.LoadStage").withThreshold(Duration.ZERO).withoutStackTrace();
            recording.enable("sso.SaveStage").withThreshold(Duration.ZERO).withoutStackTrace();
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
            recording.enable("flare2d.Stats").withoutStackTrace();
            recording.enable("stride.BatchSummary").withoutStackTrace();
            recording.enable("stride.Batch")
                    .withThreshold(Duration.ofNanos(STRIDE_BATCH_FRAME_THRESHOLD_MICROS * 1_000L))
                    .withoutStackTrace();
            groups.append(",frame,flare2d,stride_summary,stride_batch");
        }
        if (preset.includesDetailedEvents()) {
            recording.enable("flare2d.Wait").withThreshold(Duration.ZERO).withStackTrace();
            recording.enable("stride.Batch").withThreshold(Duration.ZERO).withoutStackTrace();
            recording.enable("stride.Slice").withThreshold(Duration.ZERO).withoutStackTrace();
            recording.enable("stride.Wait").withThreshold(Duration.ZERO).withoutStackTrace();
            groups.append(",detailed_wait,stride_slice");
        }
        return groups.toString();
    }

    private static String formatSessionThresholds(final ProfilerPreset preset, final int intervalMs) {
        if (preset.includesDetailedEvents()) {
            return "intervalMs=" + intervalMs + ",strideBatchThresholdUs=0";
        }
        if (preset.includesFrameEvents()) {
            return "intervalMs=" + intervalMs + ",strideBatchThresholdUs=" + STRIDE_BATCH_FRAME_THRESHOLD_MICROS;
        }
        return "intervalMs=" + intervalMs;
    }

    private static Availability checkAvailability() {
        try {
            if (!FlightRecorder.isAvailable()) {
                return new Availability(false, "当前 JVM 未启用 JDK Flight Recorder");
            }
            return new Availability(true, "JDK Flight Recorder (Java " + Runtime.version().feature() + ")");
        } catch (final LinkageError | RuntimeException e) {
            return new Availability(false, "JDK Flight Recorder 不可用: " + describeError(e));
        }
    }

    private Path allocateOutputFileLocked(final String prefix) {
        final Path outputDir = outputDirSupplier.get().toAbsolutePath().normalize();
        final String timestamp = FILE_TIME_FORMATTER.format(LocalDateTime.ofInstant(clock.instant(), clock.getZone()));
        for (int attempt = 1; ; attempt++) {
            final String baseName = attempt == 1
                    ? prefix + "_" + timestamp
                    : prefix + "_" + timestamp + "-" + attempt;
            final Path candidate = outputDir.resolve(baseName + ".jfr");
            if (!allocatedFiles.contains(candidate) && !Files.exists(candidate)) {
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

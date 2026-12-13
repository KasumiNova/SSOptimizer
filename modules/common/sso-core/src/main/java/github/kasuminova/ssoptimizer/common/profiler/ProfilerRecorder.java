package github.kasuminova.ssoptimizer.common.profiler;

import org.apache.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 性能分析会话状态机，统一协调启动自动录制、战役/战斗分段录制、存读档自动录制、手动录制与配置热更新。
 * 线程安全：所有状态读写与后端启停调用均受内部锁串行化保护。
 */
public final class ProfilerRecorder {
    private static final Logger LOGGER = Logger.getLogger(ProfilerRecorder.class);
    private static final DateTimeFormatter FILE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final Object stateLock = new Object();
    private final ProfilerBackend backend;
    private final Clock clock;
    private final LongSupplier nanoTimeSource;
    private final Supplier<Path> outputDirSupplier;
    private final Supplier<ProfilerSettings> settingsSupplier;
    private final Set<Path> allocatedFiles = new HashSet<>();

    private GameFlowPhase currentPhase = GameFlowPhase.STARTUP;
    private int saveLoadDepth;
    private ActiveSession activeSession;
    private LastExport lastExport;

    public ProfilerRecorder(final ProfilerBackend backend,
                            final Clock clock,
                            final LongSupplier nanoTimeSource,
                            final Supplier<Path> outputDirSupplier,
                            final Supplier<ProfilerSettings> settingsSupplier) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.nanoTimeSource = Objects.requireNonNull(nanoTimeSource, "nanoTimeSource");
        this.outputDirSupplier = Objects.requireNonNull(outputDirSupplier, "outputDirSupplier");
        this.settingsSupplier = Objects.requireNonNull(settingsSupplier, "settingsSupplier");
    }

    /**
     * 采样会话的触发来源。
     */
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

    /**
     * 当前正在运行的性能采样会话元数据。
     */
    public record ActiveSession(SessionOrigin origin,
                                GameFlowPhase phase,
                                ProfileEvent event,
                                int intervalMs,
                                ProfileFormat format,
                                long startNanoTime,
                                Path primaryFile,
                                Path secondaryFile) {
    }

    /**
     * 最近一次停止并导出报告的结果记录。
     */
    public record LastExport(List<Path> exportedFiles,
                             Instant exportedAt,
                             long durationMillis,
                             String errorMessage) {
        public LastExport {
            exportedFiles = List.copyOf(exportedFiles);
        }

        public boolean isSuccess() {
            return errorMessage == null && !exportedFiles.isEmpty();
        }
    }

    /**
     * 供界面按钮等主动操作消费的业务执行结果。
     */
    public record ActionResult(boolean success, String message, List<Path> exportedFiles) {
        public ActionResult {
            exportedFiles = List.copyOf(exportedFiles);
        }

        public static ActionResult ok(final String message, final List<Path> exportedFiles) {
            return new ActionResult(true, message, exportedFiles);
        }

        public static ActionResult failed(final String message) {
            return new ActionResult(false, message, List.of());
        }
    }

    /**
     * 供设置界面只读展示的实时状态快照。
     */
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

    /**
     * 游戏进入 {@code AppDriver.begin()} 时调用；若启用了启动期自动分析且当前空闲，则立即开启采样。
     */
    public void onAppDriverBegin() {
        synchronized (stateLock) {
            currentPhase = GameFlowPhase.STARTUP;
            final ProfilerSettings settings = settingsSupplier.get();
            if (settings.autoStartup() && activeSession == null) {
                startSessionLocked(SessionOrigin.AUTO_STARTUP, GameFlowPhase.STARTUP, settings);
            }
        }
    }

    /**
     * 游戏切换主流程状态时调用，按状态机规则停止或开启自动采样会话。
     */
    public void onEnterState(final GameFlowPhase nextPhase) {
        Objects.requireNonNull(nextPhase, "nextPhase");
        if (nextPhase == GameFlowPhase.SAVE || nextPhase == GameFlowPhase.LOAD) {
            throw new IllegalArgumentException("存读档阶段应通过 onBeginSaveLoad / onEndSaveLoad 触发: " + nextPhase);
        }
        synchronized (stateLock) {
            saveLoadDepth = 0;
            currentPhase = nextPhase;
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

    /**
     * 存档或读档开始时调用；开启存读档自动分析时，暂停当前自动分段并启动独立的存读档采样，不打断手动录制。
     */
    public void onBeginSaveLoad(final GameFlowPhase phase) {
        requireSaveLoadPhase(phase);
        synchronized (stateLock) {
            saveLoadDepth++;
            if (saveLoadDepth > 1) {
                return;
            }
            final ProfilerSettings settings = settingsSupplier.get();
            if (!settings.autoSaveLoad()) {
                return;
            }
            if (activeSession != null && activeSession.origin() == SessionOrigin.MANUAL) {
                return;
            }
            if (activeSession != null && activeSession.origin().isAuto()) {
                final ActionResult stopResult = stopActiveSessionLocked("开始" + phase.displayName());
                if (!stopResult.success()) {
                    return;
                }
            }
            startSessionLocked(SessionOrigin.AUTO_SAVE_LOAD, phase, settings);
        }
    }

    /**
     * 存档或读档结束时调用；停止并导出存读档采样报告，若处于战役/战斗且启用了自动分段则无缝恢复。
     */
    public void onEndSaveLoad(final GameFlowPhase phase) {
        requireSaveLoadPhase(phase);
        synchronized (stateLock) {
            if (saveLoadDepth > 0) {
                saveLoadDepth--;
            }
            if (saveLoadDepth > 0) {
                return;
            }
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

    /**
     * 游戏退出或 JVM 关闭钩子触发时调用，幂等停止任意进行中的自动或手动会话并导出报告。
     */
    public void onExitGame() {
        synchronized (stateLock) {
            saveLoadDepth = 0;
            currentPhase = GameFlowPhase.EXIT;
            stopAnySessionOnExitLocked();
        }
    }

    /**
     * 响应配置热更新：运行期开启/关闭战役与战斗自动分析或调整采样参数时，立即同步自动对局会话状态。
     */
    public void onConfigChanged(final ProfilerSettings settings) {
        Objects.requireNonNull(settings, "settings");
        synchronized (stateLock) {
            if (settings.autoGameplay()) {
                if (activeSession != null && activeSession.origin() == SessionOrigin.AUTO_GAMEPLAY) {
                    if (hasSamplingParametersChanged(activeSession, settings)) {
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

    /**
     * 发起一次手动录制；若当前正在运行自动会话，会先停止并导出该自动会话后再开启手动录制。
     */
    public ActionResult startManual() {
        synchronized (stateLock) {
            final ProfilerBackend.Availability availability = backend.availability();
            if (!availability.available()) {
                return ActionResult.failed(unavailableMessage(availability));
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
            final ProfilerSettings settings = settingsSupplier.get();
            return startSessionLocked(SessionOrigin.MANUAL, currentPhase, settings);
        }
    }

    /**
     * 停止当前任意进行中的会话（自动或手动）并导出报告。
     */
    public ActionResult stopAndExport() {
        synchronized (stateLock) {
            if (activeSession == null) {
                return ActionResult.failed("当前没有进行中的性能录制");
            }
            return stopActiveSessionLocked("手动停止");
        }
    }

    /**
     * 返回当前时刻的只读状态快照，供设置界面定时刷新展示。
     */
    public Snapshot snapshot() {
        synchronized (stateLock) {
            final ProfilerBackend.Availability availability = backend.availability();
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
        final ProfilerBackend.Availability availability = backend.availability();
        if (!availability.available()) {
            final String reason = unavailableMessage(availability);
            LOGGER.warn("[SSO-Profiler] 无法启动采样 (" + origin.displayName() + "): " + reason);
            return ActionResult.failed(reason);
        }

        final String prefix = resolveFilePrefix(origin, phase);
        final OutputFiles files = allocateOutputFilesLocked(prefix, settings.format());
        try {
            backend.start(settings.event(), settings.intervalMs(), settings.format(), files.primaryFile());
        } catch (final IOException | RuntimeException e) {
            final String detail = describeError(e);
            LOGGER.warn("[SSO-Profiler] 启动采样失败 (" + origin.displayName()
                    + ", phase=" + phase.filePrefix()
                    + ", event=" + settings.event().configValue()
                    + ", format=" + settings.format().configValue()
                    + "): " + detail, e);
            lastExport = new LastExport(List.of(), clock.instant(), 0L, "启动性能录制失败: " + detail);
            return ActionResult.failed("启动性能录制失败: " + detail);
        }

        activeSession = new ActiveSession(
                origin,
                phase,
                settings.event(),
                settings.intervalMs(),
                settings.format(),
                nanoTimeSource.getAsLong(),
                files.primaryFile(),
                files.secondaryFile()
        );
        LOGGER.info("[SSO-Profiler] 开始性能采样: backend=" + availability.detail()
                + ", origin=" + origin.displayName()
                + ", phase=" + phase.filePrefix()
                + ", event=" + settings.event().configValue()
                + ", interval=" + settings.intervalMs() + "ms"
                + ", format=" + settings.format().configValue()
                + ", output=" + files.primaryFile());

        final String message = "已开始" + origin.displayName() + "录制 ("
                + settings.event().configValue() + " / " + settings.intervalMs() + "ms / "
                + settings.format().configValue() + ") -> " + files.primaryFile().getFileName();
        return ActionResult.ok(message, List.of());
    }

    private ActionResult stopActiveSessionLocked(final String reason) {
        final ActiveSession session = activeSession;
        activeSession = null;
        final long durationMillis = Math.max(0L, (nanoTimeSource.getAsLong() - session.startNanoTime()) / 1_000_000L);
        try {
            final List<Path> exported = backend.stop(session.format(), session.primaryFile(), session.secondaryFile());
            lastExport = new LastExport(exported, clock.instant(), durationMillis, null);
            final String fileSummary = formatFileNames(exported);
            LOGGER.info("[SSO-Profiler] 性能采样已停止 (" + reason + ", origin=" + session.origin().displayName()
                    + ", duration=" + durationMillis + "ms): " + exported);
            return ActionResult.ok("性能报告已导出: " + fileSummary, exported);
        } catch (final IOException | RuntimeException e) {
            final String detail = describeError(e);
            final String failureMessage = "停止并导出性能报告失败: " + detail;
            lastExport = new LastExport(List.of(), clock.instant(), durationMillis, failureMessage);
            LOGGER.warn("[SSO-Profiler] 停止并导出性能报告失败 (" + reason
                    + ", origin=" + session.origin().displayName()
                    + ", target=" + session.primaryFile() + "): " + detail, e);
            return ActionResult.failed(failureMessage);
        }
    }

    private OutputFiles allocateOutputFilesLocked(final String prefix, final ProfileFormat format) {
        final Path outputDir = outputDirSupplier.get().toAbsolutePath().normalize();
        final String timestamp = FILE_TIME_FORMATTER.format(LocalDateTime.ofInstant(clock.instant(), clock.getZone()));
        for (int attempt = 1; ; attempt++) {
            final String baseName = attempt == 1
                    ? prefix + "_" + timestamp
                    : prefix + "_" + timestamp + "-" + attempt;
            final Path primary = outputDir.resolve(baseName + format.primaryExtension());
            final Path secondary = format == ProfileFormat.JFR_COLLAPSED
                    ? outputDir.resolve(baseName + ".collapsed.txt")
                    : null;
            if (!isPathOccupied(primary) && (secondary == null || !isPathOccupied(secondary))) {
                allocatedFiles.add(primary);
                if (secondary != null) {
                    allocatedFiles.add(secondary);
                }
                return new OutputFiles(primary, secondary);
            }
        }
    }

    private boolean isPathOccupied(final Path path) {
        return allocatedFiles.contains(path) || Files.exists(path);
    }

    private static boolean hasSamplingParametersChanged(final ActiveSession session,
                                                        final ProfilerSettings settings) {
        return session.event() != settings.event()
                || session.intervalMs() != settings.intervalMs()
                || session.format() != settings.format();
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

    private static String unavailableMessage(final ProfilerBackend.Availability availability) {
        final String detail = availability.detail();
        return detail != null && !detail.isBlank() ? detail : "性能分析后端不可用";
    }

    private static String describeError(final Throwable throwable) {
        final String message = throwable.getMessage();
        if (message != null && !message.isBlank()) {
            return message;
        }
        return throwable.getClass().getSimpleName();
    }

    private static String formatFileNames(final List<Path> files) {
        if (files.isEmpty()) {
            return "(无文件)";
        }
        return files.stream()
                .map(path -> path.getFileName() != null ? path.getFileName().toString() : path.toString())
                .collect(Collectors.joining(", "));
    }

    private record OutputFiles(Path primaryFile, Path secondaryFile) {
    }
}

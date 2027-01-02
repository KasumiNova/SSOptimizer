package github.kasuminova.ssoptimizer.common.diagnostics;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.profiler.GameFlowPhase;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import github.kasuminova.ssoptimizer.common.runtime.GameLoadingState;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.management.ThreadInfo;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * 逻辑线程与渲染线程无响应看门狗。
 * 启动加载阶段（STARTUP）不触发监测；进入主菜单后的游戏主循环中若任一线程持续无响应超过配置阈值，
 * 自动输出完整线程堆栈、设备信息与日志尾部片段至 {@code logs/ssoptimizer-freeze/}。
 */
public final class FreezeWatchdog {

    private static final Logger LOGGER = Logger.getLogger(FreezeWatchdog.class);

    private static final String REPORT_SUBDIR      = "ssoptimizer-freeze";
    private static final String REPORT_PREFIX      = "freeze-";
    private static final String REPORT_SUFFIX      = ".log";
    private static final String GAME_LOG_FILE_NAME = "starsector.log";

    private static final DateTimeFormatter FILE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT);

    private static final String WATCHDOG_THREAD_NAME      = "SSOptimizer-FreezeWatchdog";
    private static final long   POLL_INTERVAL_MILLIS      = 1_000L;
    private static final int    MAX_RETAINED_REPORT_FILES = 20;

    private static final Object        LIFECYCLE_LOCK = new Object();
    private static final AtomicInteger SUSPEND_DEPTH  = new AtomicInteger();

    private static volatile @Nullable Supplier<@Nullable RenderHealthSnapshot> renderHealthSupplier;

    private static volatile @Nullable Thread logicThread;

    private static volatile boolean hasLogicHeartbeat;
    private static volatile long    lastLogicHeartbeatNanos;

    private static volatile boolean          running;
    private static volatile @Nullable Thread watchdogThread;

    private FreezeWatchdog() {
    }

    public static void configureRenderHealthSupplier(final @Nullable Supplier<@Nullable RenderHealthSnapshot> supplier) {
        renderHealthSupplier = supplier;
    }

    public static @Nullable Thread currentLogicThread() {
        return logicThread;
    }

    public static @Nullable RenderHealthSnapshot captureRenderHealth() {
        final Supplier<@Nullable RenderHealthSnapshot> supplier = renderHealthSupplier;
        return supplier != null ? supplier.get() : null;
    }

    /**
     * 崩溃弹窗或紧急恢复期间暂停无响应监测，支持嵌套调用。
     */
    public static void suspendMonitoring() {
        SUSPEND_DEPTH.incrementAndGet();
    }

    /**
     * 解除一次无响应监测暂停并在逻辑线程刷新心跳。
     */
    public static void resumeMonitoring() {
        final int remaining = SUSPEND_DEPTH.updateAndGet(current -> current > 0 ? current - 1 : 0);
        if (remaining == 0) {
            heartbeatLogicThread();
        }
    }

    /**
     * 绑定当前游戏主线程并启动后台监测守护线程（仅在 AppDriver.begin() 入口调用）。
     */
    public static void onGameLoopStart() {
        synchronized (LIFECYCLE_LOCK) {
            logicThread = Thread.currentThread();
            lastLogicHeartbeatNanos = System.nanoTime();
            hasLogicHeartbeat = true;
            final Thread existing = watchdogThread;
            if (running && existing != null && existing.isAlive()) {
                return;
            }
            running = true;
            final Thread thread = new Thread(FreezeWatchdog::watchLoop, WATCHDOG_THREAD_NAME);
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY);
            watchdogThread = thread;
            thread.start();
        }
    }

    /**
     * 游戏主循环退出时停止监测线程。
     */
    public static void onGameLoopStop() {
        synchronized (LIFECYCLE_LOCK) {
            running = false;
            final Thread current = watchdogThread;
            watchdogThread = null;
            if (current != null) {
                current.interrupt();
            }
            logicThread = null;
            hasLogicHeartbeat = false;
        }
    }

    /**
     * 更新逻辑线程心跳时间戳（零分配）。
     * 仅限逻辑主线程调用，其他线程调用会被忽略，防止后台线程误刷新逻辑线程存活状态。
     */
    public static void heartbeatLogicThread() {
        if (Thread.currentThread() != logicThread) {
            return;
        }
        lastLogicHeartbeatNanos = System.nanoTime();
        hasLogicHeartbeat = true;
    }

    /**
     * 游戏根阶段切换时在逻辑线程刷新心跳，避免将启动加载耗时带入新阶段计时。
     */
    public static void onEnterRootPhase(final @Nullable GameFlowPhase phase) {
        if (phase != null && Thread.currentThread() == logicThread) {
            lastLogicHeartbeatNanos = System.nanoTime();
            hasLogicHeartbeat = true;
        }
    }

    private static void watchLoop() {
        final Thread self = Thread.currentThread();
        final FreezeWatchdogState state = new FreezeWatchdogState();
        while (running && watchdogThread == self) {
            try {
                Thread.sleep(POLL_INTERVAL_MILLIS);
            } catch (final InterruptedException e) {
                if (!running || watchdogThread != self) {
                    return;
                }
                continue;
            }
            if (!running || watchdogThread != self) {
                return;
            }
            try {
                evaluateTick(state);
            } catch (final Throwable t) {
                LOGGER.warn("[SSOptimizer] 无响应监测周期执行异常", t);
            }
        }
    }

    private static void evaluateTick(final FreezeWatchdogState state) {
        final boolean enabled = SsoConfig.getBoolean(SsoConfigSchema.DIAGNOSTICS_FREEZE_WATCHDOG);
        final int thresholdSeconds = Math.max(1, SsoConfig.getInt(SsoConfigSchema.DIAGNOSTICS_FREEZE_THRESHOLD_SECONDS));
        final long thresholdNanos = thresholdSeconds * 1_000_000_000L;
        final boolean monitoringActive = isMonitoringPhaseActive();

        final Supplier<@Nullable RenderHealthSnapshot> supplier = renderHealthSupplier;
        final RenderHealthSnapshot renderHealth = supplier != null ? supplier.get() : null;
        final long nowNanos = System.nanoTime();
        final boolean logicHeartbeatRecorded = hasLogicHeartbeat;
        final long logicHeartbeatNanos = lastLogicHeartbeatNanos;

        final FreezeWatchdogState.SampleInput input = new FreezeWatchdogState.SampleInput(
                enabled,
                monitoringActive,
                thresholdNanos,
                logicHeartbeatRecorded,
                logicHeartbeatNanos,
                renderHealth != null,
                renderHealth != null && renderHealth.renderThreadAlive(),
                renderHealth != null && renderHealth.shutdownRequested(),
                renderHealth != null && renderHealth.taskActive(),
                renderHealth != null ? renderHealth.activeTaskStartedNanos() : 0L
        );

        final FreezeWatchdogState.Decision decision = state.evaluate(nowNanos, input);
        if (decision instanceof FreezeWatchdogState.Decision.EmitReport emit) {
            emitFreezeReport(emit, thresholdSeconds, renderHealth);
            state.markEvaluateAnchor(System.nanoTime());
        } else if (decision instanceof FreezeWatchdogState.Decision.Recovered recovered) {
            LOGGER.info(String.format(
                    Locale.ROOT,
                    "[SSOptimizer] 游戏已从长时间无响应恢复（原因=%s，总持续 %.2fs，已生成 %d 份诊断报告）",
                    recovered.previousKind().displayLabel(),
                    recovered.totalFreezeNanos() / 1_000_000_000.0,
                    recovered.emittedSamples()
            ));
        }
    }

    private static boolean isMonitoringPhaseActive() {
        if (SUSPEND_DEPTH.get() > 0 || !GameLoadingState.isLoadingFinished()) {
            return false;
        }
        final GameFlowPhase rootPhase = GameFrameTelemetry.currentRootPhase();
        return rootPhase != null
                && rootPhase != GameFlowPhase.STARTUP
                && rootPhase != GameFlowPhase.EXIT;
    }

    private static void emitFreezeReport(final FreezeWatchdogState.Decision.EmitReport decision,
                                         final int thresholdSeconds,
                                         final @Nullable RenderHealthSnapshot renderHealth) {
        final Instant now = Instant.now();
        final Thread currentLogicThread = logicThread;
        final FreezeReportFormatter.CapturedThreads threads = FreezeReportFormatter.captureThreads();
        final GameFrameTelemetry.RuntimeDiagnosticSnapshot runtime = GameFrameTelemetry.captureDiagnosticSnapshot();
        final Path logsDir = resolveLogsDirectory();
        final LogTailReader.TailResult logTail = LogTailReader.readTail(
                logsDir.resolve(GAME_LOG_FILE_NAME),
                LogTailReader.DEFAULT_MAX_LINES,
                LogTailReader.DEFAULT_MAX_BYTES
        );
        final String report = FreezeReportFormatter.formatReport(
                now,
                decision,
                thresholdSeconds,
                currentLogicThread,
                renderHealth,
                runtime,
                threads,
                logTail
        );

        final Path reportDir = logsDir.resolve(REPORT_SUBDIR);
        final Path reportFile = allocateReportPath(reportDir, now, decision);
        try {
            AtomicFileWriter.write(reportFile, report, false);
            pruneOldReports(reportDir);
            logFreezeWarning(decision, currentLogicThread, renderHealth, threads, reportFile);
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 写入无响应诊断报告失败: " + reportFile, e);
            logFreezeWarning(decision, currentLogicThread, renderHealth, threads, null);
        }
    }

    private static void logFreezeWarning(final FreezeWatchdogState.Decision.EmitReport decision,
                                         final @Nullable Thread currentLogicThread,
                                         final @Nullable RenderHealthSnapshot renderHealth,
                                         final FreezeReportFormatter.CapturedThreads threads,
                                         final @Nullable Path reportFile) {
        final StringBuilder msg = new StringBuilder(256);
        msg.append("[SSOptimizer] 检测到游戏长时间无响应: ").append(decision.kind().displayLabel())
                .append("（第 ").append(decision.sampleIndex()).append(" 次采样，逻辑无响应=")
                .append(String.format(Locale.ROOT, "%.1fs", decision.logicStallNanos() / 1_000_000_000.0));
        if (renderHealth != null && renderHealth.taskActive()) {
            msg.append("，渲染任务 ").append(renderHealth.activeTaskKind())
                    .append(" 已执行=")
                    .append(String.format(Locale.ROOT, "%.1fs", decision.renderStallNanos() / 1_000_000_000.0));
        }
        msg.append("）");
        if (!threads.deadlockedThreadIds().isEmpty()) {
            msg.append(" [检测到 ").append(threads.deadlockedThreadIds().size()).append(" 条死锁线程]");
        }
        if (currentLogicThread != null) {
            final ThreadInfo logicInfo = threads.byId().get(currentLogicThread.threadId());
            if (logicInfo != null) {
                msg.append(" | 逻辑线程: ").append(FreezeReportFormatter.formatTopFramesSummary(logicInfo, 3));
            }
        }
        final Thread renderThread = renderHealth != null ? renderHealth.renderThread() : null;
        if (renderThread != null
                && decision.kind() != FreezeWatchdogState.FreezeKind.LOGIC_THREAD) {
            final ThreadInfo renderInfo = threads.byId().get(renderThread.threadId());
            if (renderInfo != null) {
                msg.append(" | 渲染线程: ").append(FreezeReportFormatter.formatTopFramesSummary(renderInfo, 3));
            }
        }
        if (reportFile != null) {
            msg.append(" | 详细报告: ").append(reportFile);
        }
        LOGGER.warn(msg.toString());
    }

    private static Path resolveLogsDirectory() {
        final String configured = System.getProperty("com.fs.starfarer.settings.paths.logs");
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }
        final Path fallbackLogs = Path.of("logs").toAbsolutePath().normalize();
        if (Files.isDirectory(fallbackLogs)) {
            return fallbackLogs;
        }
        return Path.of(".").toAbsolutePath().normalize();
    }

    private static Path allocateReportPath(final Path reportDir,
                                           final Instant timestamp,
                                           final FreezeWatchdogState.Decision.EmitReport decision) {
        final long stallSec = Math.max(1L, decision.totalFreezeNanos() / 1_000_000_000L);
        final String base = REPORT_PREFIX
                + FILE_TIMESTAMP.format(timestamp.atZone(ZoneId.systemDefault()))
                + "-" + decision.kind().fileTag()
                + "-" + stallSec + "s";
        Path candidate = reportDir.resolve(base + REPORT_SUFFIX);
        int seq = 1;
        while (Files.exists(candidate)) {
            candidate = reportDir.resolve(base + "-" + (++seq) + REPORT_SUFFIX);
        }
        return candidate;
    }

    private static void pruneOldReports(final Path reportDir) {
        if (!Files.isDirectory(reportDir)) {
            return;
        }
        final List<ReportEntry> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.list(reportDir)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> {
                        final Path fileName = path.getFileName();
                        if (fileName == null) {
                            return false;
                        }
                        final String name = fileName.toString();
                        return name.startsWith(REPORT_PREFIX) && name.endsWith(REPORT_SUFFIX);
                    })
                    .forEach(path -> entries.add(new ReportEntry(path, readModifiedTime(path))));
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 遍历无响应诊断报告目录失败: " + reportDir, e);
            return;
        }
        if (entries.size() <= MAX_RETAINED_REPORT_FILES) {
            return;
        }
        entries.sort(Comparator.comparing(ReportEntry::modifiedTime)
                .thenComparing(entry -> {
                    final Path fileName = entry.path().getFileName();
                    return fileName != null ? fileName.toString() : "";
                }));
        final int excess = entries.size() - MAX_RETAINED_REPORT_FILES;
        for (int i = 0; i < excess; i++) {
            final Path stale = entries.get(i).path();
            try {
                Files.deleteIfExists(stale);
            } catch (final IOException e) {
                LOGGER.warn("[SSOptimizer] 清理过期无响应诊断报告失败: " + stale, e);
            }
        }
    }

    private static FileTime readModifiedTime(final Path path) {
        try {
            return Files.getLastModifiedTime(path);
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 读取无响应诊断报告修改时间失败: " + path, e);
            return FileTime.fromMillis(0L);
        }
    }

    private record ReportEntry(Path path, FileTime modifiedTime) {
    }

}

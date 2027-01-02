package github.kasuminova.ssoptimizer.common.diagnostics.crash;

import github.kasuminova.ssoptimizer.common.diagnostics.FreezeReportFormatter;
import github.kasuminova.ssoptimizer.common.diagnostics.FreezeWatchdog;
import github.kasuminova.ssoptimizer.common.diagnostics.RenderHealthSnapshot;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import org.apache.log4j.Appender;
import org.apache.log4j.Logger;
import org.apache.log4j.WriterAppender;
import org.jspecify.annotations.Nullable;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class CrashReportExporter {

    private static final Logger LOGGER = Logger.getLogger(CrashReportExporter.class);

    private static final String CRASH_REPORTS_DIR_NAME = "crash-reports";
    private static final String GAME_LOG_NAME          = "starsector.log";

    private static final String REPORT_PREFIX = "crash-";
    private static final String ZIP_SUFFIX    = ".zip";
    private static final String TXT_SUFFIX    = ".txt";

    private static final int  MAX_RETAINED_REPORTS   = 30;
    private static final int  MAX_COLLISION_ATTEMPTS = 1000;
    private static final long MAX_SINGLE_LOG_BYTES   = 128L * 1024L * 1024L;

    private static final DateTimeFormatter FILE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT);

    private CrashReportExporter() {
    }

    public sealed interface ExportResult permits ExportResult.Exported, ExportResult.Failed {

        record Exported(Path reportFile, Path reportsDir, boolean archiveFormat) implements ExportResult {
        }

        record Failed(Path reportsDir, String reason) implements ExportResult {
        }

    }

    public static ExportResult export(final CrashScenario scenario,
                                      final @Nullable String stateClassName,
                                      final @Nullable String extraSummary,
                                      final @Nullable Throwable throwable,
                                      final int recoveryCount) {
        final Instant now = Instant.now();
        final Path reportsDir = resolveCrashReportsDirectory();
        try {
            flushLog4jAppenders();

            final Path logsDir = resolveLogsDirectory();
            final RenderHealthSnapshot renderHealth = FreezeWatchdog.captureRenderHealth();
            final Thread logicThread = FreezeWatchdog.currentLogicThread();
            final GameFrameTelemetry.RuntimeDiagnosticSnapshot runtime = GameFrameTelemetry.captureDiagnosticSnapshot();

            FreezeReportFormatter.CapturedThreads threads = null;
            if (!CrashGuardPolicy.isFatalVmError(throwable)) {
                try {
                    threads = FreezeReportFormatter.captureThreads();
                } catch (final Throwable t) {
                    LOGGER.warn("[SSOptimizer] 崩溃导出采集线程堆栈失败", t);
                }
            }

            final String reportText = CrashReportFormatter.format(new CrashReportFormatter.ReportInput(
                    now,
                    scenario,
                    stateClassName,
                    extraSummary,
                    throwable,
                    recoveryCount,
                    Thread.currentThread(),
                    logicThread,
                    renderHealth,
                    runtime,
                    threads,
                    CrashReportFormatter.collectEnabledGameMods(),
                    CrashReportFormatter.collectSsoMods(),
                    CrashReportFormatter.detectCpuModel()
            ));

            Files.createDirectories(reportsDir);

            try {
                final Path zipFile = createArchiveReport(reportsDir, logsDir, now, scenario, reportText);
                pruneOldReports(reportsDir);
                LOGGER.info("[SSOptimizer] 崩溃报告已导出至: " + zipFile);
                return new ExportResult.Exported(zipFile, reportsDir, true);
            } catch (final Throwable archiveFailure) {
                LOGGER.error("[SSOptimizer] 打包崩溃报告压缩包失败，尝试写入纯文本崩溃报告", archiveFailure);
                final Path txtFile = writePlainTextFallback(reportsDir, now, scenario, reportText);
                pruneOldReports(reportsDir);
                LOGGER.info("[SSOptimizer] 纯文本崩溃报告已导出至: " + txtFile);
                return new ExportResult.Exported(txtFile, reportsDir, false);
            }
        } catch (final Throwable exportFailure) {
            LOGGER.error("[SSOptimizer] 导出崩溃报告失败: " + reportsDir, exportFailure);
            return new ExportResult.Failed(reportsDir,
                    exportFailure.getMessage() != null ? exportFailure.getMessage() : exportFailure.getClass().getSimpleName());
        }
    }

    public static Path resolveCrashReportsDirectory() {
        final String standaloneGame = System.getProperty("ssoptimizer.standalone.game");
        if (standaloneGame != null && !standaloneGame.isBlank()) {
            return Path.of(standaloneGame).toAbsolutePath().normalize().resolve(CRASH_REPORTS_DIR_NAME);
        }
        final String configuredLogs = System.getProperty("com.fs.starfarer.settings.paths.logs");
        if (configuredLogs != null && !configuredLogs.isBlank()) {
            final Path logsPath = Path.of(configuredLogs).toAbsolutePath().normalize();
            final Path parent = logsPath.getParent();
            if (parent != null) {
                return parent.resolve(CRASH_REPORTS_DIR_NAME);
            }
            return logsPath.resolve(CRASH_REPORTS_DIR_NAME);
        }
        return Path.of(CRASH_REPORTS_DIR_NAME).toAbsolutePath().normalize();
    }

    public static String formatArchiveFileName(final Instant timestamp,
                                               final ZoneId zoneId,
                                               final CrashScenario scenario,
                                               final int sequence,
                                               final String suffix) {
        final String base = REPORT_PREFIX
                + FILE_TIMESTAMP.format(timestamp.atZone(zoneId))
                + "-" + scenario.fileTag();
        return sequence <= 1 ? base + suffix : base + "-" + sequence + suffix;
    }

    private static Path createArchiveReport(final Path reportsDir,
                                            final Path logsDir,
                                            final Instant now,
                                            final CrashScenario scenario,
                                            final String reportText)
            throws IOException {
        final ZoneId zone = ZoneId.systemDefault();
        for (int seq = 1; seq <= MAX_COLLISION_ATTEMPTS; seq++) {
            final Path candidate = reportsDir.resolve(formatArchiveFileName(now, zone, scenario, seq, ZIP_SUFFIX));
            boolean created = false;
            try (var rawOut = Files.newOutputStream(candidate, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                 var bufOut = new BufferedOutputStream(rawOut, 64 * 1024);
                 var zip = new ZipOutputStream(bufOut, StandardCharsets.UTF_8)) {
                created = true;
                zip.setLevel(Deflater.DEFAULT_COMPRESSION);
                writeTextEntry(zip, "crash-report.txt", reportText);
                addFileIfReadable(zip, logsDir.resolve(GAME_LOG_NAME), "logs/" + GAME_LOG_NAME);
                addLauncherLogIfPresent(zip);
                addRecentHsErrIfPresent(zip, logsDir);
                addConfigFileIfPresent(zip);
                zip.finish();
                return candidate;
            } catch (final FileAlreadyExistsException ignored) {
                // 同秒已存在同名崩溃报告时递增序号重试。
            } catch (final Throwable failure) {
                if (created) {
                    try {
                        Files.deleteIfExists(candidate);
                    } catch (final IOException deleteFailure) {
                        LOGGER.warn("[SSOptimizer] 清理未完成的崩溃报告压缩包失败: " + candidate, deleteFailure);
                    }
                }
                if (failure instanceof IOException io) {
                    throw io;
                }
                throw new IOException("写入崩溃报告压缩包失败: " + candidate, failure);
            }
        }
        throw new IOException("无法分配唯一的崩溃报告压缩包路径: " + reportsDir);
    }

    private static Path writePlainTextFallback(final Path reportsDir,
                                               final Instant now,
                                               final CrashScenario scenario,
                                               final String reportText)
            throws IOException {
        final ZoneId zone = ZoneId.systemDefault();
        for (int seq = 1; seq <= MAX_COLLISION_ATTEMPTS; seq++) {
            final Path candidate = reportsDir.resolve(formatArchiveFileName(now, zone, scenario, seq, TXT_SUFFIX));
            try {
                Files.writeString(candidate, reportText, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                return candidate;
            } catch (final FileAlreadyExistsException ignored) {
                // 同秒已存在同名文件时递增序号重试。
            }
        }
        throw new IOException("无法分配唯一的纯文本崩溃报告路径: " + reportsDir);
    }

    private static void writeTextEntry(final ZipOutputStream zip, final String entryName, final String content)
            throws IOException {
        zip.putNextEntry(new ZipEntry(entryName));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static void addLauncherLogIfPresent(final ZipOutputStream zip) throws IOException {
        final String launcherLogProp = System.getProperty("ssoptimizer.launcher.log");
        if (launcherLogProp == null || launcherLogProp.isBlank()) {
            return;
        }
        final Path launcherLog = Path.of(launcherLogProp).toAbsolutePath().normalize();
        if (Files.isRegularFile(launcherLog)) {
            addFileIfReadable(zip, launcherLog, "logs/" + launcherLog.getFileName());
        }
    }

    private static void addRecentHsErrIfPresent(final ZipOutputStream zip, final Path logsDir) throws IOException {
        if (!Files.isDirectory(logsDir)) {
            return;
        }
        final long pid = ProcessHandle.current().pid();
        final Path exactHsErr = logsDir.resolve("hs_err_pid" + pid + ".log");
        if (Files.isRegularFile(exactHsErr)) {
            addFileIfReadable(zip, exactHsErr, "logs/" + exactHsErr.getFileName());
        }
    }

    private static void addConfigFileIfPresent(final ZipOutputStream zip) throws IOException {
        final String configProp = System.getProperty("ssoptimizer.config.file");
        if (configProp == null || configProp.isBlank()) {
            return;
        }
        final Path configPath = Path.of(configProp).toAbsolutePath().normalize();
        if (Files.isRegularFile(configPath)) {
            addFileIfReadable(zip, configPath, "config/" + configPath.getFileName());
        }
    }

    private static void addFileIfReadable(final ZipOutputStream zip, final @Nullable Path source, final String entryName)
            throws IOException {
        if (source == null || !Files.isRegularFile(source)) {
            return;
        }
        final InputStream opened;
        final long fileSize;
        try {
            fileSize = Files.size(source);
            opened = Files.newInputStream(source);
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 打开崩溃附件失败，已跳过 " + source + ": " + e.getMessage());
            return;
        }

        boolean entryOpened = false;
        try (InputStream in = opened) {
            zip.putNextEntry(new ZipEntry(entryName));
            entryOpened = true;
            if (fileSize > MAX_SINGLE_LOG_BYTES) {
                long skipRemaining = fileSize - MAX_SINGLE_LOG_BYTES;
                while (skipRemaining > 0L) {
                    final long skipped = in.skip(skipRemaining);
                    if (skipped <= 0L) {
                        break;
                    }
                    skipRemaining -= skipped;
                }
                final byte[] notice = ("[SSOptimizer] 日志超过 128 MiB，已保留尾部 128 MiB 内容\n")
                        .getBytes(StandardCharsets.UTF_8);
                zip.write(notice);
            }
            final byte[] buffer = new byte[32 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                zip.write(buffer, 0, read);
            }
        } finally {
            if (entryOpened) {
                zip.closeEntry();
            }
        }
    }

    private static void flushLog4jAppenders() {
        try {
            final Logger root = Logger.getRootLogger();
            if (root == null) {
                return;
            }
            @SuppressWarnings("unchecked") final Enumeration<Appender> appenders = root.getAllAppenders();
            while (appenders != null && appenders.hasMoreElements()) {
                final Appender appender = appenders.nextElement();
                if (appender instanceof WriterAppender writerAppender) {
                    writerAppender.setImmediateFlush(true);
                }
            }
            // 输出一条诊断日志触发已开启 immediateFlush 的 WriterAppender 将既有缓冲刷入文件。
            LOGGER.info("[SSOptimizer] 正在导出崩溃报告，刷新日志缓冲区...");
        } catch (final Throwable t) {
            LOGGER.debug("[SSOptimizer] 刷新 log4j 输出流状态时出现异常: " + t.getMessage());
        }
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

    private static void pruneOldReports(final Path reportsDir) {
        if (!Files.isDirectory(reportsDir)) {
            return;
        }
        final List<ReportEntry> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.list(reportsDir)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> {
                        final Path fileName = path.getFileName();
                        if (fileName == null) {
                            return false;
                        }
                        final String name = fileName.toString();
                        return name.startsWith(REPORT_PREFIX)
                                && (name.endsWith(ZIP_SUFFIX) || name.endsWith(TXT_SUFFIX));
                    })
                    .forEach(path -> entries.add(new ReportEntry(path, readModifiedTime(path))));
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 遍历崩溃报告目录失败: " + reportsDir, e);
            return;
        }
        if (entries.size() <= MAX_RETAINED_REPORTS) {
            return;
        }
        entries.sort(Comparator.comparing(ReportEntry::modifiedTime)
                .thenComparing(entry -> {
                    final Path fileName = entry.path().getFileName();
                    return fileName != null ? fileName.toString() : "";
                }));
        final int excess = entries.size() - MAX_RETAINED_REPORTS;
        for (int i = 0; i < excess; i++) {
            final Path stale = entries.get(i).path();
            try {
                Files.deleteIfExists(stale);
            } catch (final IOException e) {
                LOGGER.warn("[SSOptimizer] 清理过期崩溃报告失败: " + stale, e);
            }
        }
    }

    private static FileTime readModifiedTime(final Path path) {
        try {
            return Files.getLastModifiedTime(path);
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 读取崩溃报告修改时间失败: " + path, e);
            return FileTime.fromMillis(0L);
        }
    }

    private record ReportEntry(Path path, FileTime modifiedTime) {
    }

}

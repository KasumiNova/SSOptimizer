package github.kasuminova.ssoptimizer.common.profiler;

import jdk.jfr.FlightRecorder;
import jdk.jfr.Recording;
import org.apache.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 基于 Java 内置 JDK Flight Recorder ({@code jdk.jfr}) 的跨平台性能采样后端实现。
 * 主要用于 Windows 平台及 Async Profiler 不可用的运行环境；由 {@link ProfilerRecorder} 串行调用。
 */
public final class JfrProfilerBackend implements ProfilerBackend {
    private static final Logger LOGGER = Logger.getLogger(JfrProfilerBackend.class);
    private static final long MAX_RECORDING_SIZE_BYTES = 256L * 1024L * 1024L;

    private Recording activeRecording;
    private ProfileEvent activeEvent = ProfileEvent.CPU;
    private int activeIntervalMs = 1;

    @Override
    public Availability availability() {
        try {
            if (!FlightRecorder.isAvailable()) {
                return Availability.unavailable("当前 JVM 未启用 JDK Flight Recorder");
            }
            final String label = "JDK Flight Recorder (Java " + Runtime.version().feature() + ")";
            return Availability.available(label);
        } catch (final LinkageError | RuntimeException e) {
            return Availability.unavailable("JDK Flight Recorder 不可用: " + e.getMessage());
        }
    }

    @Override
    public void start(final ProfileEvent event,
                      final int intervalMs,
                      final ProfileFormat format,
                      final Path primaryFile) throws IOException {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(primaryFile, "primaryFile");
        if (intervalMs <= 0) {
            throw new IllegalArgumentException("采样间隔必须大于 0 ms，实际: " + intervalMs);
        }

        final Path normalizedPrimary = primaryFile.toAbsolutePath().normalize();
        final Path parent = normalizedPrimary.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        closeActiveRecordingQuietly();

        final Recording recording = new Recording();
        try {
            configureRecording(recording, event, intervalMs);
            recording.start();
        } catch (final RuntimeException e) {
            recording.close();
            throw new IOException("启动 JFR 性能录制失败: " + e.getMessage(), e);
        }

        activeRecording = recording;
        activeEvent = event;
        activeIntervalMs = intervalMs;
    }

    @Override
    public List<Path> stop(final ProfileFormat format,
                           final Path primaryFile,
                           final Path secondaryFile) throws IOException {
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(primaryFile, "primaryFile");

        final Recording recording = activeRecording;
        final ProfileEvent event = activeEvent;
        final int intervalMs = activeIntervalMs;
        activeRecording = null;
        if (recording == null) {
            throw new IOException("当前没有正在运行的 JFR 录制会话");
        }

        final Path normalizedPrimary = primaryFile.toAbsolutePath().normalize();
        final Path primaryParent = normalizedPrimary.getParent();

        try {
            if (primaryParent != null) {
                Files.createDirectories(primaryParent);
            }
            recording.stop();
            return switch (format) {
                case JFR -> {
                    recording.dump(normalizedPrimary);
                    yield List.of(normalizedPrimary);
                }
                case JFR_COLLAPSED -> exportJfrAndCollapsed(
                        recording, event, intervalMs, normalizedPrimary, secondaryFile);
                case HTML -> exportFlameGraphHtml(
                        recording, event, intervalMs, normalizedPrimary, primaryParent);
            };
        } finally {
            recording.close();
        }
    }

    static void configureRecording(final Recording recording, final ProfileEvent event, final int intervalMs) {
        final Duration period = Duration.ofMillis(intervalMs);
        recording.setName("SSOptimizer-" + event.configValue());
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
                recording.enable("jdk.ObjectAllocationSample")
                        .with("throttle", allocThrottleRate(intervalMs))
                        .withStackTrace();
                recording.enable("jdk.GarbageCollection").withThreshold(Duration.ZERO);
            }
            case LOCK -> {
                recording.enable("jdk.JavaMonitorEnter").withThreshold(period).withStackTrace();
                recording.enable("jdk.ThreadPark").withThreshold(period).withStackTrace();
            }
        }
    }

    static String allocThrottleRate(final int intervalMs) {
        final int rate = Math.max(50, 300 / Math.max(1, intervalMs));
        return rate + "/s";
    }

    static String unitLabel(final ProfileEvent event) {
        return switch (event) {
            case CPU, WALL -> "samples";
            case ALLOC -> "bytes";
            case LOCK -> "ns";
        };
    }

    private static List<Path> exportJfrAndCollapsed(final Recording recording,
                                                    final ProfileEvent event,
                                                    final int intervalMs,
                                                    final Path normalizedPrimary,
                                                    final Path secondaryFile) throws IOException {
        recording.dump(normalizedPrimary);
        final List<Path> exported = new ArrayList<>(2);
        exported.add(normalizedPrimary);

        if (secondaryFile != null) {
            final Path normalizedSecondary = secondaryFile.toAbsolutePath().normalize();
            try {
                final List<JfrCollapsedExporter.StackSample> samples =
                        JfrCollapsedExporter.collectSamples(normalizedPrimary, event, intervalMs);
                JfrCollapsedExporter.writeCollapsedFile(samples, normalizedSecondary);
                exported.add(normalizedSecondary);
            } catch (final IOException | RuntimeException e) {
                LOGGER.warn("[SSO-Profiler] 从 JFR 导出折叠栈文本失败: " + normalizedSecondary, e);
                final String reason = e.getMessage() != null && !e.getMessage().isBlank()
                        ? e.getMessage()
                        : e.getClass().getSimpleName();
                throw new IOException("导出折叠栈文本失败: " + reason
                        + "（主 JFR 文件已保存: " + normalizedPrimary.getFileName() + "）", e);
            }
        }
        return List.copyOf(exported);
    }

    private static List<Path> exportFlameGraphHtml(final Recording recording,
                                                   final ProfileEvent event,
                                                   final int intervalMs,
                                                   final Path normalizedPrimary,
                                                   final Path primaryParent) throws IOException {
        final Path tempDir = primaryParent != null ? primaryParent : Path.of(".");
        final Path tempJfr = Files.createTempFile(tempDir, ".sso-jfr-", ".jfr");
        try {
            recording.dump(tempJfr);
            final List<JfrCollapsedExporter.StackSample> samples =
                    JfrCollapsedExporter.collectSamples(tempJfr, event, intervalMs);
            final String title = "SSOptimizer JFR Flame Graph (" + event.configValue() + ", " + intervalMs + "ms)";
            JfrFlameGraphHtmlWriter.writeHtml(samples, title, unitLabel(event), normalizedPrimary);
            return List.of(normalizedPrimary);
        } finally {
            try {
                Files.deleteIfExists(tempJfr);
            } catch (final IOException e) {
                LOGGER.warn("[SSO-Profiler] 清理临时 JFR 文件失败: " + tempJfr, e);
            }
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
}

package github.kasuminova.ssoptimizer.common.profiler;

import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 将 JFR 记录文件中的样本事件聚合为标准折叠栈格式（{@code stack weight}）。
 */
final class JfrCollapsedExporter {
    private static final String EVENT_EXECUTION_SAMPLE = "jdk.ExecutionSample";
    private static final String EVENT_NATIVE_METHOD_SAMPLE = "jdk.NativeMethodSample";
    private static final String EVENT_OBJECT_ALLOCATION_SAMPLE = "jdk.ObjectAllocationSample";
    private static final String EVENT_OBJECT_ALLOCATION_IN_TLAB = "jdk.ObjectAllocationInNewTLAB";
    private static final String EVENT_OBJECT_ALLOCATION_OUTSIDE_TLAB = "jdk.ObjectAllocationOutsideTLAB";
    private static final String EVENT_JAVA_MONITOR_ENTER = "jdk.JavaMonitorEnter";
    private static final String EVENT_JAVA_MONITOR_WAIT = "jdk.JavaMonitorWait";
    private static final String EVENT_THREAD_PARK = "jdk.ThreadPark";
    private static final String EVENT_THREAD_SLEEP = "jdk.ThreadSleep";

    private JfrCollapsedExporter() {
    }

    /**
     * 读取指定 JFR 文件并按目标采样事件类型聚合折叠栈权重，返回按权重降序排列的样本列表。
     */
    static List<StackSample> collectSamples(final Path jfrFile,
                                            final ProfileEvent event,
                                            final int intervalMs) throws IOException {
        Objects.requireNonNull(jfrFile, "jfrFile");
        Objects.requireNonNull(event, "event");
        final int safeIntervalMs = Math.max(1, intervalMs);
        final Map<String, Long> totals = new LinkedHashMap<>();

        try (RecordingFile recordingFile = new RecordingFile(jfrFile)) {
            while (recordingFile.hasMoreEvents()) {
                final RecordedEvent recorded = recordingFile.readEvent();
                final long weight = sampleWeight(recorded, event, safeIntervalMs);
                if (weight <= 0L) {
                    continue;
                }
                final String stack = formatStack(recorded);
                if (stack == null) {
                    continue;
                }
                totals.merge(stack, weight, Long::sum);
            }
        }

        return sortSamples(totals);
    }

    /**
     * 将样本列表按标准折叠栈文本格式写出到指定文件。
     */
    static void writeCollapsedFile(final List<StackSample> samples, final Path outputFile) throws IOException {
        Objects.requireNonNull(samples, "samples");
        Objects.requireNonNull(outputFile, "outputFile");
        final Path parent = outputFile.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (BufferedWriter writer = Files.newBufferedWriter(outputFile, StandardCharsets.UTF_8)) {
            for (final StackSample sample : samples) {
                writer.write(sample.stack());
                writer.write(' ');
                writer.write(Long.toString(sample.weight()));
                writer.newLine();
            }
        }
    }

    static List<StackSample> sortSamples(final Map<String, Long> totals) {
        final List<StackSample> result = new ArrayList<>(totals.size());
        for (final Map.Entry<String, Long> entry : totals.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0L) {
                result.add(new StackSample(entry.getKey(), entry.getValue()));
            }
        }
        result.sort(Comparator.comparingLong(StackSample::weight).reversed()
                .thenComparing(StackSample::stack));
        return List.copyOf(result);
    }

    static long sampleWeight(final RecordedEvent recorded, final ProfileEvent event, final int intervalMs) {
        final String typeName = recorded.getEventType().getName();
        return switch (event) {
            case CPU -> isCpuSample(typeName) ? 1L : 0L;
            case WALL -> {
                if (isCpuSample(typeName)) {
                    yield 1L;
                }
                if (isBlockingEvent(typeName)) {
                    final Duration duration = recorded.getDuration();
                    final long millis = duration != null ? duration.toMillis() : 0L;
                    yield Math.max(1L, Math.round((double) millis / intervalMs));
                }
                yield 0L;
            }
            case ALLOC -> {
                if (EVENT_OBJECT_ALLOCATION_SAMPLE.equals(typeName)) {
                    yield readPositiveLong(recorded, "weight", 1L);
                }
                if (EVENT_OBJECT_ALLOCATION_IN_TLAB.equals(typeName)
                        || EVENT_OBJECT_ALLOCATION_OUTSIDE_TLAB.equals(typeName)) {
                    yield readPositiveLong(recorded, "allocationSize", 1L);
                }
                yield 0L;
            }
            case LOCK -> {
                if (EVENT_JAVA_MONITOR_ENTER.equals(typeName) || EVENT_THREAD_PARK.equals(typeName)) {
                    final Duration duration = recorded.getDuration();
                    final long nanos = duration != null ? duration.toNanos() : 0L;
                    yield nanos > 0L ? nanos : 1L;
                }
                yield 0L;
            }
        };
    }

    static String formatStack(final RecordedEvent recorded) {
        final RecordedStackTrace stackTrace = recorded.getStackTrace();
        if (stackTrace == null) {
            return null;
        }
        final List<RecordedFrame> frames = stackTrace.getFrames();
        if (frames == null || frames.isEmpty()) {
            return null;
        }

        final StringBuilder builder = new StringBuilder(256);
        final RecordedThread thread = recorded.getThread();
        final String threadName = thread != null && thread.getJavaName() != null && !thread.getJavaName().isBlank()
                ? sanitizeFrameToken(thread.getJavaName())
                : "unknown-thread";
        builder.append('[').append(threadName).append(']');

        for (int i = frames.size() - 1; i >= 0; i--) {
            final String frameName = formatFrame(frames.get(i));
            if (frameName != null) {
                builder.append(';').append(frameName);
            }
        }
        return builder.toString();
    }

    static String formatFrame(final RecordedFrame frame) {
        if (frame == null) {
            return null;
        }
        final RecordedMethod method = frame.getMethod();
        if (method == null) {
            return "<unknown>";
        }
        final RecordedClass type = method.getType();
        final String className = type != null && type.getName() != null ? type.getName() : "<unknown>";
        final String methodName = method.getName() != null ? method.getName() : "<unknown>";
        return sanitizeFrameToken(className + "." + methodName);
    }

    static String sanitizeFrameToken(final String raw) {
        if (raw == null || raw.isEmpty()) {
            return "<unknown>";
        }
        final StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            final char c = raw.charAt(i);
            if (c == ';' || c == '\r' || c == '\n') {
                out.append('_');
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static boolean isCpuSample(final String typeName) {
        return EVENT_EXECUTION_SAMPLE.equals(typeName) || EVENT_NATIVE_METHOD_SAMPLE.equals(typeName);
    }

    private static boolean isBlockingEvent(final String typeName) {
        return EVENT_THREAD_PARK.equals(typeName)
                || EVENT_THREAD_SLEEP.equals(typeName)
                || EVENT_JAVA_MONITOR_WAIT.equals(typeName)
                || EVENT_JAVA_MONITOR_ENTER.equals(typeName);
    }

    private static long readPositiveLong(final RecordedEvent recorded, final String fieldName, final long fallback) {
        if (!recorded.hasField(fieldName)) {
            return fallback;
        }
        final long value = recorded.getLong(fieldName);
        return value > 0L ? value : fallback;
    }

    record StackSample(String stack, long weight) {
    }
}

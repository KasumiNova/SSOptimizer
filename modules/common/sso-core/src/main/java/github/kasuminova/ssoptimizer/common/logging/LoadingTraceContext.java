package github.kasuminova.ssoptimizer.common.logging;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public final class LoadingTraceContext {

    public static final int DEFAULT_RECENT_ACCESS_CAPACITY = 16;

    private static final int MAX_INLINE_SOURCES = 10;
    private static final int HEAD_SOURCE_COUNT  = 6;
    private static final int TAIL_SOURCE_COUNT  = 4;

    private static volatile boolean trackingActive = true;

    private static final ConcurrentHashMap<SpecKey, SpecOrigin> SPEC_ORIGINS = new ConcurrentHashMap<>();
    private static final ThreadLocal<ThreadTraceState>          THREAD_STATE = new ThreadLocal<>();

    private LoadingTraceContext() {
    }

    public record ResourceAccess(
            String kind,
            String logicalPath,
            List<String> sources,
            boolean fullOverride,
            @Nullable String detail
    ) {

        public ResourceAccess {
            kind = kind == null ? "" : kind;
            logicalPath = logicalPath == null ? "" : logicalPath;
            sources = sources == null || sources.isEmpty() ? List.of() : List.copyOf(sources);
            detail = detail == null || detail.isEmpty() ? null : detail;
        }

    }

    public record CapturedTrace(
            List<ResourceAccess> accesses,
            @Nullable String itemLabel,
            @Nullable String rowSource,
            List<String> suppressedLogs
    ) {

        public static final CapturedTrace EMPTY = new CapturedTrace(List.of(), null, null, List.of());

        public CapturedTrace {
            accesses = accesses == null || accesses.isEmpty() ? List.of() : List.copyOf(accesses);
            itemLabel = normalizeOptional(itemLabel);
            rowSource = normalizeOptional(rowSource);
            suppressedLogs = suppressedLogs == null || suppressedLogs.isEmpty() ? List.of() : List.copyOf(suppressedLogs);
        }

        public boolean isEmpty() {
            return accesses.isEmpty() && itemLabel == null && rowSource == null && suppressedLogs.isEmpty();
        }

    }

    public record SpecOrigin(
            String specType,
            String specId,
            @Nullable String taskName,
            @Nullable String itemLabel,
            @Nullable String rowSource,
            @Nullable ResourceAccess access
    ) {

        public SpecOrigin {
            specType = specType == null ? "" : specType;
            specId = specId == null ? "" : specId;
            taskName = normalizeOptional(taskName);
            itemLabel = normalizeOptional(itemLabel);
            rowSource = normalizeOptional(rowSource);
        }

    }

    public record SpecConflict(
            String specType,
            String specId,
            @Nullable SpecOrigin existing,
            SpecOrigin incoming
    ) {

        public SpecConflict {
            specType = specType == null ? "" : specType;
            specId = specId == null ? "" : specId;
        }

    }

    public record ThreadSnapshot(
            @Nullable String threadName,
            @Nullable String taskName,
            @Nullable String itemLabel,
            @Nullable String rowSource,
            @Nullable ResourceAccess currentAccess,
            List<ResourceAccess> recentAccesses,
            @Nullable SpecConflict conflict
    ) {

        public ThreadSnapshot {
            threadName = normalizeOptional(threadName);
            taskName = normalizeOptional(taskName);
            itemLabel = normalizeOptional(itemLabel);
            rowSource = normalizeOptional(rowSource);
            recentAccesses = recentAccesses == null || recentAccesses.isEmpty()
                    ? List.of()
                    : List.copyOf(recentAccesses);
        }

        public boolean hasData() {
            return taskName != null
                    || itemLabel != null
                    || rowSource != null
                    || currentAccess != null
                    || !recentAccesses.isEmpty()
                    || conflict != null;
        }

    }

    public static final class TaskScope implements AutoCloseable {

        private final @Nullable String       previousTask;
        private final @Nullable String       previousItemLabel;
        private final @Nullable String       previousRowSource;
        private final @Nullable SpecConflict previousConflict;

        private final boolean previousReported;
        private final boolean active;

        private boolean closed;

        private TaskScope(final @Nullable String previousTask,
                          final @Nullable String previousItemLabel,
                          final @Nullable String previousRowSource,
                          final @Nullable SpecConflict previousConflict,
                          final boolean previousReported,
                          final boolean active) {
            this.previousTask = previousTask;
            this.previousItemLabel = previousItemLabel;
            this.previousRowSource = previousRowSource;
            this.previousConflict = previousConflict;
            this.previousReported = previousReported;
            this.active = active;
        }

        @Override
        public void close() {
            if (closed || !active) {
                return;
            }
            closed = true;
            final ThreadTraceState state = THREAD_STATE.get();
            if (state == null) {
                return;
            }
            state.taskName = previousTask;
            state.itemLabel = previousItemLabel;
            state.rowSource = previousRowSource;
            state.lastConflict = previousConflict;
            state.reported = previousReported;
            if (previousTask == null && state.captureDepth == 0) {
                THREAD_STATE.remove();
            }
        }

    }

    public static final class CaptureSession {

        private final @Nullable ThreadTraceState     state;
        private final @Nullable List<ResourceAccess> previousCaptured;
        private final List<ResourceAccess>           captured;

        private final @Nullable String previousItemLabel;
        private final @Nullable String previousRowSource;

        private boolean       finished;
        private CapturedTrace result = CapturedTrace.EMPTY;

        private CaptureSession(final @Nullable ThreadTraceState state,
                               final @Nullable List<ResourceAccess> previousCaptured,
                               final List<ResourceAccess> captured,
                               final @Nullable String previousItemLabel,
                               final @Nullable String previousRowSource) {
            this.state = state;
            this.previousCaptured = previousCaptured;
            this.captured = captured;
            this.previousItemLabel = previousItemLabel;
            this.previousRowSource = previousRowSource;
        }

        public CapturedTrace finish() {
            if (finished) {
                return result;
            }
            finished = true;
            final List<String> suppressed = VanillaLogNoiseConfigurator.drainCurrentThreadSuppressedLogs();
            if (state == null) {
                result = suppressed.isEmpty()
                        ? CapturedTrace.EMPTY
                        : new CapturedTrace(List.of(), null, null, suppressed);
                return result;
            }
            final String capturedItem = state.itemLabel;
            final String capturedRowSource = state.rowSource;
            state.captureDepth = Math.max(0, state.captureDepth - 1);
            state.activeCapture = previousCaptured;
            state.itemLabel = previousItemLabel;
            state.rowSource = previousRowSource;
            if (state.taskName == null && state.captureDepth == 0) {
                THREAD_STATE.remove();
            }
            result = new CapturedTrace(captured, capturedItem, capturedRowSource, suppressed);
            return result;
        }

    }

    public static boolean isTrackingActive() {
        return trackingActive;
    }

    public static void beginStartupSession() {
        SPEC_ORIGINS.clear();
        THREAD_STATE.remove();
        trackingActive = true;
    }

    public static void endStartupSession() {
        trackingActive = false;
        SPEC_ORIGINS.clear();
        THREAD_STATE.remove();
    }

    public static TaskScope enterTask(final @Nullable String taskName) {
        if (!trackingActive) {
            THREAD_STATE.remove();
            return new TaskScope(null, null, null, null, false, false);
        }
        final ThreadTraceState state = currentState();
        final TaskScope scope = new TaskScope(
                state.taskName,
                state.itemLabel,
                state.rowSource,
                state.lastConflict,
                state.reported,
                true
        );
        state.taskName = normalizeOptional(taskName);
        state.itemLabel = null;
        state.rowSource = null;
        state.lastConflict = null;
        state.reported = false;
        return scope;
    }

    public static CaptureSession beginCapture() {
        if (!trackingActive) {
            THREAD_STATE.remove();
            return new CaptureSession(null, null, List.of(), null, null);
        }
        final ThreadTraceState state = currentState();
        final List<ResourceAccess> previous = state.activeCapture;
        final String previousItem = state.itemLabel;
        final String previousRow = state.rowSource;
        final List<ResourceAccess> captured = new ArrayList<>(2);
        state.activeCapture = captured;
        state.itemLabel = null;
        state.rowSource = null;
        state.captureDepth++;
        return new CaptureSession(state, previous, captured, previousItem, previousRow);
    }

    public static void setCurrentItem(final @Nullable String itemLabel) {
        if (!trackingActive) {
            THREAD_STATE.remove();
            return;
        }
        final ThreadTraceState state = currentState();
        state.itemLabel = normalizeOptional(itemLabel);
        state.lastConflict = null;
        state.reported = false;
    }

    public static void setCurrentRowSource(final @Nullable String rowSource) {
        if (!trackingActive) {
            THREAD_STATE.remove();
            return;
        }
        final ThreadTraceState state = currentState();
        state.rowSource = normalizeOptional(rowSource);
        state.reported = false;
    }

    public static void clearCurrentRowSource() {
        final ThreadTraceState state = THREAD_STATE.get();
        if (state != null) {
            state.rowSource = null;
        }
    }

    public static void recordResourceAccess(final String kind,
                                            final String logicalPath,
                                            final @Nullable List<String> sources,
                                            final boolean fullOverride,
                                            final @Nullable String detail) {
        if (!trackingActive) {
            THREAD_STATE.remove();
            return;
        }
        recordAccessObject(new ResourceAccess(kind, logicalPath, sources != null ? sources : List.of(), fullOverride, detail));
    }

    public static void replayCaptured(final @Nullable CapturedTrace captured) {
        if (!trackingActive) {
            THREAD_STATE.remove();
            return;
        }
        if (captured == null || captured.isEmpty()) {
            return;
        }
        for (final ResourceAccess access : captured.accesses()) {
            if (access != null) {
                recordAccessObject(access);
            }
        }
        if (captured.itemLabel() != null) {
            setCurrentItem(captured.itemLabel());
        }
        if (captured.rowSource() != null) {
            setCurrentRowSource(captured.rowSource());
        }
        if (!captured.suppressedLogs().isEmpty()) {
            VanillaLogNoiseConfigurator.appendCurrentThreadSuppressedLogs(captured.suppressedLogs());
        }
    }

    public static @Nullable SpecConflict recordSpecRegistration(final @Nullable String specType,
                                                                final @Nullable String specId,
                                                                final boolean alreadyExistsInStore) {
        if (!trackingActive) {
            THREAD_STATE.remove();
            return null;
        }
        if (specType == null || specType.isEmpty() || specId == null || specId.isEmpty()) {
            return null;
        }
        final ThreadTraceState state = currentState();
        final SpecOrigin incoming = new SpecOrigin(
                specType,
                specId,
                state.taskName,
                state.itemLabel,
                state.rowSource,
                state.currentAccess
        );
        final SpecKey key = new SpecKey(specType, specId);
        if (alreadyExistsInStore) {
            final SpecOrigin existing = SPEC_ORIGINS.get(key);
            final SpecConflict conflict = new SpecConflict(specType, specId, existing, incoming);
            state.lastConflict = conflict;
            state.reported = false;
            return conflict;
        }
        SPEC_ORIGINS.put(key, incoming);
        return null;
    }

    public static void removeSpecRegistration(final @Nullable String specType, final @Nullable String specId) {
        if (!trackingActive || specType == null || specId == null) {
            return;
        }
        SPEC_ORIGINS.remove(new SpecKey(specType, specId));
    }

    public static void clearSpecTypeRegistrations(final @Nullable String specType) {
        if (!trackingActive || specType == null) {
            return;
        }
        SPEC_ORIGINS.keySet().removeIf(key -> specType.equals(key.specType()));
    }

    public static ThreadSnapshot snapshotCurrentThread() {
        final ThreadTraceState state = THREAD_STATE.get();
        final String threadName = Thread.currentThread().getName();
        if (state == null) {
            return new ThreadSnapshot(threadName, null, null, null, null, List.of(), null);
        }
        return new ThreadSnapshot(
                threadName,
                state.taskName,
                state.itemLabel,
                state.rowSource,
                state.currentAccess,
                state.recentAccesses.snapshot(),
                state.lastConflict
        );
    }

    public static boolean isCurrentThreadReported() {
        final ThreadTraceState state = THREAD_STATE.get();
        return state != null && state.reported;
    }

    public static void markCurrentThreadReported() {
        final ThreadTraceState state = THREAD_STATE.get();
        if (state != null) {
            state.reported = true;
        }
    }

    public static void clearCurrentThreadState() {
        THREAD_STATE.remove();
    }

    public static String formatDiagnosticReport(final @Nullable String heading,
                                                final @Nullable Throwable failure,
                                                final @Nullable ThreadSnapshot snapshot,
                                                final @Nullable List<String> suppressedLogs) {
        final StringBuilder sb = new StringBuilder(1024);
        sb.append("[SSOptimizer] ").append(heading == null || heading.isEmpty() ? "数据加载异常诊断" : heading);
        if (snapshot != null && snapshot.taskName() != null) {
            sb.append(" [task=").append(snapshot.taskName()).append(']');
        }
        if (snapshot != null && snapshot.threadName() != null) {
            sb.append(" [thread=").append(snapshot.threadName()).append(']');
        }
        if (failure != null) {
            sb.append("\n  异常类型: ").append(failure.getClass().getName());
            final String msg = failure.getMessage();
            if (msg != null && !msg.isEmpty()) {
                sb.append(": ").append(msg);
            }
        }
        if (snapshot != null) {
            final SpecConflict conflict = snapshot.conflict();
            if (conflict != null) {
                appendSpecConflict(sb, conflict);
            }
            if (snapshot.itemLabel() != null) {
                sb.append("\n  当前加载项: ").append(snapshot.itemLabel());
            }
            if (snapshot.rowSource() != null) {
                sb.append("\n  当前 CSV 行来源: ").append(snapshot.rowSource());
            }
            final ResourceAccess currentAccess = snapshot.currentAccess();
            if (currentAccess != null) {
                sb.append("\n  当前资源文件: ");
                appendAccessSummary(sb, currentAccess, "    ");
            }
            final List<ResourceAccess> recent = snapshot.recentAccesses();
            if (!recent.isEmpty()) {
                sb.append("\n  本线程近期读取的资源 (").append(recent.size()).append(" 条，按先后顺序):");
                for (int i = 0; i < recent.size(); i++) {
                    final ResourceAccess access = recent.get(i);
                    sb.append("\n    ").append(i + 1).append(". [").append(access.kind()).append("] ")
                            .append(access.logicalPath());
                    appendCompactSources(sb, access);
                    if (access.detail() != null) {
                        sb.append(" {").append(access.detail()).append('}');
                    }
                }
            }
        }
        if (suppressedLogs != null && !suppressedLogs.isEmpty()) {
            sb.append("\n  本线程近期被折叠的加载日志 (").append(suppressedLogs.size()).append(" 条):");
            for (final String line : suppressedLogs) {
                sb.append("\n    ").append(line);
            }
        }
        return sb.toString();
    }

    static String formatSourceChain(final @Nullable List<String> sources,
                                    final boolean fullOverride,
                                    final String indent) {
        if (sources == null || sources.isEmpty()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder(256);
        final int count = sources.size();
        sb.append(count).append(" 个来源");
        if (fullOverride) {
            sb.append(" [fullOverrides 生效，已忽略更低优先级来源]");
        }
        if (count <= MAX_INLINE_SOURCES) {
            for (int i = 0; i < count; i++) {
                sb.append('\n').append(indent).append('[').append(i + 1).append("] ").append(sources.get(i));
            }
            return sb.toString();
        }
        for (int i = 0; i < HEAD_SOURCE_COUNT; i++) {
            sb.append('\n').append(indent).append('[').append(i + 1).append("] ").append(sources.get(i));
        }
        final int omitted = count - HEAD_SOURCE_COUNT - TAIL_SOURCE_COUNT;
        sb.append('\n').append(indent)
                .append("... (已省略 ").append(omitted).append(" 个中间来源，开启 log.loadingDetail 可输出完整逐条日志) ...");
        for (int i = count - TAIL_SOURCE_COUNT; i < count; i++) {
            sb.append('\n').append(indent).append('[').append(i + 1).append("] ").append(sources.get(i));
        }
        return sb.toString();
    }

    private static void appendSpecConflict(final StringBuilder sb, final SpecConflict conflict) {
        sb.append("\n  Spec 重复注册冲突: type=").append(conflict.specType())
                .append(", id=").append(conflict.specId());
        sb.append("\n  [首次注册来源]");
        appendSpecOrigin(sb, conflict.existing());
        sb.append("\n  [本次冲突来源]");
        appendSpecOrigin(sb, conflict.incoming());
    }

    private static void appendSpecOrigin(final StringBuilder sb, final @Nullable SpecOrigin origin) {
        if (origin == null) {
            sb.append("\n    (未捕获到注册记录，可能由模组代码直接注册或注册于追踪启动前)");
            return;
        }
        if (origin.taskName() != null) {
            sb.append("\n    任务: ").append(origin.taskName());
        }
        if (origin.itemLabel() != null) {
            sb.append("\n    加载项: ").append(origin.itemLabel());
        }
        if (origin.rowSource() != null) {
            sb.append("\n    CSV 行来源: ").append(origin.rowSource());
        }
        final ResourceAccess access = origin.access();
        if (access != null) {
            sb.append("\n    资源文件: ");
            appendAccessSummary(sb, access, "      ");
        }
    }

    private static void appendAccessSummary(final StringBuilder sb,
                                            final ResourceAccess access,
                                            final String sourceIndent) {
        sb.append('[').append(access.kind()).append("] ").append(access.logicalPath());
        if (access.detail() != null) {
            sb.append(" (").append(access.detail()).append(')');
        }
        if (!access.sources().isEmpty()) {
            sb.append(" -> ").append(formatSourceChain(access.sources(), access.fullOverride(), sourceIndent));
        }
    }

    private static void appendCompactSources(final StringBuilder sb, final ResourceAccess access) {
        final List<String> sources = access.sources();
        if (sources.isEmpty()) {
            return;
        }
        if (sources.size() == 1) {
            sb.append(" <- ").append(sources.get(0));
            if (access.fullOverride()) {
                sb.append(" [fullOverride]");
            }
            return;
        }
        sb.append(" <- ").append(sources.size()).append(" 个来源 (首: ")
                .append(sources.get(0)).append(", 末: ")
                .append(sources.get(sources.size() - 1)).append(')');
        if (access.fullOverride()) {
            sb.append(" [fullOverride]");
        }
    }

    private static void recordAccessObject(final ResourceAccess access) {
        final ThreadTraceState state = currentState();
        if (state.activeCapture != null) {
            state.activeCapture.add(access);
        }
        // 避免相邻同一逻辑路径被底层流接口与高层 JSON/CSV 解析重复堆叠两份，优先保留更高层或来源更完整的记录。
        final ResourceAccess last = state.recentAccesses.peekLast();
        if (last != null && Objects.equals(last.logicalPath(), access.logicalPath())
                && shouldReplaceLast(last, access)) {
            final ResourceAccess merged = mergeWithPrevious(last, access);
            state.recentAccesses.replaceLast(merged);
            state.currentAccess = merged;
        } else {
            state.recentAccesses.add(access);
            state.currentAccess = access;
        }
        state.reported = false;
    }

    private static boolean shouldReplaceLast(final ResourceAccess previous, final ResourceAccess next) {
        if ("STREAM".equals(previous.kind()) && !"STREAM".equals(next.kind())) {
            return true;
        }
        return Objects.equals(previous.kind(), next.kind())
                && previous.sources().equals(next.sources());
    }

    private static ResourceAccess mergeWithPrevious(final ResourceAccess previous, final ResourceAccess next) {
        final List<String> sources = next.sources().isEmpty() ? previous.sources() : next.sources();
        final String detail = next.detail() != null ? next.detail() : previous.detail();
        return new ResourceAccess(
                next.kind(),
                next.logicalPath(),
                sources,
                next.fullOverride() || previous.fullOverride(),
                detail
        );
    }

    private static ThreadTraceState currentState() {
        ThreadTraceState state = THREAD_STATE.get();
        if (state == null) {
            state = new ThreadTraceState(DEFAULT_RECENT_ACCESS_CAPACITY);
            THREAD_STATE.set(state);
        }
        return state;
    }

    private static @Nullable String normalizeOptional(final @Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private record SpecKey(String specType, String specId) {
    }

    private static final class ThreadTraceState {

        private final AccessRing recentAccesses;

        private @Nullable String         taskName;
        private @Nullable String         itemLabel;
        private @Nullable String         rowSource;
        private @Nullable ResourceAccess currentAccess;
        private @Nullable SpecConflict   lastConflict;

        private @Nullable List<ResourceAccess> activeCapture;

        private int     captureDepth;
        private boolean reported;

        private ThreadTraceState(final int capacity) {
            this.recentAccesses = new AccessRing(capacity);
        }

    }

    private static final class AccessRing {

        private final @Nullable ResourceAccess[] entries;

        private int nextIndex;
        private int size;

        private AccessRing(final int capacity) {
            this.entries = new @Nullable ResourceAccess[capacity];
        }

        private void add(final ResourceAccess entry) {
            entries[nextIndex] = entry;
            nextIndex = (nextIndex + 1) % entries.length;
            if (size < entries.length) {
                size++;
            }
        }

        private @Nullable ResourceAccess peekLast() {
            if (size == 0) {
                return null;
            }
            final int lastIndex = (nextIndex - 1 + entries.length) % entries.length;
            return entries[lastIndex];
        }

        private void replaceLast(final ResourceAccess entry) {
            if (size == 0) {
                add(entry);
                return;
            }
            final int lastIndex = (nextIndex - 1 + entries.length) % entries.length;
            entries[lastIndex] = entry;
        }

        private List<ResourceAccess> snapshot() {
            if (size == 0) {
                return List.of();
            }
            final List<ResourceAccess> result = new ArrayList<>(size);
            final int start = size < entries.length ? 0 : nextIndex;
            for (int i = 0; i < size; i++) {
                final ResourceAccess entry = entries[(start + i) % entries.length];
                if (entry != null) {
                    result.add(entry);
                }
            }
            return List.copyOf(result);
        }

    }

}

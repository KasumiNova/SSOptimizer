package github.kasuminova.ssoptimizer.common.diagnostics;

import github.kasuminova.ssoptimizer.common.config.ConfigOption;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.profiler.GameFlowPhase;
import github.kasuminova.ssoptimizer.common.profiler.GameFrameTelemetry;
import org.jspecify.annotations.Nullable;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.MonitorInfo;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class FreezeReportFormatter {

    private static final DateTimeFormatter REPORT_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS XXX", Locale.ROOT);

    private static final double MIB = 1024.0 * 1024.0;
    private static final double GIB = 1024.0 * 1024.0 * 1024.0;

    private FreezeReportFormatter() {
    }

    public record CapturedThreads(
            ThreadInfo[] allThreads,
            Set<Long> deadlockedThreadIds,
            Map<Long, ThreadInfo> byId,
            boolean cpuTimeSupported,
            ThreadMXBean threadBean
    ) {
    }

    public static CapturedThreads captureThreads() {
        final ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        final long[] deadlocked = bean.isSynchronizerUsageSupported()
                ? bean.findDeadlockedThreads()
                : bean.findMonitorDeadlockedThreads();
        final Set<Long> deadlockedIds = new HashSet<>();
        if (deadlocked != null) {
            for (final long id : deadlocked) {
                deadlockedIds.add(id);
            }
        }
        final ThreadInfo[] dump = bean.dumpAllThreads(
                bean.isObjectMonitorUsageSupported(),
                bean.isSynchronizerUsageSupported()
        );
        final Map<Long, ThreadInfo> byId = new HashMap<>(dump.length * 2);
        for (final ThreadInfo info : dump) {
            if (info != null) {
                byId.put(info.getThreadId(), info);
            }
        }
        final boolean cpuSupported = bean.isThreadCpuTimeSupported() && bean.isThreadCpuTimeEnabled();
        return new CapturedThreads(dump, deadlockedIds, byId, cpuSupported, bean);
    }

    static String formatReport(final Instant timestamp,
                               final FreezeWatchdogState.Decision.EmitReport decision,
                               final long thresholdSeconds,
                               final @Nullable Thread logicThread,
                               final @Nullable RenderHealthSnapshot renderHealth,
                               final GameFrameTelemetry.RuntimeDiagnosticSnapshot runtime,
                               final CapturedThreads threads,
                               final LogTailReader.@Nullable TailResult logTail) {
        final StringBuilder sb = new StringBuilder(16 * 1024);
        final long logicThreadId = logicThread != null ? logicThread.threadId() : -1L;
        final Thread renderThread = renderHealth != null ? renderHealth.renderThread() : null;
        final long renderThreadId = renderThread != null ? renderThread.threadId() : -1L;

        sb.append("================================================================================\n");
        sb.append("SSOptimizer 无响应诊断报告 (Freeze Diagnostic Report)\n");
        sb.append("================================================================================\n");
        sb.append("触发时间        : ").append(REPORT_TIMESTAMP.format(timestamp.atZone(ZoneId.systemDefault()))).append('\n');
        sb.append("故障归因        : ").append(decision.kind().displayLabel())
                .append(" (").append(decision.kind().name()).append(")\n");
        sb.append("采样序号        : 第 ").append(decision.sampleIndex()).append(" 次（本次连续无响应累计 ")
                .append(formatSeconds(decision.totalFreezeNanos())).append("，配置阈值 ")
                .append(thresholdSeconds).append("s）\n");
        sb.append("逻辑线程无响应  : ").append(formatSeconds(decision.logicStallNanos()));
        if (logicThread != null) {
            sb.append(" [").append(logicThread.getName()).append(" #").append(logicThreadId).append(']');
        }
        sb.append('\n');
        sb.append("渲染线程状态    : ");
        appendRenderSummary(sb, decision, renderHealth, renderThreadId);
        sb.append('\n');
        sb.append("当前游戏阶段    : ").append(formatPhase(runtime))
                .append(" | 最新逻辑帧号: ").append(runtime.latestFrameId()).append('\n');
        sb.append("死锁检测        : ");
        if (threads.deadlockedThreadIds().isEmpty()) {
            sb.append("未检测到 JVM 级锁死锁\n");
        } else {
            sb.append("检测到 ").append(threads.deadlockedThreadIds().size()).append(" 条线程存在死锁！\n");
            for (final Long id : threads.deadlockedThreadIds()) {
                final ThreadInfo info = threads.byId().get(id);
                if (info != null) {
                    sb.append("  - #").append(id).append(' ').append(info.getThreadName())
                            .append(" [").append(info.getThreadState()).append(']');
                    if (info.getLockName() != null) {
                        sb.append(" 等待锁 ").append(info.getLockName());
                        if (info.getLockOwnerName() != null) {
                            sb.append("（持有者: ").append(info.getLockOwnerName())
                                    .append(" #").append(info.getLockOwnerId()).append(')');
                        }
                    }
                    sb.append('\n');
                }
            }
        }
        sb.append('\n');

        appendEnvironmentSection(sb, runtime);
        appendMemoryAndRenderSection(sb, runtime, renderHealth);
        appendThreadDumpsSection(sb, logicThreadId, renderThreadId, threads);
        appendLogTailSection(sb, logTail);
        appendModsAndConfigSection(sb, runtime);

        return sb.toString();
    }

    static String formatTopFramesSummary(final @Nullable ThreadInfo info, final int maxFrames) {
        if (info == null) {
            return "(线程不可见)";
        }
        final StackTraceElement[] stack = info.getStackTrace();
        if (stack == null || stack.length == 0) {
            return info.getThreadName() + " [" + info.getThreadState() + "] (空堆栈)";
        }
        final StringBuilder sb = new StringBuilder(160);
        sb.append(info.getThreadName()).append(" [").append(info.getThreadState()).append(']');
        if (info.getLockName() != null) {
            sb.append(" wait=").append(info.getLockName());
        }
        sb.append(" @ ");
        final int limit = Math.min(maxFrames, stack.length);
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                sb.append(" <- ");
            }
            sb.append(stack[i]);
        }
        return sb.toString();
    }

    private static void appendRenderSummary(final StringBuilder sb,
                                            final FreezeWatchdogState.Decision.EmitReport decision,
                                            final @Nullable RenderHealthSnapshot renderHealth,
                                            final long renderThreadId) {
        if (renderHealth == null) {
            sb.append("未连接渲染队列状态提供器");
            return;
        }
        final Thread renderThread = renderHealth.renderThread();
        final String threadName = renderThread != null ? renderThread.getName() : "unknown";
        sb.append('[').append(threadName).append(" #").append(renderThreadId).append("] ");
        sb.append("alive=").append(renderHealth.renderThreadAlive())
                .append(", running=").append(renderHealth.running())
                .append(", shutdownRequested=").append(renderHealth.shutdownRequested())
                .append(", task=").append(renderHealth.activeTaskKind());
        if (renderHealth.taskActive()) {
            sb.append(" (已执行 ").append(formatSeconds(decision.renderStallNanos())).append(')');
        }
        sb.append(", queuedTasks=").append(renderHealth.queuedTasks());
    }

    public static void appendEnvironmentSection(final StringBuilder sb,
                                                final GameFrameTelemetry.RuntimeDiagnosticSnapshot runtime) {
        sb.append("--------------------------------------------------------------------------------\n");
        sb.append("[设备与运行环境]\n");
        sb.append("--------------------------------------------------------------------------------\n");
        sb.append("操作系统        : ").append(System.getProperty("os.name", "unknown"))
                .append(' ').append(System.getProperty("os.version", ""))
                .append(" (").append(System.getProperty("os.arch", "unknown")).append(")\n");
        sb.append("CPU 逻辑核心数  : ").append(Runtime.getRuntime().availableProcessors()).append('\n');
        appendPhysicalMemory(sb);
        sb.append("Java 运行时     : ").append(Runtime.version())
                .append(" (").append(System.getProperty("java.vm.name", "unknown")).append(")\n");
        sb.append("JVM 性能参数    : ").append(nonEmpty(runtime.jvmOptions(), "(none)")).append('\n');
        sb.append("游戏与 SSO 版本 : Starsector ").append(nonEmpty(runtime.gameBuild(), "unknown"))
                .append(" | SSOptimizer ").append(nonEmpty(runtime.ssoBuild(), "dev"))
                .append(" (namespace=").append(nonEmpty(runtime.namespace(), "unknown")).append(")\n");
        sb.append("OpenGL GPU      : vendor=").append(nonEmpty(runtime.glVendor(), "(unknown)"))
                .append(" | renderer=").append(nonEmpty(runtime.glRenderer(), "(unknown)")).append('\n');
        sb.append("OpenGL 版本     : ").append(nonEmpty(runtime.glVersion(), "(unknown)"))
                .append(" | Flare2D Tier=").append(nonEmpty(runtime.flareTier(), "UNKNOWN")).append('\n');
        sb.append("显示设置        : ").append(runtime.widthPx()).append('x').append(runtime.heightPx())
                .append(" | uiScale=").append(String.format(Locale.ROOT, "%.2f", runtime.uiScale()))
                .append(" | vsync=").append(runtime.vsync())
                .append(" | maxFps=").append(runtime.maxFps()).append('\n');
        sb.append('\n');
    }

    private static void appendPhysicalMemory(final StringBuilder sb) {
        final OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();
        if (osBean instanceof com.sun.management.OperatingSystemMXBean sunOs) {
            final long total = sunOs.getTotalMemorySize();
            final long free = sunOs.getFreeMemorySize();
            if (total > 0L) {
                sb.append("系统物理内存    : 可用 ").append(formatGiB(free))
                        .append(" / 总计 ").append(formatGiB(total)).append('\n');
            }
            final double processCpu = sunOs.getProcessCpuLoad();
            final double systemCpu = sunOs.getCpuLoad();
            if (processCpu >= 0.0 || systemCpu >= 0.0) {
                sb.append("CPU 瞬时负载    : 进程=")
                        .append(processCpu >= 0.0 ? String.format(Locale.ROOT, "%.1f%%", processCpu * 100.0) : "N/A")
                        .append(" | 系统=")
                        .append(systemCpu >= 0.0 ? String.format(Locale.ROOT, "%.1f%%", systemCpu * 100.0) : "N/A")
                        .append('\n');
            }
        }
    }

    public static void appendMemoryAndRenderSection(final StringBuilder sb,
                                                    final GameFrameTelemetry.RuntimeDiagnosticSnapshot runtime,
                                                    final @Nullable RenderHealthSnapshot renderHealth) {
        sb.append("--------------------------------------------------------------------------------\n");
        sb.append("[内存、GC 与渲染队列指标]\n");
        sb.append("--------------------------------------------------------------------------------\n");
        final MemoryMXBean memBean = ManagementFactory.getMemoryMXBean();
        final MemoryUsage heap = memBean.getHeapMemoryUsage();
        final MemoryUsage nonHeap = memBean.getNonHeapMemoryUsage();
        sb.append("JVM 堆内存      : used=").append(formatMiB(heap.getUsed()))
                .append(" / committed=").append(formatMiB(heap.getCommitted()))
                .append(" / max=").append(formatMiB(heap.getMax())).append('\n');
        sb.append("JVM 非堆内存    : used=").append(formatMiB(nonHeap.getUsed()))
                .append(" / committed=").append(formatMiB(nonHeap.getCommitted()))
                .append(" / max=").append(nonHeap.getMax() > 0L ? formatMiB(nonHeap.getMax()) : "unbounded").append('\n');
        sb.append("DirectBuffer    : count=").append(runtime.directBufferCount())
                .append(" | used=").append(runtime.directBufferUsedBytes() >= 0L
                        ? formatMiB(runtime.directBufferUsedBytes())
                        : "N/A")
                .append('\n');
        sb.append("Flare2D 环形缓冲: capacity=").append(runtime.ringAllocatedBytes() >= 0L
                ? formatMiB(runtime.ringAllocatedBytes())
                : "N/A")
                .append(" | peak=").append(runtime.ringPeakBytes() >= 0L
                        ? formatMiB(runtime.ringPeakBytes())
                        : "N/A")
                .append('\n');

        final List<GarbageCollectorMXBean> gcs = ManagementFactory.getGarbageCollectorMXBeans();
        if (!gcs.isEmpty()) {
            sb.append("GC 统计         : ");
            for (int i = 0; i < gcs.size(); i++) {
                if (i > 0) {
                    sb.append(" | ");
                }
                final GarbageCollectorMXBean gc = gcs.get(i);
                sb.append(gc.getName()).append("(count=").append(gc.getCollectionCount())
                        .append(", time=").append(gc.getCollectionTime()).append("ms)");
            }
            sb.append('\n');
        }

        if (renderHealth != null) {
            sb.append("渲染队列        : queuedTasks=").append(renderHealth.queuedTasks())
                    .append(" | lastSubmittedSeq=").append(renderHealth.lastSubmittedSequence())
                    .append(" | windowStalls=").append(renderHealth.recentWindowStalls())
                    .append(" | totalBlockingCalls=").append(renderHealth.totalBlockingCalls()).append('\n');
            final String blockingSite = renderHealth.recentBlockingSite();
            if (blockingSite != null && !blockingSite.isEmpty()) {
                sb.append("近期阻塞 GL 调用: ").append(blockingSite);
                final String blockingPname = renderHealth.recentBlockingPname();
                if (blockingPname != null && !blockingPname.isEmpty()) {
                    sb.append(" (pname=").append(blockingPname).append(')');
                }
                sb.append('\n');
            }
        }
        sb.append('\n');
    }

    public static void appendThreadDumpsSection(final StringBuilder sb,
                                                final long logicThreadId,
                                                final long renderThreadId,
                                                final CapturedThreads threads) {
        final List<ThreadInfo> ordered = new ArrayList<>(Arrays.asList(threads.allThreads()));
        ordered.removeIf(info -> info == null);
        ordered.sort((a, b) -> {
            final int pa = threadPriority(a, logicThreadId, renderThreadId, threads.deadlockedThreadIds());
            final int pb = threadPriority(b, logicThreadId, renderThreadId, threads.deadlockedThreadIds());
            if (pa != pb) {
                return Integer.compare(pa, pb);
            }
            return Long.compare(a.getThreadId(), b.getThreadId());
        });

        sb.append("--------------------------------------------------------------------------------\n");
        sb.append("[全量线程堆栈] (总计 ").append(ordered.size()).append(" 条线程，已按诊断优先级排序)\n");
        sb.append("--------------------------------------------------------------------------------\n");
        for (int i = 0; i < ordered.size(); i++) {
            final ThreadInfo info = ordered.get(i);
            appendSingleThread(sb, info, logicThreadId, renderThreadId, threads);
        }
    }

    private static int threadPriority(final ThreadInfo info,
                                      final long logicThreadId,
                                      final long renderThreadId,
                                      final Set<Long> deadlockedIds) {
        final long id = info.getThreadId();
        if (deadlockedIds.contains(id)) {
            return 0;
        }
        if (id == logicThreadId) {
            return 1;
        }
        if (id == renderThreadId) {
            return 2;
        }
        final Thread.State state = info.getThreadState();
        if (state == Thread.State.BLOCKED) {
            return 3;
        }
        final String name = info.getThreadName();
        final boolean isSsoWorker = name != null
                && (name.startsWith("SSOptimizer-") || name.startsWith("Stride-"));
        if (state == Thread.State.RUNNABLE) {
            return isSsoWorker ? 4 : 5;
        }
        return isSsoWorker ? 6 : 7;
    }

    private static void appendSingleThread(final StringBuilder sb,
                                           final ThreadInfo info,
                                           final long logicThreadId,
                                           final long renderThreadId,
                                           final CapturedThreads threads) {
        final long id = info.getThreadId();
        sb.append('"').append(info.getThreadName()).append("\" #").append(id);
        if (info.isDaemon()) {
            sb.append(" daemon");
        }
        if (threads.deadlockedThreadIds().contains(id)) {
            sb.append(" [DEADLOCKED]");
        }
        if (id == logicThreadId) {
            sb.append(" [LOGIC_THREAD]");
        }
        if (id == renderThreadId) {
            sb.append(" [RENDER_THREAD]");
        }
        sb.append(" state=").append(info.getThreadState());
        if (threads.cpuTimeSupported()) {
            final long cpuNs = threads.threadBean().getThreadCpuTime(id);
            if (cpuNs >= 0L) {
                sb.append(" cpu=").append(String.format(Locale.ROOT, "%.2fs", cpuNs / 1_000_000_000.0));
            }
        }
        sb.append('\n');

        if (info.getLockName() != null) {
            sb.append("  waiting on: ").append(info.getLockName());
            if (info.getLockOwnerName() != null) {
                sb.append(" (owned by \"").append(info.getLockOwnerName())
                        .append("\" #").append(info.getLockOwnerId()).append(')');
            }
            sb.append('\n');
        }

        final LockInfo[] lockedSynchronizers = info.getLockedSynchronizers();
        if (lockedSynchronizers != null && lockedSynchronizers.length > 0) {
            sb.append("  locked synchronizers:");
            for (final LockInfo lock : lockedSynchronizers) {
                sb.append(' ').append(lock);
            }
            sb.append('\n');
        }

        final MonitorInfo[] monitors = info.getLockedMonitors();
        final StackTraceElement[] stack = info.getStackTrace();
        for (int i = 0; i < stack.length; i++) {
            sb.append("    at ").append(stack[i]).append('\n');
            if (monitors != null) {
                for (final MonitorInfo monitor : monitors) {
                    if (monitor.getLockedStackDepth() == i) {
                        sb.append("    - locked ").append(monitor).append('\n');
                    }
                }
            }
        }
        sb.append('\n');
    }

    private static void appendLogTailSection(final StringBuilder sb, final LogTailReader.@Nullable TailResult logTail) {
        sb.append("--------------------------------------------------------------------------------\n");
        sb.append("[近期游戏日志片段]");
        final Path sourcePath = logTail != null ? logTail.sourcePath() : null;
        if (logTail != null && sourcePath != null) {
            sb.append(" (").append(sourcePath.getFileName()).append(", ");
            sb.append(logTail.lines().size()).append(" 行");
            if (logTail.truncatedByWindow()) {
                sb.append("，已截取尾部窗口");
            }
            sb.append(')');
        }
        sb.append('\n');
        sb.append("--------------------------------------------------------------------------------\n");
        if (logTail == null) {
            sb.append("(未读取日志片段)\n\n");
            return;
        }
        if (logTail.errorMessage() != null) {
            sb.append('(').append(logTail.errorMessage()).append(")\n\n");
            return;
        }
        if (logTail.lines().isEmpty()) {
            sb.append("(日志为空)\n\n");
            return;
        }
        for (final String line : logTail.lines()) {
            sb.append(line).append('\n');
        }
        sb.append('\n');
    }

    private static void appendModsAndConfigSection(final StringBuilder sb,
                                                   final GameFrameTelemetry.RuntimeDiagnosticSnapshot runtime) {
        sb.append("--------------------------------------------------------------------------------\n");
        sb.append("[已启用模组列表] (共 ").append(runtime.enabledMods().size()).append(" 个)\n");
        sb.append("--------------------------------------------------------------------------------\n");
        if (runtime.enabledMods().isEmpty()) {
            sb.append("(无已启用模组或当前阶段不可读)\n");
        } else {
            for (final String mod : runtime.enabledMods()) {
                sb.append("  - ").append(mod).append('\n');
            }
        }
        sb.append('\n');

        sb.append("--------------------------------------------------------------------------------\n");
        sb.append("[SSOptimizer 当前配置]\n");
        sb.append("--------------------------------------------------------------------------------\n");
        try {
            final SsoConfigData data = SsoConfig.current();
            for (final ConfigOption option : SsoConfigSchema.allOptions()) {
                sb.append("  ").append(option.key()).append(" = ").append(data.getValue(option)).append('\n');
            }
        } catch (final RuntimeException e) {
            sb.append("  (读取配置失败: ").append(e.getMessage()).append(")\n");
        }
    }

    private static String formatPhase(final GameFrameTelemetry.RuntimeDiagnosticSnapshot runtime) {
        final GameFlowPhase rootPhase = runtime.rootPhase();
        final GameFlowPhase nestedPhase = runtime.nestedPhase();
        final String root = rootPhase != null ? rootPhase.name() : "UNKNOWN";
        if (nestedPhase != null) {
            return root + " / " + nestedPhase.name();
        }
        return root;
    }

    private static String formatSeconds(final long nanos) {
        return String.format(Locale.ROOT, "%.2fs", nanos / 1_000_000_000.0);
    }

    private static String formatMiB(final long bytes) {
        if (bytes < 0L) {
            return "N/A";
        }
        return String.format(Locale.ROOT, "%.1f MiB", bytes / MIB);
    }

    private static String formatGiB(final long bytes) {
        if (bytes < 0L) {
            return "N/A";
        }
        return String.format(Locale.ROOT, "%.2f GiB", bytes / GIB);
    }

    private static String nonEmpty(final @Nullable String value, final String fallback) {
        return (value != null && !value.isEmpty()) ? value : fallback;
    }

}

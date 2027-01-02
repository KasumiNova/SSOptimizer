package github.kasuminova.ssoptimizer.common.logging;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.apache.logging.log4j.message.Message;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * log4j2 加载噪音过滤器，按规则聚合加载期 INFO，并在出错时自动回放报错线程的资源上下文与被折叠日志。
 * log4j-1.2-api 桥接会绕过 1.x Filter 链，因此必须注册在 log4j2 root LoggerConfig 上。
 */
public final class LoadingNoiseLog4j2Filter extends AbstractFilter {

    private static final Logger LOGGER = LogManager.getLogger(LoadingNoiseLog4j2Filter.class);

    private static final ThreadLocal<Boolean> EMITTING_DIAGNOSTIC = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private final LoadingNoiseAggregator aggregator;

    private volatile boolean bypassSuppression;

    public LoadingNoiseLog4j2Filter() {
        this(new LoadingNoiseAggregator(LOGGER::info));
    }

    LoadingNoiseLog4j2Filter(final LoadingNoiseAggregator aggregator) {
        this.aggregator = aggregator;
    }

    public void setBypassSuppression(final boolean bypassSuppression) {
        this.bypassSuppression = bypassSuppression;
        if (bypassSuppression) {
            aggregator.flush();
        }
    }

    public List<String> drainCurrentThreadSuppressedLogs() {
        return aggregator.drainCurrentThreadRecent();
    }

    public void appendCurrentThreadSuppressedLogs(final @Nullable List<String> entries) {
        aggregator.appendCurrentThreadRecent(entries);
    }

    public void clearCurrentThreadSuppressedLogs() {
        aggregator.clearCurrentThreadRecent();
    }

    @Override
    public Result filter(final @Nullable LogEvent event) {
        if (event == null) {
            return Result.NEUTRAL;
        }
        final Level level = event.getLevel();
        if (level != null && level.isMoreSpecificThan(Level.WARN)) {
            aggregator.flush();
            if (level.isMoreSpecificThan(Level.ERROR)) {
                emitLoadingDiagnosticsIfNeeded(event);
            }
            return Result.NEUTRAL;
        }
        if (bypassSuppression) {
            aggregator.flush();
            return Result.NEUTRAL;
        }
        final Message message = event.getMessage();
        final String rendered = message == null ? null : message.getFormattedMessage();
        if (VanillaLogNoiseConfigurator.isEngineLoadingLogger(event.getLoggerName())
                && aggregator.decideSuppress(event.getLoggerName(), rendered)) {
            return Result.DENY;
        }
        aggregator.flush();
        return Result.NEUTRAL;
    }

    private void emitLoadingDiagnosticsIfNeeded(final LogEvent event) {
        if (Boolean.TRUE.equals(EMITTING_DIAGNOSTIC.get())
                || !LoadingTraceContext.isTrackingActive()
                || LoadingTraceContext.isCurrentThreadReported()) {
            return;
        }
        final LoadingTraceContext.ThreadSnapshot snapshot = LoadingTraceContext.snapshotCurrentThread();
        final List<String> suppressed = aggregator.drainCurrentThreadRecent();
        if (!snapshot.hasData() && suppressed.isEmpty()) {
            return;
        }
        LoadingTraceContext.markCurrentThreadReported();
        EMITTING_DIAGNOSTIC.set(Boolean.TRUE);
        try {
            LOGGER.error(LoadingTraceContext.formatDiagnosticReport(
                    "检测到加载期异常，已导出当前线程资源追踪信息",
                    event.getThrown(),
                    snapshot,
                    suppressed
            ));
        } finally {
            EMITTING_DIAGNOSTIC.remove();
        }
    }

}

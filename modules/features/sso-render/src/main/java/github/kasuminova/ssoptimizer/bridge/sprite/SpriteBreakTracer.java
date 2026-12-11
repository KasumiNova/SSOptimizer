package github.kasuminova.ssoptimizer.bridge.sprite;

import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import org.apache.log4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 主线程 Sprite 顶点流切流热点采样器（仅在 -Dssoptimizer.render.sprite.traceBreaks=true 时启用）。
 * 通过 StackWalker 提取首个桥接入口与前 3 层调用栈，每 10 秒输出 Top 15 高频切流摘要。
 */
public final class SpriteBreakTracer {
    private static final Logger LOGGER = Logger.getLogger(SpriteBreakTracer.class);
    private static final String BRIDGE_PREFIX = "github.kasuminova.ssoptimizer.bridge.";
    private static final String BRIDGE_SUPPORT_CLASS = BridgeSupport.class.getName();
    private static final String TRACER_CLASS = SpriteBreakTracer.class.getName();
    private static final StackWalker WALKER = StackWalker.getInstance();
    private static final long REPORT_INTERVAL_NANOS = 10_000_000_000L;
    private static final int TOP_LIMIT = 15;
    private static final int MAX_ENTRIES = 4096;
    private static final String OVERFLOW_KEY = "<overflow>";

    private static final Map<String, long[]> COUNTS = new HashMap<>();
    private static final AtomicInteger SAMPLE_COUNTER = new AtomicInteger();
    private static long nextReportNanos;

    private SpriteBreakTracer() {
    }

    public static void recordMainThreadFlush(final int spritesInStream, final int sampleMask) {
        final int stride = Math.max(1, sampleMask + 1);
        if ((SAMPLE_COUNTER.getAndIncrement() & 0x7FFFFFFF) % stride != 0) {
            return;
        }
        final String signature = captureSignature();
        synchronized (COUNTS) {
            final String key = (COUNTS.size() < MAX_ENTRIES || COUNTS.containsKey(signature))
                    ? signature
                    : OVERFLOW_KEY;
            final long[] stat = COUNTS.computeIfAbsent(key, ignored -> new long[2]);
            stat[0]++;
            stat[1] += spritesInStream;
            final long now = System.nanoTime();
            if (nextReportNanos == 0L) {
                nextReportNanos = now + REPORT_INTERVAL_NANOS;
                return;
            }
            if (now < nextReportNanos) {
                return;
            }
            nextReportNanos = now + REPORT_INTERVAL_NANOS;
            emitReportLocked(stride);
        }
    }

    private static String captureSignature() {
        return WALKER.walk(stream -> {
            final StringBuilder sb = new StringBuilder(128);
            String bridgeEntry = null;
            int callers = 0;
            final var it = stream.iterator();
            while (it.hasNext() && callers < 3) {
                final StackWalker.StackFrame frame = it.next();
                final String cls = frame.getClassName();
                if (cls.equals(TRACER_CLASS) || cls.equals(BRIDGE_SUPPORT_CLASS)) {
                    continue;
                }
                if (cls.startsWith(BRIDGE_PREFIX)) {
                    if (bridgeEntry == null) {
                        bridgeEntry = simpleName(cls) + '.' + frame.getMethodName();
                    }
                    continue;
                }
                if (cls.startsWith("java.") || cls.startsWith("jdk.") || cls.startsWith("sun.")) {
                    continue;
                }
                if (callers == 0) {
                    if (bridgeEntry != null) {
                        sb.append(bridgeEntry).append(" <- ");
                    } else {
                        sb.append("direct <- ");
                    }
                } else {
                    sb.append(" <- ");
                }
                sb.append(simpleName(cls)).append('.').append(frame.getMethodName())
                        .append(':').append(frame.getLineNumber());
                callers++;
            }
            if (sb.isEmpty()) {
                return bridgeEntry != null ? bridgeEntry : "<unknown>";
            }
            return sb.toString();
        });
    }

    private static String simpleName(final String className) {
        final int dot = className.lastIndexOf('.');
        return dot >= 0 ? className.substring(dot + 1) : className;
    }

    private static void emitReportLocked(final int sampleRate) {
        if (COUNTS.isEmpty()) {
            return;
        }
        final List<Map.Entry<String, long[]>> entries = new ArrayList<>(COUNTS.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        final StringBuilder out = new StringBuilder(512);
        out.append("[SSOptimizer] Sprite 主线程切流热点 Top ")
                .append(Math.min(TOP_LIMIT, entries.size()))
                .append("（10s, 采样率 1/").append(sampleRate).append("）：");
        final int limit = Math.min(TOP_LIMIT, entries.size());
        for (int i = 0; i < limit; i++) {
            final Map.Entry<String, long[]> entry = entries.get(i);
            final long flushes = entry.getValue()[0];
            final long sprites = entry.getValue()[1];
            final double avgSprites = flushes > 0 ? (double) sprites / flushes : 0.0;
            out.append(String.format("\n  #%d flushes=%d (est=%d, avgSprites=%.1f) %s",
                    i + 1, flushes, flushes * sampleRate, avgSprites, entry.getKey()));
        }
        COUNTS.clear();
        LOGGER.info(out.toString());
    }
}

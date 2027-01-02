package github.kasuminova.ssoptimizer.common.runtime;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.apache.log4j.Logger;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 接收由字节码改写重定向而来的游戏与模组显式 GC 调用。
 * 默认忽略调用以避免主线程在 ZGC 下同步等待完整 Major GC；
 * JDK {@code java.base} 内部（如 {@code java.nio.Bits.reserveMemory}）不经此入口，堆外内存回收保持原样。
 */
public final class ExplicitGcGuard {

    private static final Logger     LOGGER           = Logger.getLogger(ExplicitGcGuard.class);
    private static final AtomicLong SUPPRESSED_COUNT = new AtomicLong();

    private ExplicitGcGuard() {
    }

    public static void suppressSystemGc() {
        if (!SsoConfig.getBoolean(SsoConfigSchema.RUNTIME_SUPPRESS_EXPLICIT_GC)) {
            System.gc();
            return;
        }
        recordSuppressed("System.gc()");
    }

    public static void suppressRuntimeGc(final Runtime runtime) {
        Objects.requireNonNull(runtime, "runtime");
        if (!SsoConfig.getBoolean(SsoConfigSchema.RUNTIME_SUPPRESS_EXPLICIT_GC)) {
            runtime.gc();
            return;
        }
        recordSuppressed("Runtime.gc()");
    }

    public static long suppressedCount() {
        return SUPPRESSED_COUNT.get();
    }

    private static void recordSuppressed(final String source) {
        final long count = SUPPRESSED_COUNT.incrementAndGet();
        if (count == 1L || LOGGER.isDebugEnabled()) {
            LOGGER.debug("[SSOptimizer] 已拦截游戏/模组显式 GC 调用 (" + source + "), 累计次数=" + count);
        }
    }

}

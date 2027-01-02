package github.kasuminova.ssoptimizer.common.save;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.apache.log4j.Logger;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public final class ModPluginLoadTimer {

    private static final Logger LOGGER = Logger.getLogger(ModPluginLoadTimer.class);
    private static final int    TOP_N  = 15;

    private static final Map<String, long[]> TIMINGS = new LinkedHashMap<>();

    private ModPluginLoadTimer() {
    }

    public static boolean isEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.LOG_VERBOSE) || LOGGER.isDebugEnabled();
    }

    public static void record(final Class<?> pluginClass, final long nanos) {
        final long[] stats = TIMINGS.computeIfAbsent(pluginClass.getName(), key -> new long[2]);
        stats[0] += nanos;
        stats[1]++;
    }

    public static void dumpAndReset() {
        if (TIMINGS.isEmpty()) {
            return;
        }
        final StringBuilder sb = new StringBuilder("[SSO-Save] onGameLoad timings:");
        TIMINGS.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]))
                .limit(TOP_N)
                .forEach(e -> sb.append(String.format(Locale.ROOT, " %.0fms=%s(x%d)",
                        e.getValue()[0] / 1e6, e.getKey(), e.getValue()[1])));
        LOGGER.debug(sb.toString());
        TIMINGS.clear();
    }

}

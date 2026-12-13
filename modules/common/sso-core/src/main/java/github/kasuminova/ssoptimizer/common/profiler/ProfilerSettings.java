package github.kasuminova.ssoptimizer.common.profiler;

import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

import java.util.Objects;

/**
 * 性能分析相关的不可变配置视图。
 */
public record ProfilerSettings(boolean autoStartup,
                               boolean autoGameplay,
                               boolean autoSaveLoad,
                               ProfileEvent event,
                               int intervalMs,
                               ProfileFormat format) {
    public ProfilerSettings {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(format, "format");
        if (intervalMs <= 0) {
            throw new IllegalArgumentException("采样间隔必须大于 0 ms，实际: " + intervalMs);
        }
    }

    public static ProfilerSettings fromConfig(final SsoConfigData data) {
        Objects.requireNonNull(data, "data");
        return new ProfilerSettings(
                data.getBoolean(SsoConfigSchema.PROFILER_AUTO_STARTUP),
                data.getBoolean(SsoConfigSchema.PROFILER_AUTO_GAMEPLAY),
                data.getBoolean(SsoConfigSchema.PROFILER_AUTO_SAVE_LOAD),
                ProfileEvent.fromConfigValue(data.getString(SsoConfigSchema.PROFILER_EVENT)),
                data.getInt(SsoConfigSchema.PROFILER_INTERVAL_MS),
                ProfileFormat.fromConfigValue(data.getString(SsoConfigSchema.PROFILER_FORMAT))
        );
    }
}

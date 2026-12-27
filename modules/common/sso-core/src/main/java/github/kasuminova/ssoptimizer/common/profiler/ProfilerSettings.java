package github.kasuminova.ssoptimizer.common.profiler;

import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

import java.lang.constant.MethodTypeDesc;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** 一个会话使用同一份配置快照，录制过程中不再读取配置文件。 */
public record ProfilerSettings(boolean autoStartup,
                               boolean autoGameplay,
                               boolean autoSaveLoad,
                               ProfilerPreset preset,
                               ProfileEvent event,
                               Compression compression,
                               int intervalMs,
                               int wallIntervalMs,
                               int cpuIntervalUs,
                               int allocationIntervalKb,
                               String traceMethod,
                               String hardwareEvent,
                               int hardwarePeriod) {
    public enum Compression {
        ZSTD("Zstd 6"),
        SHUFFLE("重排（实验）"),
        NONE("不压缩");

        private final String displayName;

        Compression(final String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        public static List<String> configValues() {
            return Arrays.stream(values()).map(mode -> mode.name().toLowerCase(Locale.ROOT)).toList();
        }

        public static Compression fromConfigValue(final String value) {
            return valueOf(value.toUpperCase(Locale.ROOT));
        }
    }

    public ProfilerSettings {
        Objects.requireNonNull(preset, "preset");
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(compression, "compression");
        Objects.requireNonNull(traceMethod, "traceMethod");
        if (intervalMs <= 0 || wallIntervalMs <= 0 || allocationIntervalKb <= 0 || hardwarePeriod <= 0) {
            throw new IllegalArgumentException("采集间隔必须大于零");
        }
        final var cpuRange = SsoConfigSchema.PROFILER_CPU_INTERVAL_US;
        if (cpuIntervalUs < cpuRange.minValue() || cpuIntervalUs > cpuRange.maxValue()) {
            throw new IllegalArgumentException("高频 CPU 周期超出范围 " + cpuIntervalUs + " µs");
        }
        if (!ProfileEvent.HARDWARE_EVENTS.contains(hardwareEvent)) {
            throw new IllegalArgumentException("不支持的硬件事件 " + hardwareEvent);
        }
    }

    public static ProfilerSettings fromConfig(final SsoConfigData data) {
        Objects.requireNonNull(data, "data");
        return new ProfilerSettings(
                data.getBoolean(SsoConfigSchema.PROFILER_AUTO_STARTUP),
                data.getBoolean(SsoConfigSchema.PROFILER_AUTO_GAMEPLAY),
                data.getBoolean(SsoConfigSchema.PROFILER_AUTO_SAVE_LOAD),
                ProfilerPreset.fromConfigValue(data.getString(SsoConfigSchema.PROFILER_PRESET)),
                ProfileEvent.fromConfigValue(data.getString(SsoConfigSchema.PROFILER_EVENT)),
                Compression.fromConfigValue(data.getString(SsoConfigSchema.PROFILER_COMPRESSION)),
                data.getInt(SsoConfigSchema.PROFILER_INTERVAL_MS),
                data.getInt(SsoConfigSchema.PROFILER_WALL_INTERVAL_MS),
                data.getInt(SsoConfigSchema.PROFILER_CPU_INTERVAL_US),
                data.getInt(SsoConfigSchema.PROFILER_ALLOCATION_INTERVAL_KB),
                data.getString(SsoConfigSchema.PROFILER_TRACE_METHOD),
                data.getString(SsoConfigSchema.PROFILER_HARDWARE_EVENT),
                data.getInt(SsoConfigSchema.PROFILER_HARDWARE_PERIOD)
        );
    }

    /** 等待诊断提高 Wall 的时间分辨率，同时保留 CPU 对照。 */
    int effectiveWallIntervalMs() {
        return event == ProfileEvent.WALL ? intervalMs : wallIntervalMs;
    }

    String asyncOptions(final String platform) {
        // macOS 的 event=cpu 使用 WallClock 引擎，不能再同时启用 wall。
        final String cpu = "event=" + ("macos".equals(platform) ? "itimer" : "cpu") + ",interval=" + intervalMs + "ms";
        return switch (event) {
            case CPU, WALL -> cpu + ",wall=" + effectiveWallIntervalMs() + "ms";
            case EVENTS -> throw new IllegalStateException("仅记录事件模式不启用 async-profiler");
            case CPU_ONLY -> cpu;
            case CPU_CLOCK -> "event=cpu-clock,alluser,interval=" + cpuIntervalUs + "us,wall=" + wallIntervalMs + "ms";
            case ALLOC -> "alloc=" + allocationIntervalKb + "k";
            case LIVE -> "alloc=" + allocationIntervalKb + "k,live";
            case LOCK -> "lock=" + intervalMs + "ms";
            case NATIVE_LOCK -> "nativelock=" + intervalMs + "ms";
            case NATIVE_MEMORY -> "nativemem=" + allocationIntervalKb + "k";
            case TRACE -> "trace=" + checkedTraceMethod(traceMethod) + ":" + intervalMs + "ms";
            case HARDWARE -> "event=" + hardwareEvent + ",interval=" + hardwarePeriod;
        };
    }

    /**
     * Web 反混淆后仍复制录制命名空间的原始签名。按完整描述符选定重载，不加载类，
     * 拒绝 AP 通配符、参数分隔符、额外阈值及非 JVM 描述符。
     */
    static String checkedTraceMethod(final String method) {
        final int descriptor = method.indexOf('(');
        final int split = method.lastIndexOf('.', descriptor);
        if (split <= 0 || split + 1 >= descriptor || method.indexOf('.', descriptor) >= 0
                || method.startsWith(".") || method.contains("..")
                || method.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)
                || ",:*?=%".indexOf(c) >= 0)) {
            throw new IllegalArgumentException("请粘贴运行时完整方法签名，例如 example.Engine.update(F)V");
        }
        final String owner = method.substring(0, split).replace('/', '.');
        final String name = method.substring(split + 1, descriptor);
        if (owner.contains("..") || owner.startsWith(".") || owner.endsWith(".")
                || owner.chars().anyMatch(c -> ";[)".indexOf(c) >= 0)
                || name.chars().anyMatch(c -> "/;[)<>".indexOf(c) >= 0)) {
            throw new IllegalArgumentException("方法签名中的类名或方法名无效");
        }
        final String signature = method.substring(descriptor);
        MethodTypeDesc.ofDescriptor(signature);
        return owner + "." + name + signature;
    }
}

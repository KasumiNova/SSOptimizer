package github.kasuminova.ssoptimizer.common.profiler;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;

/**
 * 游戏内录制的采样目标。
 */
public enum ProfileEvent {

    CPU("cpu", "标准分析"),
    EVENTS("events", "仅记录事件"),
    CPU_ONLY("cpu-only", "轻量执行"),
    CPU_CLOCK("cpu-clock", "高频 CPU"),
    WALL("wall", "等待诊断"),
    ALLOC("alloc", "Java 分配"),
    LIVE("live", "存活对象"),
    LOCK("lock", "Java 锁竞争"),
    NATIVE_LOCK("nativelock", "原生锁竞争"),
    NATIVE_MEMORY("nativemem", "原生分配"),
    TRACE("trace", "方法追踪"),
    HARDWARE("hardware", "硬件计数器");

    public static final List<String> HARDWARE_EVENTS = List.of(
            "cycles", "instructions", "cache-misses", "cache-references", "branch-misses", "branch-instructions");

    private final String configValue;
    private final String displayName;

    ProfileEvent(final String configValue, final String displayName) {
        this.configValue = configValue;
        this.displayName = displayName;
    }

    public String configValue() {
        return configValue;
    }

    public String displayName() {
        return displayName;
    }

    public boolean supportedOn(final @Nullable String platform) {
        return switch (this) {
            case CPU, CPU_ONLY, EVENTS, ALLOC, LOCK -> true;
            case WALL, LIVE, NATIVE_LOCK, NATIVE_MEMORY, TRACE -> platform != null;
            case CPU_CLOCK, HARDWARE -> platform != null && platform.startsWith("linux-");
        };
    }

    public static List<String> configValues() {
        return Arrays.stream(values()).map(ProfileEvent::configValue).toList();
    }

    public static ProfileEvent fromConfigValue(final String value) {
        for (final ProfileEvent event : values()) {
            if (event.configValue.equalsIgnoreCase(value)) {
                return event;
            }
        }
        throw new IllegalArgumentException("未知的录制模式 " + value);
    }

}

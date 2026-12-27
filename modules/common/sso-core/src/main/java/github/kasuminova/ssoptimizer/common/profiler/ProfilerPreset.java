package github.kasuminova.ssoptimizer.common.profiler;

import java.util.Locale;

/** 性能分析采集档位。 */
public enum ProfilerPreset {
    BASIC("basic", "基础采样"),
    FRAME("frame", "帧分析"),
    DETAILED("detailed", "详细诊断");

    private final String configValue;
    private final String displayName;

    ProfilerPreset(final String configValue, final String displayName) {
        this.configValue = configValue;
        this.displayName = displayName;
    }

    public String configValue() {
        return configValue;
    }

    public String displayName() {
        return displayName;
    }

    public boolean includesFrameEvents() {
        return this == FRAME || this == DETAILED;
    }

    public boolean includesDetailedEvents() {
        return this == DETAILED;
    }

    public static ProfilerPreset fromConfigValue(final String value) {
        if (value == null) {
            return FRAME;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "basic" -> BASIC;
            case "detailed" -> DETAILED;
            default -> FRAME;
        };
    }
}

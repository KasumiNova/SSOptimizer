package github.kasuminova.ssoptimizer.common.profiler;

import java.util.Locale;

/**
 * Async Profiler 采样事件类型。
 */
public enum ProfileEvent {
    CPU("cpu"),
    WALL("wall"),
    ALLOC("alloc"),
    LOCK("lock");

    private final String configValue;

    ProfileEvent(final String configValue) {
        this.configValue = configValue;
    }

    public String configValue() {
        return configValue;
    }

    public static ProfileEvent fromConfigValue(final String value) {
        if (value == null) {
            return CPU;
        }
        final String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (final ProfileEvent event : values()) {
            if (event.configValue.equals(normalized)) {
                return event;
            }
        }
        return CPU;
    }
}

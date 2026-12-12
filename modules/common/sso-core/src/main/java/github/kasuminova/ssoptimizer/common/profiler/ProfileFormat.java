package github.kasuminova.ssoptimizer.common.profiler;

import java.util.Locale;

/**
 * Async Profiler 报告导出格式。
 */
public enum ProfileFormat {
    JFR("jfr", ".jfr"),
    HTML("html", ".html"),
    JFR_COLLAPSED("jfr+collapsed", ".jfr");

    private final String configValue;
    private final String primaryExtension;

    ProfileFormat(final String configValue, final String primaryExtension) {
        this.configValue = configValue;
        this.primaryExtension = primaryExtension;
    }

    public String configValue() {
        return configValue;
    }

    public String primaryExtension() {
        return primaryExtension;
    }

    public static ProfileFormat fromConfigValue(final String value) {
        if (value == null) {
            return JFR;
        }
        final String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (final ProfileFormat format : values()) {
            if (format.configValue.equals(normalized)) {
                return format;
            }
        }
        return JFR;
    }
}

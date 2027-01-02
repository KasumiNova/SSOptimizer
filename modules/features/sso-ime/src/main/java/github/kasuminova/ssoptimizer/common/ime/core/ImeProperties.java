package github.kasuminova.ssoptimizer.common.ime.core;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

import java.util.Locale;

public final class ImeProperties {

    private ImeProperties() {
    }

    public static boolean isEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.IME_ENABLE);
    }

    public static BackendMode backendMode() {
        final String raw = SsoConfig.getString(SsoConfigSchema.IME_BACKEND);
        if (raw == null) {
            return BackendMode.AUTO;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "fcitx5", "fcitx" -> BackendMode.FCITX5;
            case "sdl" -> BackendMode.SDL;
            case "none" -> BackendMode.NONE;
            default -> BackendMode.AUTO;
        };
    }

    public static boolean diagnosticsEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.LOG_VERBOSE);
    }

    public enum BackendMode {
        AUTO,
        FCITX5,
        SDL,
        NONE
    }

}

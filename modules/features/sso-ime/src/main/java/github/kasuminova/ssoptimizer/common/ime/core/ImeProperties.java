package github.kasuminova.ssoptimizer.common.ime.core;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;

public final class ImeProperties {
    private ImeProperties() {
    }

    public static boolean isEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.IME_ENABLE);
    }

    public static BackendMode backendMode() {
        return switch (SsoConfig.getString(SsoConfigSchema.IME_BACKEND)) {
            case "xim" -> BackendMode.LINUX_XIM;
            case "imm" -> BackendMode.WINDOWS_IMM;
            case "none" -> BackendMode.NONE;
            default -> BackendMode.AUTO;
        };
    }

    public static boolean diagnosticsEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.LOG_VERBOSE);
    }

    public enum BackendMode {
        AUTO,
        LINUX_XIM,
        WINDOWS_IMM,
        NONE
    }
}
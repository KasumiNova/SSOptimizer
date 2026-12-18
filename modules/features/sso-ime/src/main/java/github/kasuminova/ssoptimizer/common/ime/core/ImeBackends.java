package github.kasuminova.ssoptimizer.common.ime.core;

import github.kasuminova.ssoptimizer.common.ime.linux.LinuxXimImeBackend;
import github.kasuminova.ssoptimizer.common.ime.sdl.SdlImeBackend;
import github.kasuminova.ssoptimizer.common.ime.windows.WindowsImmImeBackend;
import org.apache.log4j.Logger;

import java.util.Locale;

public final class ImeBackends {
    private static final Logger LOGGER = Logger.getLogger(ImeBackends.class);

    private ImeBackends() {
    }

    public static ImeBackend createDefault() {
        return create(new SdlImeBackend(), new LinuxXimImeBackend(), new WindowsImmImeBackend());
    }

    public static ImeBackend create(final ImeBackend linuxBackend,
                                    final ImeBackend windowsBackend) {
        return create(new SdlImeBackend(), linuxBackend, windowsBackend);
    }

    public static ImeBackend create(final ImeBackend sdlBackend,
                                    final ImeBackend linuxBackend,
                                    final ImeBackend windowsBackend) {
        if (!ImeProperties.isEnabled()) {
            final ImeBackend backend = new NoopImeBackend();
            ImeDiagnostics.logBackendSelection(ImeProperties.backendMode(), false, backend);
            return backend;
        }

        final ImeProperties.BackendMode mode = ImeProperties.backendMode();
        final ImeBackend backend = switch (mode) {
            case NONE -> new NoopImeBackend();
            case SDL -> sdlBackend != null ? sdlBackend : new NoopImeBackend();
            case LINUX_XIM -> selectLegacyOrSdl(sdlBackend, linuxBackend, mode);
            case WINDOWS_IMM -> selectLegacyOrSdl(sdlBackend, windowsBackend, mode);
            case AUTO -> autoSelect(sdlBackend, linuxBackend, windowsBackend);
        };
        ImeDiagnostics.logBackendSelection(mode, true, backend);
        return backend;
    }

    private static ImeBackend selectLegacyOrSdl(final ImeBackend sdlBackend,
                                                final ImeBackend legacyBackend,
                                                final ImeProperties.BackendMode mode) {
        if (sdlBackend != null && sdlBackend.isAvailable()) {
            LOGGER.warn("[SSOptimizer] 检测到 SDL 窗口宿主，历史 IME 后端配置 " + mode + " 已自动切换为 SdlImeBackend");
            return sdlBackend;
        }
        return legacyBackend != null ? legacyBackend : new NoopImeBackend();
    }

    private static ImeBackend autoSelect(final ImeBackend sdlBackend,
                                         final ImeBackend linuxBackend,
                                         final ImeBackend windowsBackend) {
        if (sdlBackend != null && sdlBackend.isAvailable()) {
            return sdlBackend;
        }
        if (isLinux() && linuxBackend != null && linuxBackend.isAvailable()) {
            return linuxBackend;
        }
        if (isWindows() && windowsBackend != null && windowsBackend.isAvailable()) {
            return windowsBackend;
        }
        return new NoopImeBackend();
    }

    private static boolean isLinux() {
        return osName().contains("linux");
    }

    private static boolean isWindows() {
        return osName().contains("windows");
    }

    private static String osName() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    }
}
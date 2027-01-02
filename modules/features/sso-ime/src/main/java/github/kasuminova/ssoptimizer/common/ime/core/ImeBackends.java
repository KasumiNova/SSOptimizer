package github.kasuminova.ssoptimizer.common.ime.core;

import github.kasuminova.ssoptimizer.common.ime.fcitx5.Fcitx5DbusImeBackend;
import github.kasuminova.ssoptimizer.common.ime.sdl.SdlImeBackend;
import org.apache.log4j.Logger;

import java.util.Locale;

public final class ImeBackends {

    private static final Logger LOGGER = Logger.getLogger(ImeBackends.class);

    private ImeBackends() {
    }

    public static ImeBackend createDefault() {
        return create(new Fcitx5DbusImeBackend(), new SdlImeBackend());
    }

    public static ImeBackend create(final ImeBackend fcitx5Backend,
                                    final ImeBackend sdlBackend) {
        if (!ImeProperties.isEnabled()) {
            final ImeBackend backend = new NoopImeBackend();
            ImeDiagnostics.logBackendSelection(ImeProperties.backendMode(), false, backend);
            return backend;
        }

        final ImeProperties.BackendMode mode = ImeProperties.backendMode();
        final ImeBackend backend = switch (mode) {
            case NONE -> new NoopImeBackend();
            case FCITX5 -> selectFcitx5OrSdl(fcitx5Backend, sdlBackend);
            case SDL -> sdlBackend != null && sdlBackend.isAvailable() ? sdlBackend : new NoopImeBackend();
            case AUTO -> autoSelect(fcitx5Backend, sdlBackend);
        };
        ImeDiagnostics.logBackendSelection(mode, true, backend);
        return backend;
    }

    private static ImeBackend selectFcitx5OrSdl(final ImeBackend fcitx5Backend,
                                                final ImeBackend sdlBackend) {
        if (fcitx5Backend != null && fcitx5Backend.isAvailable()) {
            return fcitx5Backend;
        }
        if (sdlBackend != null && sdlBackend.isAvailable()) {
            LOGGER.warn("[SSOptimizer] 显式指定的 fcitx5 后端不可用，回退为 SdlImeBackend");
            return sdlBackend;
        }
        return new NoopImeBackend();
    }

    private static ImeBackend autoSelect(final ImeBackend fcitx5Backend,
                                         final ImeBackend sdlBackend) {
        if (isLinux() && fcitx5Backend != null && fcitx5Backend.isAvailable()) {
            return fcitx5Backend;
        }
        if (sdlBackend != null && sdlBackend.isAvailable()) {
            return sdlBackend;
        }
        return new NoopImeBackend();
    }

    private static boolean isLinux() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    }

}

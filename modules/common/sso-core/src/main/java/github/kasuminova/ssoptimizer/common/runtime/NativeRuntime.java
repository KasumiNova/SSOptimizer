package github.kasuminova.ssoptimizer.common.runtime;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * 按模块加载原生库并缓存成功或失败结果，加载失败时返回 false 并记录日志。
 * Windows 加载前预载同目录依赖，因为 {@code System.load()} 的隐式依赖搜索不包含目标 DLL 所在目录。
 */
public final class NativeRuntime {

    private static final Logger LOGGER = Logger.getLogger(NativeRuntime.class);

    private static final int NATIVE_ABI_VERSION = 1;

    private static final Map<String, Boolean> MODULE_LOAD_STATE = new HashMap<>();

    private static final String[] WINDOWS_DEPENDENCY_DLLS = {
            "libz.dll",
            "zlib1.dll",
            "brotlicommon.dll",
            "brotlidec.dll",
            "bz2.dll",
            "libpng16.dll",
            "freetype.dll"
    };

    private NativeRuntime() {
    }

    private static native int nativeLoadingAbiVersion();

    private static native int nativeTexcompressAbiVersion();

    private static native int nativeFontAbiVersion();

    private static native int nativeImeAbiVersion();

    public static synchronized boolean loadModule(final String moduleName) {
        final Boolean cached = MODULE_LOAD_STATE.get(moduleName);
        if (cached != null) {
            return cached;
        }

        final boolean result = attemptLoad(moduleName);
        MODULE_LOAD_STATE.put(moduleName, result);
        return result;
    }

    private static boolean attemptLoad(final String moduleName) {
        try {
            final Path nativePath = NativeLibraryResolver.resolve(moduleName);
            if (nativePath == null) {
                LOGGER.warn("[SSOptimizer] Native module '" + moduleName + "' not found; using Java fallbacks.");
                return false;
            }

            preloadWindowsDependencies(nativePath.getParent());
            System.load(nativePath.toString());
            if (!hasCompatibleAbi(moduleName)) {
                return false;
            }
            LOGGER.debug("[SSOptimizer] Native library loaded: " + nativePath);
            return true;
        } catch (UnsatisfiedLinkError e) {
            LOGGER.error("[SSOptimizer] Failed to link native module '" + moduleName + "'", e);
            return false;
        } catch (Throwable t) {
            LOGGER.warn("[SSOptimizer] Failed to load native module '" + moduleName + "': " + t.getMessage());
            return false;
        }
    }

    private static boolean hasCompatibleAbi(final String moduleName) {
        final int actualVersion = switch (moduleName) {
            case "loading" -> nativeLoadingAbiVersion();
            case "texcompress" -> nativeTexcompressAbiVersion();
            case "font" -> nativeFontAbiVersion();
            case "ime" -> nativeImeAbiVersion();
            default -> throw new IllegalArgumentException("Unknown native module: " + moduleName);
        };
        if (actualVersion == NATIVE_ABI_VERSION) {
            return true;
        }
        LOGGER.error("[SSOptimizer] Native module '" + moduleName + "' ABI mismatch: expected="
                + NATIVE_ABI_VERSION + ", actual=" + actualVersion + "; module disabled.");
        return false;
    }

    private static void preloadWindowsDependencies(final @Nullable Path nativeDir) {
        if (nativeDir == null || !System.getProperty("os.name", "").toLowerCase().contains("win")) {
            return;
        }
        for (final String dllName : WINDOWS_DEPENDENCY_DLLS) {
            final Path dllPath = nativeDir.resolve(dllName);
            if (Files.isRegularFile(dllPath)) {
                try {
                    System.load(dllPath.toAbsolutePath().toString());
                    LOGGER.debug("[SSOptimizer] Pre-loaded dependency: " + dllName);
                } catch (Throwable t) {
                    LOGGER.debug("[SSOptimizer] Skipped dependency " + dllName + ": " + t.getMessage());
                }
            }
        }
    }

}

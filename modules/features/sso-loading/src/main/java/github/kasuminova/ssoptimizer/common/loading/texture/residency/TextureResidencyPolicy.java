package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureConversionCache;

final class TextureResidencyPolicy {
    private static final long MIN_GPU_BYTES = 1L << 20;
    private static final long TRACK_MIN_GPU_BYTES = 64L << 10;
    private static final long IDLE_UNLOAD_MILLIS = 0L;
    private static final long PREVIEW_PROTECT_MILLIS = 300_000L;
    private static final long SWEEP_INTERVAL_MILLIS = 1_000L;
    private static final long COMPOSITION_REPORT_INTERVAL_MILLIS = 0L;
    private static final long MANAGEMENT_LOG_INTERVAL_MILLIS = 0L;
    private static final boolean MINIMAL_STARTUP = true;
    private static final String GRAPHICS_PREFIX = "graphics/";
    private static final String[] PREVIEW_PROTECTED_PREFIXES = {
            "graphics/ships/",
            "graphics/stations/",
            "graphics/weapons/"
    };
    private static final String[] EAGER_PREFIXES = {
            "graphics/icons/",
            "graphics/ui/",
            "graphics/hud/",
            "graphics/cursors/",
            "graphics/fonts/",
            "graphics/warroom/"
    };

    private TextureResidencyPolicy() {
    }

    static String configuredCompositionReportPath() {
        return null;
    }

    static boolean isEnabled() {
        return TextureConversionCache.isEnabled() && SsoConfig.getBoolean(SsoConfigSchema.LOADING_LAZY_TEXTURE);
    }

    static boolean isHotReloadEnabled() {
        return true;
    }

    static boolean shouldDefer(final String resourcePath,
                               final int sourceBytes,
                               final long estimatedGpuBytes) {
        if (isMinimalStartupTexture(resourcePath, estimatedGpuBytes)) {
            return true;
        }
        if (estimatedGpuBytes < minimumGpuBytes()) {
            return false;
        }
        if (sourceBytes < 131_072
                && !resourcePath.startsWith("graphics/backgrounds/")
                && !resourcePath.startsWith("graphics/terrain/")
                && !resourcePath.startsWith("graphics/planets/")) {
            return false;
        }
        return !isAlwaysEager(resourcePath);
    }

    static boolean minimalStartupEnabled() {
        return MINIMAL_STARTUP;
    }

    static boolean isMinimalStartupTexture(final String resourcePath,
                                           final long estimatedGpuBytes) {
        return minimalStartupEnabled()
                && isManagedGraphicsTexture(resourcePath)
                && estimatedGpuBytes >= trackMinimumGpuBytes();
    }

    static boolean shouldTrackResidency(final String resourcePath,
                                        final int sourceBytes,
                                        final long estimatedGpuBytes) {
        if (!isManagedGraphicsTexture(resourcePath)) {
            return false;
        }
        return estimatedGpuBytes >= trackMinimumGpuBytes();
    }

    static long idleUnloadMillis() {
        return IDLE_UNLOAD_MILLIS;
    }

    static long effectiveIdleUnloadMillis(final String resourcePath) {
        final long baseIdleMillis = idleUnloadMillis();
        if (!isPreviewProtectedTexture(resourcePath)) {
            return baseIdleMillis;
        }
        return Math.max(baseIdleMillis, PREVIEW_PROTECT_MILLIS);
    }

    static long trackMinimumGpuBytes() {
        return TRACK_MIN_GPU_BYTES;
    }

    static long sweepIntervalMillis() {
        return SWEEP_INTERVAL_MILLIS;
    }

    static long compositionReportIntervalMillis() {
        return COMPOSITION_REPORT_INTERVAL_MILLIS;
    }

    static long managementLogIntervalMillis() {
        return MANAGEMENT_LOG_INTERVAL_MILLIS;
    }

    static boolean isPreviewProtectedTexture(final String resourcePath) {
        final String normalized = TextureResourceLoader.normalizeResourcePath(resourcePath);
        for (final String prefix : PREVIEW_PROTECTED_PREFIXES) {
            if (normalized.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static long minimumGpuBytes() {
        return MIN_GPU_BYTES;
    }

    private static boolean isAlwaysEager(final String resourcePath) {
        for (final String prefix : EAGER_PREFIXES) {
            if (resourcePath.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isManagedGraphicsTexture(final String resourcePath) {
        return resourcePath != null
                && !resourcePath.isEmpty()
                && resourcePath.startsWith(GRAPHICS_PREFIX)
                && !isAlwaysEager(resourcePath);
    }
}

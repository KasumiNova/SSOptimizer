package github.kasuminova.ssoptimizer.common.runtime;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public final class SsoVersion {

    private static final Logger LOGGER = Logger.getLogger(SsoVersion.class);

    private static final String VERSION_RESOURCE        = "/META-INF/ssoptimizer-version.txt";
    private static final String PLACEHOLDER_DEV_VERSION = "0.0.0-dev";
    private static final String FALLBACK_VERSION        = "dev";

    private static volatile @Nullable String launchVersion;
    private static volatile @Nullable String cachedBundledVersion;

    private SsoVersion() {
    }

    public static void setLaunchVersion(final @Nullable String version) {
        final String normalized = normalize(version);
        if (normalized != null && !PLACEHOLDER_DEV_VERSION.equals(normalized)) {
            launchVersion = normalized;
        }
    }

    public static String current() {
        final String fromLaunch = launchVersion;
        if (fromLaunch != null) {
            return fromLaunch;
        }
        String bundled = cachedBundledVersion;
        if (bundled == null) {
            bundled = resolveBundledVersion();
            cachedBundledVersion = bundled;
        }
        return bundled;
    }

    public static String formatGameVersion(final @Nullable String vanillaVersion) {
        return formatGameVersion(vanillaVersion, current());
    }

    static String formatGameVersion(final @Nullable String vanillaVersion, final @Nullable String ssoVersion) {
        final String normalizedSso = normalize(ssoVersion);
        final String resolvedSso = normalizedSso != null ? normalizedSso : FALLBACK_VERSION;
        final String trimmedVanilla = vanillaVersion != null ? vanillaVersion.trim() : "";
        if (trimmedVanilla.isEmpty()) {
            return "SSO " + resolvedSso;
        }
        if (trimmedVanilla.contains("(SSO ")) {
            return trimmedVanilla;
        }
        return trimmedVanilla + " (SSO " + resolvedSso + ")";
    }

    private static String resolveBundledVersion() {
        final Package pkg = SsoVersion.class.getPackage();
        final String fromManifest = pkg != null ? normalize(pkg.getImplementationVersion()) : null;
        if (fromManifest != null && !PLACEHOLDER_DEV_VERSION.equals(fromManifest)) {
            return fromManifest;
        }
        final String fromResource = readVersionResource();
        if (fromResource != null && !PLACEHOLDER_DEV_VERSION.equals(fromResource)) {
            return fromResource;
        }
        return FALLBACK_VERSION;
    }

    private static @Nullable String readVersionResource() {
        try (InputStream stream = SsoVersion.class.getResourceAsStream(VERSION_RESOURCE)) {
            if (stream == null) {
                return null;
            }
            return normalize(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            LOGGER.warn("[SSOptimizer] 读取内置版本资源失败: " + VERSION_RESOURCE, e);
            return null;
        }
    }

    private static @Nullable String normalize(final @Nullable String raw) {
        if (raw == null) {
            return null;
        }
        final String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

}

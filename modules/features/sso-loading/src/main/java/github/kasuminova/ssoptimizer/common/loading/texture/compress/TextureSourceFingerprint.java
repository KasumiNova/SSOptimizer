package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

public record TextureSourceFingerprint(
        String resolvedSourcePath,
        long lastModifiedMillis,
        long sizeBytes
) {

    private static final Logger LOGGER = Logger.getLogger(TextureSourceFingerprint.class);

    public int byteLength() {
        return sizeBytes > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(0L, sizeBytes);
    }

    public static @Nullable TextureSourceFingerprint probe(final @Nullable String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            return null;
        }
        for (final String candidate : candidatePaths(resourcePath)) {
            try {
                final Path path = Path.of(candidate).toAbsolutePath().normalize();
                final BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
                if (!attrs.isRegularFile()) {
                    continue;
                }
                return new TextureSourceFingerprint(
                        path.toString(),
                        attrs.lastModifiedTime().toMillis(),
                        attrs.size()
                );
            } catch (NoSuchFileException e) {
                LOGGER.trace("[SSOptimizer] Texture source candidate missing: " + candidate);
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("[SSOptimizer] Failed to probe texture source fingerprint at " + candidate + ": " + e.getMessage(), e);
            }
        }
        return null;
    }

    private static String[] candidatePaths(final String resourcePath) {
        final String normalized = resourcePath.startsWith("/")
                ? resourcePath.substring(1).replace('\\', '/')
                : resourcePath.replace('\\', '/');
        if (normalized.equals(resourcePath)) {
            return new String[] {resourcePath};
        }
        return new String[] {resourcePath, normalized};
    }

}

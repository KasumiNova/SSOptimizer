package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class TextureManagementReport {

    private TextureManagementReport() {
    }

    static Path exportTextureCompositionReport(final List<TextureCompositionReport.TextureEntry> entries,
                                               final String outputPath,
                                               final Instant generatedAt)
            throws IOException {
        final Path target = resolveReportPath(outputPath);
        final Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(target, TextureCompositionReport.render(entries, generatedAt),
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        return target;
    }

    static Path resolveReportPath(final String configuredPath) {
        if (configuredPath == null || configuredPath.isBlank()) {
            throw new IllegalArgumentException("Texture composition report path is blank");
        }
        final Path path = Path.of(configuredPath);
        if (path.isAbsolute()) {
            return path.normalize();
        }
        final String logsDir = System.getProperty("com.fs.starfarer.settings.paths.logs", ".");
        return Path.of(logsDir).resolve(path).toAbsolutePath().normalize();
    }

    static String formatManagementSummary(final List<TextureCompositionReport.TextureEntry> entries,
                                          final long recentlyEvictedTextures,
                                          final long totalEvictedTextures) {
        long trackedBytes = 0L;
        long residentBytes = 0L;
        long evictableBytes = 0L;
        int residentCount = 0;
        final Map<String, Long> residentByGroup = new HashMap<>();

        for (final TextureCompositionReport.TextureEntry entry : entries) {
            final long gpuBytes = entry.estimatedGpuBytes();
            trackedBytes += gpuBytes;
            if ("resident".equals(entry.state())) {
                residentCount++;
                residentBytes += gpuBytes;
                if (entry.evictable()) {
                    evictableBytes += gpuBytes;
                }
                residentByGroup.merge(TextureCompositionReport.groupKey(entry.resourcePath()), gpuBytes, Long::sum);
            }
        }

        return String.format(Locale.ROOT,
                "[SSOptimizer] Texture manager summary: tracked=%d managedResident=%d nonResident=%d trackedMiB=%.1f managedResidentMiB=%.1f evictableResidentMiB=%.1f recentlyEvicted=%d totalEvicted=%d topResidentGroups=%s",
                entries.size(),
                residentCount,
                entries.size() - residentCount,
                toMiB(trackedBytes),
                toMiB(residentBytes),
                toMiB(evictableBytes),
                recentlyEvictedTextures,
                totalEvictedTextures,
                summarizeTopGroups(residentByGroup));
    }

    private static String summarizeTopGroups(final Map<String, Long> groups) {
        if (groups.isEmpty()) {
            return "(none)";
        }
        final List<Map.Entry<String, Long>> sorted = new ArrayList<>(groups.entrySet());
        sorted.sort(Comparator.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue)
                .reversed()
                .thenComparing(Map.Entry::getKey));

        final StringBuilder out = new StringBuilder();
        final int limit = Math.min(3, sorted.size());
        for (int i = 0; i < limit; i++) {
            final Map.Entry<String, Long> entry = sorted.get(i);
            if (i > 0) {
                out.append(", ");
            }
            out.append(entry.getKey()).append('=')
                    .append(String.format(Locale.ROOT, "%.1fMiB", toMiB(entry.getValue())));
        }
        return out.toString();
    }

    private static double toMiB(final long bytes) {
        return bytes / (1024.0 * 1024.0);
    }

}

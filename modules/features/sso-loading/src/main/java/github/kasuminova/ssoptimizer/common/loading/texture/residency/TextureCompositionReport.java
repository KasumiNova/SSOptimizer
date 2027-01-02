package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport;
import github.kasuminova.ssoptimizer.util.io.ResourcePaths;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

final class TextureCompositionReport {

    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private static final long HOT_BIND_WINDOW_MILLIS    = 5_000L;
    private static final long WARM_BIND_WINDOW_MILLIS   = 15_000L;
    private static final long COLD_BIND_WINDOW_MILLIS   = 30_000L;
    private static final long HIGH_BIND_COUNT           = 128L;
    private static final long ACTIVE_RUNTIME_BIND_COUNT = 8L;

    private static final String[] ACTIVE_RUNTIME_PREFIXES = {
            "graphics/ships/", "graphics/weapons/", "graphics/fx/", "graphics/shaders/",
            "graphics/damage/", "graphics/debris/", "graphics/missiles/", "graphics/stations/",
            "graphics/material/", "graphics/normal/", "graphics/surface/", "graphics/maps/",
            "graphics/backgrounds/background"
    };

    private static final String[] PRELOAD_HEAVY_PREFIXES = {
            "graphics/portraits/", "graphics/illustrations/", "graphics/intel/",
            "graphics/planets/", "graphics/planet/", "graphics/backgrounds/",
            "graphics/icon/"
    };

    private TextureCompositionReport() {
    }

    static String render(final List<TextureEntry> entries, final Instant generatedAt) {
        final List<TextureEntry> sorted = new ArrayList<>(entries);
        sorted.sort(Comparator.comparingLong(TextureEntry::estimatedGpuBytes).reversed()
                .thenComparing(TextureEntry::resourcePath));

        final StatsAccumulator total = new StatsAccumulator();
        final Map<String, StatsAccumulator> groups = new TreeMap<>();
        final Map<String, StatsAccumulator> retention = new TreeMap<>();
        final Map<TextureEntry, RetentionAssessment> assessments = new HashMap<>(sorted.size());

        for (final TextureEntry entry : sorted) {
            total.accumulate(entry);
            groups.computeIfAbsent(groupKey(entry.resourcePath()), ignored -> new StatsAccumulator()).accumulate(entry);
            final RetentionAssessment assessment = classifyRetention(entry);
            assessments.put(entry, assessment);
            retention.computeIfAbsent(assessment.advice(), ignored -> new StatsAccumulator()).accumulate(entry);
        }

        final StringBuilder out = new StringBuilder(Math.max(8_192, sorted.size() * 220));
        out.append("# SSOptimizer texture composition report\n")
                .append("# generated_at\t").append(TIMESTAMP_FORMAT.format(generatedAt)).append("\n\n")
                .append("[summary]\nmetric\tvalue\n")
                .append("tracked_textures\t").append(total.count).append('\n')
                .append("resident_textures\t").append(total.residentCount).append('\n')
                .append("non_resident_textures\t").append(total.nonResidentCount()).append('\n')
                .append("tracked_estimated_gpu_bytes\t").append(total.estimatedGpuBytes).append('\n')
                .append("resident_estimated_gpu_bytes\t").append(total.residentGpuBytes).append('\n')
                .append("evictable_resident_estimated_gpu_bytes\t").append(total.evictableResidentGpuBytes).append("\n\n")
                .append("[retention_summary]\nadvice\tcount\tresident_count\testimated_gpu_bytes\tresident_gpu_bytes\n");

        for (final Map.Entry<String, StatsAccumulator> retained : retention.entrySet()) {
            final StatsAccumulator s = retained.getValue();
            appendTsv(out, retained.getKey(), s.count, s.residentCount, s.estimatedGpuBytes, s.residentGpuBytes);
        }

        out.append("\n[group_summary]\n")
                .append("group\tcount\tresident_count\tnon_resident_count\testimated_gpu_bytes\tresident_gpu_bytes\tevictable_resident_gpu_bytes\n");
        for (final Map.Entry<String, StatsAccumulator> grouped : groups.entrySet()) {
            final StatsAccumulator s = grouped.getValue();
            appendTsv(out, grouped.getKey(), s.count, s.residentCount, s.nonResidentCount(),
                    s.estimatedGpuBytes, s.residentGpuBytes, s.evictableResidentGpuBytes);
        }

        out.append("\n[texture_details]\n")
                .append("retention_advice\tretention_reason\tstate\tcompression\tevictable\tbind_count\tlast_bind_ago_ms\testimated_gpu_bytes\timage_width\timage_height\ttexture_width\ttexture_height\ttexture_id\tresource_path\tsource_hash\n");
        for (final TextureEntry entry : sorted) {
            RetentionAssessment assessment = assessments.get(entry);
            if (assessment == null) {
                assessment = classifyRetention(entry);
            }
            appendTsv(out,
                    assessment.advice(), sanitize(assessment.reason()), entry.state(),
                    entry.compression().name().toLowerCase(Locale.ROOT), entry.evictable(),
                    entry.bindCount(), entry.lastBindAgoMillis(), entry.estimatedGpuBytes(),
                    entry.imageWidth(), entry.imageHeight(), entry.textureWidth(), entry.textureHeight(),
                    entry.textureId(), sanitize(entry.resourcePath()), entry.sourceHash());
        }
        return out.toString();
    }

    static RetentionAssessment classifyRetention(final @Nullable TextureEntry entry) {
        if (entry == null) {
            return new RetentionAssessment("not_needed_now", "missing texture entry");
        }
        final String resourcePath = entry.resourcePath() == null ? "" : entry.resourcePath();
        if (!"resident".equals(entry.state())) {
            return switch (entry.state()) {
                case "deferred-awaiting-first-bind" ->
                    new RetentionAssessment("not_needed_now", "metadata-only preload; upload only after first bind");
                case "evicted-awaiting-reload" ->
                    new RetentionAssessment("not_needed_now", "already evicted from VRAM and reloads on demand");
                default -> new RetentionAssessment("not_needed_now", "not resident at capture time");
            };
        }
        if (entry.bindCount() >= HIGH_BIND_COUNT) {
            return new RetentionAssessment("required_now", "very high bind count during capture window");
        }
        if (entry.lastBindAgoMillis() <= HOT_BIND_WINDOW_MILLIS) {
            return new RetentionAssessment("required_now", "bound within the last 5 seconds");
        }
        if (startsWithAny(resourcePath, ACTIVE_RUNTIME_PREFIXES)
                && (entry.bindCount() >= ACTIVE_RUNTIME_BIND_COUNT || entry.lastBindAgoMillis() <= WARM_BIND_WINDOW_MILLIS)) {
            return new RetentionAssessment("required_now", "active runtime asset group still being touched");
        }
        if (startsWithAny(resourcePath, PRELOAD_HEAVY_PREFIXES) && entry.bindCount() <= 1L) {
            return new RetentionAssessment("optional_resident", "likely startup/menu/codex preload rather than live hotspot");
        }
        if (entry.bindCount() == 0L && entry.lastBindAgoMillis() >= COLD_BIND_WINDOW_MILLIS) {
            return new RetentionAssessment("optional_resident", "resident but never rebound after startup");
        }
        if (entry.bindCount() <= 2L && entry.lastBindAgoMillis() >= WARM_BIND_WINDOW_MILLIS) {
            return new RetentionAssessment("optional_resident", "cold resident candidate with low reuse");
        }
        return new RetentionAssessment("optional_resident", "resident but not currently proven hot");
    }

    static String groupKey(final @Nullable String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) {
            return "(unknown)";
        }
        final String normalized = ResourcePaths.normalize(resourcePath);
        if (normalized.isEmpty()) {
            return "(unknown)";
        }
        final int firstSlash = normalized.indexOf('/');
        if (firstSlash < 0) {
            return normalized;
        }
        final int secondSlash = normalized.indexOf('/', firstSlash + 1);
        return secondSlash < 0 ? normalized : normalized.substring(0, secondSlash);
    }

    private static boolean startsWithAny(final String path, final String[] prefixes) {
        for (final String prefix : prefixes) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static void appendTsv(final StringBuilder out, final Object... columns) {
        for (int i = 0; i < columns.length; i++) {
            if (i > 0) {
                out.append('\t');
            }
            out.append(columns[i]);
        }
        out.append('\n');
    }

    private static String sanitize(final @Nullable String text) {
        return text == null ? "" : text.replace('\t', ' ').replace('\n', ' ');
    }

    record TextureEntry(
            String resourcePath,
            String state,
            TextureCompressionSupport.Format compression,
            boolean evictable,
            long bindCount,
            long lastBindAgoMillis,
            int imageWidth,
            int imageHeight,
            int textureWidth,
            int textureHeight,
            long estimatedGpuBytes,
            int textureId,
            String sourceHash
    ) {
    }

    record RetentionAssessment(String advice, String reason) {
    }

    private static final class StatsAccumulator {

        int  count;
        int  residentCount;
        long estimatedGpuBytes;
        long residentGpuBytes;
        long evictableResidentGpuBytes;

        void accumulate(final TextureEntry entry) {
            count++;
            estimatedGpuBytes += entry.estimatedGpuBytes();
            if ("resident".equals(entry.state())) {
                residentCount++;
                residentGpuBytes += entry.estimatedGpuBytes();
                if (entry.evictable()) {
                    evictableResidentGpuBytes += entry.estimatedGpuBytes();
                }
            }
        }

        int nonResidentCount() {
            return count - residentCount;
        }

    }

}

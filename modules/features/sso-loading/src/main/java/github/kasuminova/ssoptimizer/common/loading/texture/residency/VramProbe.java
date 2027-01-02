package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public final class VramProbe {

    private static final Path DRM_SYSFS_ROOT   = Path.of("/sys/class/drm");
    private static final Path PROC_SELF_FDINFO = Path.of("/proc/self/fdinfo");

    private static final Logger LOGGER = Logger.getLogger(VramProbe.class);

    private static final AtomicBoolean UNSUPPORTED_LOGGED = new AtomicBoolean(false);

    private VramProbe() {
    }

    public static @Nullable String queryStatus() {
        final List<Path> drmCards = listDrmCards(DRM_SYSFS_ROOT);
        final String sysfsBody = querySysfsBody(drmCards);
        final String procStatus = queryProcFdinfo(PROC_SELF_FDINFO, drmCards);
        if (sysfsBody != null) {
            return procStatus == null ? sysfsBody + " (sysfs)" : sysfsBody + ' ' + procStatus + " (sysfs+fdinfo)";
        }
        if (procStatus != null) {
            return "vram " + procStatus + " (fdinfo)";
        }
        if (UNSUPPORTED_LOGGED.compareAndSet(false, true)) {
            LOGGER.debug("[SSOptimizer] VRAM 探测不可用：非 Linux DRM sysfs 环境");
        }
        return null;
    }

    private static List<Path> listDrmCards(final @Nullable Path drmRoot) {
        if (drmRoot == null || !Files.isDirectory(drmRoot)) {
            return List.of();
        }
        final List<Path> cards = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(drmRoot, "card[0-9]*")) {
            for (final Path entry : stream) {
                if (!entry.getFileName().toString().contains("-")) {
                    cards.add(entry);
                }
            }
        } catch (IOException e) {
            LOGGER.warn("[SSOptimizer] VRAM sysfs 扫描失败（" + drmRoot + "）: " + e);
            return List.of();
        }
        cards.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return cards;
    }

    private static @Nullable String querySysfsBody(final List<Path> cards) {
        if (cards.isEmpty()) {
            return null;
        }
        final StringBuilder sb = new StringBuilder("vram");
        int found = 0;
        for (final Path card : cards) {
            final Path device = card.resolve("device");
            final Long total = readLongQuietly(device.resolve("mem_info_vram_total"));
            final Long used = readLongQuietly(device.resolve("mem_info_vram_used"));
            if (total == null || used == null) {
                continue;
            }
            sb.append(' ').append(card.getFileName()).append(": used=").append(used >> 20)
                    .append("MiB total=").append(total >> 20).append("MiB");
            found++;
        }
        return found > 0 ? sb.toString() : null;
    }

    private static @Nullable Long readLongQuietly(final Path file) {
        try {
            return Long.parseLong(Files.readString(file, StandardCharsets.US_ASCII).trim());
        } catch (IOException | NumberFormatException e) {
            return null;
        }
    }

    // 同一 DRM 缓冲可能经多个 fd 重复计数，因此按 PCI 设备聚合时取各 fd 最大值。
    private static @Nullable String queryProcFdinfo(final @Nullable Path fdinfoDir, final List<Path> drmCards) {
        if (fdinfoDir == null || !Files.isDirectory(fdinfoDir)) {
            return null;
        }
        final Map<String, long[]> byPdev = new HashMap<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(fdinfoDir)) {
            for (final Path entry : stream) {
                parseFdinfoEntry(entry, byPdev);
            }
        } catch (IOException e) {
            LOGGER.warn("[SSOptimizer] VRAM fdinfo 扫描失败（" + fdinfoDir + "）: " + e);
            return null;
        }
        if (byPdev.isEmpty()) {
            return null;
        }

        final Map<String, String> cardNames = resolveCardNames(drmCards);
        final List<String> segments = new ArrayList<>(byPdev.size());
        byPdev.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> {
                    final long[] vramGtt = e.getValue();
                    final String pdev = e.getKey();
                    final String card = cardNames.getOrDefault(pdev, pdev.length() > 5 ? pdev.substring(5) : pdev);
                    segments.add("proc=" + (vramGtt[0] / 1024L) + "MiB(gtt " + (vramGtt[1] / 1024L) + "MiB)@" + card);
                });
        return String.join(" ", segments);
    }

    private static void parseFdinfoEntry(final Path entry, final Map<String, long[]> byPdev) {
        final List<String> lines;
        try {
            lines = Files.readAllLines(entry, StandardCharsets.US_ASCII);
        } catch (IOException e) {
            return;
        }

        String pdev = null;
        Long vramKb = null;
        Long gttKb = null;
        for (final String line : lines) {
            if (line.startsWith("drm-pdev:")) {
                pdev = line.substring("drm-pdev:".length()).trim();
            } else if (line.startsWith("drm-memory-vram:")) {
                vramKb = parseKibValue(line.substring("drm-memory-vram:".length()));
            } else if (line.startsWith("drm-memory-gtt:")) {
                gttKb = parseKibValue(line.substring("drm-memory-gtt:".length()));
            }
        }
        if (pdev == null || vramKb == null) {
            return;
        }
        final long[] aggregate = byPdev.computeIfAbsent(pdev, k -> new long[2]);
        aggregate[0] = Math.max(aggregate[0], vramKb);
        aggregate[1] = Math.max(aggregate[1], gttKb == null ? 0L : gttKb);
    }

    private static @Nullable Long parseKibValue(final String raw) {
        final String trimmed = raw.trim();
        final int space = trimmed.indexOf(' ');
        try {
            return Long.parseLong(space > 0 ? trimmed.substring(0, space) : trimmed);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Map<String, String> resolveCardNames(final List<Path> drmCards) {
        final Map<String, String> names = new HashMap<>(drmCards.size());
        for (final Path card : drmCards) {
            try {
                final Path real = card.resolve("device").toRealPath();
                names.put(real.getFileName().toString(), card.getFileName().toString());
            } catch (IOException e) {
                LOGGER.debug("[SSOptimizer] 无法解析 DRM 卡片设备链接 " + card + ": " + e.getMessage());
            }
        }
        return names;
    }

}

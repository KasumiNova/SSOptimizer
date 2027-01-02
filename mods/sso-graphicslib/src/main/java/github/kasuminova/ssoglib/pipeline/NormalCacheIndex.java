package github.kasuminova.ssoglib.pipeline;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class NormalCacheIndex {

    private static final Logger LOGGER = Logger.getLogger(NormalCacheIndex.class);
    private static final String HEADER = "# sso-graphicslib-normal-index v1";

    public record Entry(
            String cacheRelPath,
            String sourcePathKey,
            long sourceSizeBytes,
            long sourceLastModifiedMillis,
            int width,
            int height
    ) {

        public boolean matchesSource(String pathKey, long sizeBytes, long lastModifiedMillis) {
            return width > 0
                    && height > 0
                    && sourceSizeBytes == sizeBytes
                    && sourceLastModifiedMillis == lastModifiedMillis
                    && sourcePathKey.equals(pathKey);
        }

    }

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();

    private final AtomicLong mutationSeq = new AtomicLong(0L);
    private volatile long    savedSeq    = 0L;

    public static NormalCacheIndex load(@Nullable Path file) {
        NormalCacheIndex index = new NormalCacheIndex();
        if (file == null || !Files.isRegularFile(file)) {
            return index;
        }
        int skippedMalformed = 0;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String header = reader.readLine();
            if (!HEADER.equals(header)) {
                LOGGER.info("[SSO-GraphicsLib] 增量法线缓存索引版本头不匹配，将重建索引: " + file);
                return index;
            }
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') {
                    continue;
                }
                Entry parsed = parseLine(line);
                if (parsed != null) {
                    index.entries.put(parsed.cacheRelPath(), parsed);
                } else {
                    skippedMalformed++;
                }
            }
        } catch (IOException e) {
            LOGGER.warn("[SSO-GraphicsLib] 读取增量法线缓存索引失败，将重建索引: " + file + " (" + e.getMessage() + ")");
        }
        if (skippedMalformed > 0) {
            LOGGER.warn("[SSO-GraphicsLib] 增量法线缓存索引包含 " + skippedMalformed + " 条格式异常记录，已跳过: " + file);
        }
        return index;
    }

    public @Nullable Entry get(@Nullable String cacheRelPath) {
        return cacheRelPath == null ? null : entries.get(cacheRelPath);
    }

    public void put(@Nullable Entry entry) {
        if (entry == null || entry.cacheRelPath() == null || entry.cacheRelPath().isEmpty()) {
            return;
        }
        Entry previous = entries.put(entry.cacheRelPath(), entry);
        if (!entry.equals(previous)) {
            mutationSeq.incrementAndGet();
        }
    }

    public boolean isDirty() {
        return mutationSeq.get() != savedSeq;
    }

    public int size() {
        return entries.size();
    }

    public void save(@Nullable Path file) throws IOException {
        if (file == null || !isDirty()) {
            return;
        }
        long snapshotSeq = mutationSeq.get();
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tempFile = file.resolveSibling(file.getFileName() + ".tmp");
        Map<String, Entry> sorted = new TreeMap<>(entries);
        try {
            try (BufferedWriter writer = Files.newBufferedWriter(tempFile, StandardCharsets.UTF_8)) {
                writer.write(HEADER);
                writer.newLine();
                for (Entry entry : sorted.values()) {
                    writer.write(sanitizeField(entry.cacheRelPath()));
                    writer.write('\t');
                    writer.write(sanitizeField(entry.sourcePathKey()));
                    writer.write('\t');
                    writer.write(Long.toString(entry.sourceSizeBytes()));
                    writer.write('\t');
                    writer.write(Long.toString(entry.sourceLastModifiedMillis()));
                    writer.write('\t');
                    writer.write(Integer.toString(entry.width()));
                    writer.write('\t');
                    writer.write(Integer.toString(entry.height()));
                    writer.newLine();
                }
            }
            Files.move(tempFile, file, StandardCopyOption.REPLACE_EXISTING);
            savedSeq = snapshotSeq;
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    private static @Nullable Entry parseLine(String line) {
        String[] parts = line.split("\t", -1);
        if (parts.length != 6) {
            return null;
        }
        if (parts[0].isEmpty() || parts[1].isEmpty()) {
            return null;
        }
        try {
            long size = Long.parseLong(parts[2]);
            long mtime = Long.parseLong(parts[3]);
            int width = Integer.parseInt(parts[4]);
            int height = Integer.parseInt(parts[5]);
            if (size < 0L || width <= 0 || height <= 0) {
                return null;
            }
            return new Entry(parts[0], parts[1], size, mtime, width, height);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String sanitizeField(String value) {
        return value.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ');
    }

}

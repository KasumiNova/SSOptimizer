package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import com.fs.util.ResourceLoader;
import github.kasuminova.ssoptimizer.bootstrap.ServiceRegistry;
import github.kasuminova.ssoptimizer.common.runtime.FontResourceOverride;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

public final class StartupFontTexturePreloader {

    private static final Logger LOGGER           = Logger.getLogger(StartupFontTexturePreloader.class);
    private static final int    MAX_HEADER_LINES = 64;

    private static final Object      LOCK         = new Object();
    private static final Set<String> QUEUED_FONTS = new LinkedHashSet<>();

    private StartupFontTexturePreloader() {
    }

    public static void beginSession() {
        synchronized (LOCK) {
            QUEUED_FONTS.clear();
        }
    }

    public static void registerQueuedFont(final @Nullable String fontPath) {
        if (fontPath == null || fontPath.isBlank()) {
            return;
        }
        if (isOverriddenFont(fontPath)) {
            return;
        }
        synchronized (LOCK) {
            QUEUED_FONTS.add(fontPath);
        }
    }

    public static void enqueuePendingFontTextures(final @Nullable Consumer<String> enqueueImage) {
        if (enqueueImage == null) {
            return;
        }
        final List<String> fonts;
        synchronized (LOCK) {
            if (QUEUED_FONTS.isEmpty()) {
                return;
            }
            fonts = new ArrayList<>(QUEUED_FONTS);
            QUEUED_FONTS.clear();
        }

        final ResourceLoader loader = ResourceLoader.getInstance();
        final Set<String> discoveredTextures = new LinkedHashSet<>(fonts.size());
        for (final String fontPath : fonts) {
            if (isOverriddenFont(fontPath)) {
                continue;
            }
            try (InputStream stream = loader.openStream(fontPath)) {
                if (stream == null) {
                    continue;
                }
                final String texPath = parseFirstPageTexturePath(fontPath, stream);
                if (texPath != null && !texPath.isBlank()) {
                    discoveredTextures.add(texPath);
                }
            } catch (final IOException | RuntimeException e) {
                LOGGER.debug("[SSOptimizer] 预扫描字体贴图路径失败: " + fontPath + ": " + e.getMessage());
            }
        }

        for (final String texPath : discoveredTextures) {
            enqueueImage.accept(texPath);
        }
    }

    static @Nullable String parseFirstPageTexturePath(final @Nullable String fontPath, final @Nullable InputStream stream)
            throws IOException {
        if (fontPath == null || fontPath.isBlank() || stream == null) {
            return null;
        }
        final BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
        for (int i = 0; i < MAX_HEADER_LINES; i++) {
            String rawLine = reader.readLine();
            if (rawLine == null) {
                return null;
            }
            if (i == 0 && !rawLine.isEmpty() && rawLine.charAt(0) == '\uFEFF') {
                rawLine = rawLine.substring(1);
            }
            final String line = rawLine.trim();
            if (line.startsWith("chars ") || line.startsWith("char ")) {
                return null;
            }
            if (!line.startsWith("page ")) {
                continue;
            }
            if (!isFirstPageLine(line)) {
                continue;
            }
            final String fileName = extractFileAttribute(line);
            if (fileName == null || fileName.isBlank()) {
                return null;
            }
            return joinFontDirAndFile(fontPath, fileName);
        }
        return null;
    }

    private static boolean isFirstPageLine(final String line) {
        final int idIdx = findAttributeValueStart(line, "id=");
        if (idIdx < 0) {
            return true;
        }
        int end = idIdx;
        while (end < line.length() && !Character.isWhitespace(line.charAt(end))) {
            end++;
        }
        return end > idIdx && "0".equals(line.substring(idIdx, end));
    }

    private static @Nullable String extractFileAttribute(final String line) {
        final int pos = findAttributeValueStart(line, "file=");
        if (pos < 0 || pos >= line.length()) {
            return null;
        }
        if (line.charAt(pos) == '"') {
            final int close = line.indexOf('"', pos + 1);
            if (close <= pos + 1) {
                return null;
            }
            return line.substring(pos + 1, close).trim();
        }
        int end = pos;
        while (end < line.length() && !Character.isWhitespace(line.charAt(end))) {
            end++;
        }
        return end > pos ? line.substring(pos, end).trim() : null;
    }

    private static int findAttributeValueStart(final String line, final String keyEquals) {
        int searchFrom = 0;
        while (searchFrom < line.length()) {
            final int idx = line.indexOf(keyEquals, searchFrom);
            if (idx < 0) {
                return -1;
            }
            if (idx > 0 && Character.isWhitespace(line.charAt(idx - 1))) {
                return idx + keyEquals.length();
            }
            searchFrom = idx + keyEquals.length();
        }
        return -1;
    }

    private static String joinFontDirAndFile(final String fontPath, final String fileName) {
        final String normalizedFont = fontPath.replace('\\', '/');
        final int slash = normalizedFont.lastIndexOf('/');
        if (slash < 0) {
            return fileName;
        }
        return normalizedFont.substring(0, slash) + "/" + fileName;
    }

    private static boolean isOverriddenFont(final String fontPath) {
        final FontResourceOverride override = ServiceRegistry.getOrNull(FontResourceOverride.class);
        return override != null
                && override.isEnabled()
                && override.isOverriddenPath(override.normalize(fontPath));
    }

}

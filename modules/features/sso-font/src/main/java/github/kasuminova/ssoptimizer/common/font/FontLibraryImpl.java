package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.runtime.FontChoice;
import github.kasuminova.ssoptimizer.common.runtime.FontLibrary;
import org.apache.log4j.Logger;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class FontLibraryImpl implements FontLibrary {
    private static final Logger LOGGER = Logger.getLogger(FontLibraryImpl.class);
    private static final int MAX_SCAN_DEPTH = 6;
    private static final String PREFIX_FONTS = "fonts:";
    private static final String PREFIX_SYSTEM = "system:";

    private static final FontLibraryImpl SHARED = new FontLibraryImpl();

    private final Object cacheLock = new Object();
    private volatile List<FontChoice> cachedChoices;
    private volatile Map<String, FontChoice> cachedById;

    public static FontLibraryImpl shared() {
        return SHARED;
    }

    @Override
    public List<FontChoice> listAvailableFonts(final boolean forceRefresh) {
        final List<FontChoice> current = cachedChoices;
        if (!forceRefresh && current != null) {
            return current;
        }
        synchronized (cacheLock) {
            if (!forceRefresh && cachedChoices != null) {
                return cachedChoices;
            }
            final List<FontChoice> scanned = scanAllFonts();
            final Map<String, FontChoice> byId = new HashMap<>(scanned.size() * 2);
            for (final FontChoice choice : scanned) {
                byId.put(choice.id(), choice);
            }
            cachedChoices = scanned;
            cachedById = Map.copyOf(byId);
            return scanned;
        }
    }

    @Override
    public String resolveDisplayLabel(final String fontId, final String defaultLabel) {
        if (isDefaultFontId(fontId)) {
            return defaultLabel;
        }
        final Map<String, FontChoice> byId = cachedById;
        if (byId != null) {
            final FontChoice hit = byId.get(fontId.trim());
            if (hit != null) {
                return hit.displayName();
            }
        }
        final ParsedFontId parsed = parseFontId(fontId);
        if (parsed == null) {
            LOGGER.warn("[SSOptimizer] 字体标识格式无效，界面显示将回退默认文案: " + fontId);
            return defaultLabel;
        }
        final FontFaceRef resolved = resolveFaceRef(fontId, OriginalGameFontOverrides.currentFontDir(), false);
        if (resolved != null && NativeFontRasterizer.isAvailable()) {
            final List<NativeFontFaceInfo> faces = NativeFontRasterizer.inspectFontFaces(resolved.path());
            for (final NativeFontFaceInfo face : faces) {
                if (face.faceIndex() == resolved.faceIndex()) {
                    return formatDisplayName(face, resolved.path());
                }
            }
        }
        final Path p = Path.of(parsed.rawPath());
        final Path fileName = p.getFileName();
        final String base = fileName != null ? stripFontExtension(fileName.toString()) : parsed.rawPath();
        return parsed.faceIndex() > 0 ? base + " #" + parsed.faceIndex() : base;
    }

    @Override
    public List<Path> fontDirectories() {
        return collectFontDirectories(OriginalGameFontOverrides.currentFontDir());
    }

    static boolean isDefaultFontId(final String fontId) {
        return fontId == null
                || fontId.isBlank()
                || FontChoice.DEFAULT_ID.equalsIgnoreCase(fontId.trim());
    }

    static FontFaceRef resolveFaceRef(final String fontId,
                                      final Path primaryFontDir,
                                      final boolean cjkRole) {
        final ParsedFontId parsed = parseFontId(fontId);
        if (parsed == null) {
            return null;
        }
        if (parsed.source() == FontChoice.Source.FONT_DIR) {
            for (final Path dir : collectFontDirectories(primaryFontDir)) {
                final Path candidate = dir.resolve(parsed.rawPath()).normalize();
                if (Files.isRegularFile(candidate)) {
                    return new FontFaceRef(candidate, parsed.faceIndex(), cjkRole);
                }
            }
            LOGGER.warn("[SSOptimizer] 未在 fonts 目录中找到配置的字体: " + fontId);
            return null;
        }
        if (parsed.source() == FontChoice.Source.SYSTEM) {
            final Path candidate = Path.of(parsed.rawPath()).toAbsolutePath().normalize();
            if (Files.isRegularFile(candidate)) {
                return new FontFaceRef(candidate, parsed.faceIndex(), cjkRole);
            }
            LOGGER.warn("[SSOptimizer] 未找到配置的系统字体文件: " + fontId);
            return null;
        }
        // 兼容直接填写的裸文件名或绝对路径
        for (final Path dir : collectFontDirectories(primaryFontDir)) {
            final Path candidate = dir.resolve(parsed.rawPath()).normalize();
            if (Files.isRegularFile(candidate)) {
                return new FontFaceRef(candidate, parsed.faceIndex(), cjkRole);
            }
        }
        final Path direct = Path.of(parsed.rawPath()).toAbsolutePath().normalize();
        if (Files.isRegularFile(direct)) {
            return new FontFaceRef(direct, parsed.faceIndex(), cjkRole);
        }
        LOGGER.warn("[SSOptimizer] 无法解析配置的字体路径: " + fontId);
        return null;
    }

    static ParsedFontId parseFontId(final String fontId) {
        if (isDefaultFontId(fontId)) {
            return null;
        }
        final String trimmed = fontId.trim();
        final FontChoice.Source source;
        final String remainder;
        if (trimmed.startsWith(PREFIX_FONTS)) {
            source = FontChoice.Source.FONT_DIR;
            remainder = trimmed.substring(PREFIX_FONTS.length()).trim();
        } else if (trimmed.startsWith(PREFIX_SYSTEM)) {
            source = FontChoice.Source.SYSTEM;
            remainder = trimmed.substring(PREFIX_SYSTEM.length()).trim();
        } else {
            source = FontChoice.Source.DEFAULT;
            remainder = trimmed;
        }
        if (remainder.isEmpty()) {
            return null;
        }
        int faceIndex = 0;
        String rawPath = remainder;
        final int hash = remainder.lastIndexOf('#');
        if (hash > 0 && hash < remainder.length() - 1) {
            final String suffix = remainder.substring(hash + 1);
            try {
                final int parsedIndex = Integer.parseInt(suffix);
                if (parsedIndex >= 0) {
                    faceIndex = parsedIndex;
                    rawPath = remainder.substring(0, hash);
                }
            } catch (NumberFormatException ignored) {
                // 文件名自身包含 '#' 且后缀非数字，保留原路径。
            }
        }
        if (rawPath.isBlank()) {
            return null;
        }
        return new ParsedFontId(source, rawPath, faceIndex);
    }

    static String encodeFontId(final FontChoice.Source source,
                               final Path rootDir,
                               final Path fontFile,
                               final int faceIndex) {
        final Path normalized = fontFile.toAbsolutePath().normalize();
        final String body;
        if (source == FontChoice.Source.FONT_DIR && rootDir != null) {
            final Path normalizedRoot = rootDir.toAbsolutePath().normalize();
            final String relative = normalized.startsWith(normalizedRoot)
                    ? normalizedRoot.relativize(normalized).toString().replace('\\', '/')
                    : normalized.getFileName().toString();
            body = PREFIX_FONTS + relative;
        } else {
            body = PREFIX_SYSTEM + normalized.toString().replace('\\', '/');
        }
        return (faceIndex > 0 || body.indexOf('#') >= 0) ? body + "#" + faceIndex : body;
    }

    static boolean isSupportedFontFile(final Path path) {
        if (path == null) {
            return false;
        }
        final Path name = path.getFileName();
        if (name == null) {
            return false;
        }
        final String lower = name.toString().toLowerCase(Locale.ROOT);
        return lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc");
    }

    static List<Path> collectFontDirectories(final Path primaryFontDir) {
        final Set<Path> dirs = new LinkedHashSet<>();
        if (primaryFontDir != null) {
            dirs.add(primaryFontDir.toAbsolutePath().normalize());
        }
        final Path cwd = Path.of("").toAbsolutePath().normalize();
        final Path rootFonts = cwd.resolve("fonts").normalize();
        if (Files.isDirectory(rootFonts)) {
            dirs.add(rootFonts);
        }
        final Path graphicsFonts = cwd.resolve("graphics").resolve("fonts").normalize();
        if (Files.isDirectory(graphicsFonts)) {
            dirs.add(graphicsFonts);
        }
        return List.copyOf(dirs);
    }

    static List<Path> collectSystemFontDirectories() {
        final Set<Path> dirs = new LinkedHashSet<>();
        final String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            final String winDir = System.getenv("WINDIR");
            dirs.add(Path.of(winDir != null && !winDir.isBlank() ? winDir : "C:\\Windows", "Fonts"));
            final String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isBlank()) {
                dirs.add(Path.of(localAppData, "Microsoft", "Windows", "Fonts"));
            }
        } else if (os.contains("mac")) {
            dirs.add(Path.of("/System/Library/Fonts"));
            dirs.add(Path.of("/Library/Fonts"));
            final String home = System.getProperty("user.home", "");
            if (!home.isBlank()) {
                dirs.add(Path.of(home, "Library", "Fonts"));
            }
        } else {
            dirs.add(Path.of("/usr/share/fonts"));
            dirs.add(Path.of("/usr/local/share/fonts"));
            final String home = System.getProperty("user.home", "");
            if (!home.isBlank()) {
                dirs.add(Path.of(home, ".local", "share", "fonts"));
                dirs.add(Path.of(home, ".fonts"));
            }
        }
        final List<Path> existing = new ArrayList<>();
        for (final Path dir : dirs) {
            final Path normalized = dir.toAbsolutePath().normalize();
            if (Files.isDirectory(normalized)) {
                existing.add(normalized);
            }
        }
        return List.copyOf(existing);
    }

    private List<FontChoice> scanAllFonts() {
        final List<FontChoice> choices = new ArrayList<>();
        final Set<Path> seenRealFiles = new HashSet<>();
        final Set<String> seenIds = new HashSet<>();

        for (final Path dir : fontDirectories()) {
            scanDirectory(dir, FontChoice.Source.FONT_DIR, seenRealFiles, seenIds, choices);
        }
        for (final Path dir : collectSystemFontDirectories()) {
            scanDirectory(dir, FontChoice.Source.SYSTEM, seenRealFiles, seenIds, choices);
        }

        choices.sort(Comparator
                .comparingInt((FontChoice c) -> c.source() == FontChoice.Source.FONT_DIR ? 0 : 1)
                .thenComparing(c -> c.displayName().toLowerCase(Locale.ROOT))
                .thenComparing(c -> c.fileName().toLowerCase(Locale.ROOT))
                .thenComparingInt(FontChoice::faceIndex));
        return List.copyOf(choices);
    }

    private void scanDirectory(final Path rootDir,
                               final FontChoice.Source source,
                               final Set<Path> seenRealFiles,
                               final Set<String> seenIds,
                               final List<FontChoice> out) {
        if (!Files.isDirectory(rootDir)) {
            return;
        }
        final Set<Path> visitedRealDirs = new HashSet<>();
        try {
            Files.walkFileTree(rootDir, EnumSet.of(FileVisitOption.FOLLOW_LINKS), MAX_SCAN_DEPTH,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(final Path dir, final BasicFileAttributes attrs) {
                            try {
                                final Path real = dir.toRealPath();
                                if (!visitedRealDirs.add(real)) {
                                    return FileVisitResult.SKIP_SUBTREE;
                                }
                            } catch (IOException e) {
                                LOGGER.debug("[SSOptimizer] 跳过无法解析的字体子目录: " + dir + " (" + e.getMessage() + ")");
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(final Path file, final BasicFileAttributes attrs) {
                            if (!attrs.isRegularFile() || !isSupportedFontFile(file)) {
                                return FileVisitResult.CONTINUE;
                            }
                            final Path canonical;
                            try {
                                canonical = file.toRealPath();
                            } catch (IOException e) {
                                LOGGER.debug("[SSOptimizer] 跳过无法读取的字体文件: " + file + " (" + e.getMessage() + ")");
                                return FileVisitResult.CONTINUE;
                            }
                            if (!seenRealFiles.add(canonical)) {
                                return FileVisitResult.CONTINUE;
                            }
                            inspectAndCollect(rootDir, file.toAbsolutePath().normalize(), source, seenIds, out);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(final Path file, final IOException exc) {
                            LOGGER.debug("[SSOptimizer] 字体目录遍历跳过受限路径: " + file + " (" + exc.getMessage() + ")");
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException e) {
            LOGGER.warn("[SSOptimizer] 扫描字体目录失败: " + rootDir, e);
        }
    }

    private static void inspectAndCollect(final Path rootDir,
                                          final Path fontFile,
                                          final FontChoice.Source source,
                                          final Set<String> seenIds,
                                          final List<FontChoice> out) {
        final String fileName = fontFile.getFileName() != null ? fontFile.getFileName().toString() : fontFile.toString();
        final List<NativeFontFaceInfo> faces = NativeFontRasterizer.isAvailable()
                ? NativeFontRasterizer.inspectFontFaces(fontFile)
                : List.of();
        if (faces.isEmpty()) {
            final String id = encodeFontId(source, rootDir, fontFile, 0);
            if (seenIds.add(id)) {
                final String base = stripFontExtension(fileName);
                out.add(new FontChoice(id, base, base, "", fileName, source, false, fontFile, 0));
            }
            return;
        }
        for (final NativeFontFaceInfo face : faces) {
            final String id = encodeFontId(source, rootDir, fontFile, face.faceIndex());
            if (!seenIds.add(id)) {
                continue;
            }
            final String display = formatDisplayName(face, fontFile);
            out.add(new FontChoice(
                    id,
                    display,
                    face.familyName(),
                    face.styleName(),
                    fileName,
                    source,
                    face.supportsCjk(),
                    fontFile,
                    face.faceIndex()
            ));
        }
    }

    private static String formatDisplayName(final NativeFontFaceInfo face, final Path fontFile) {
        final String family = !face.preferredFamilyName().isEmpty()
                ? face.preferredFamilyName()
                : stripFontExtension(fontFile.getFileName() != null ? fontFile.getFileName().toString() : fontFile.toString());
        final String style = face.styleName();
        if (style.isEmpty() || "Regular".equalsIgnoreCase(style)) {
            return family;
        }
        if (family.toLowerCase(Locale.ROOT).endsWith(style.toLowerCase(Locale.ROOT))) {
            return family;
        }
        return family + " " + style;
    }

    private static String stripFontExtension(final String fileName) {
        final int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    record ParsedFontId(FontChoice.Source source, String rawPath, int faceIndex) {
    }
}

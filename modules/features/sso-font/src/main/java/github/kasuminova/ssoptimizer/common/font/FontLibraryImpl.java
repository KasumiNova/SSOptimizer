package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.runtime.FontChoice;
import github.kasuminova.ssoptimizer.common.runtime.FontLibrary;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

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
import java.util.concurrent.ConcurrentHashMap;

public final class FontLibraryImpl implements FontLibrary {

    private static final Logger LOGGER         = Logger.getLogger(FontLibraryImpl.class);
    private static final int    MAX_SCAN_DEPTH = 6;
    private static final String PREFIX_FONTS   = "fonts:";
    private static final String PREFIX_SYSTEM  = "system:";
    private static final String INSTANCE_TOKEN = "@inst=";
    private static final String WEIGHT_TOKEN   = "@wght=";

    private static final FontLibraryImpl SHARED = new FontLibraryImpl();

    private final Object cacheLock = new Object();

    private volatile @Nullable List<FontChoice>        cachedChoices;
    private volatile @Nullable Map<String, FontChoice> cachedById;

    private final ConcurrentHashMap<Path, List<NativeFontFaceInfo>> inspectedFaceCache = new ConcurrentHashMap<>();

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
            final List<FontChoice> recheck = cachedChoices;
            if (!forceRefresh && recheck != null) {
                return recheck;
            }
            if (forceRefresh) {
                inspectedFaceCache.clear();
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
    public String resolveDisplayLabel(final @Nullable String fontId, final String defaultLabel) {
        if (fontId == null || isDefaultFontId(fontId)) {
            return defaultLabel;
        }
        final FontChoice choice = resolveChoice(fontId);
        if (choice != null) {
            return choice.displayName();
        }
        final ParsedFontId parsed = parseFontId(fontId);
        if (parsed == null) {
            LOGGER.warn("[SSOptimizer] 字体标识格式无效，界面显示将回退默认文案: " + fontId);
            return defaultLabel;
        }
        final Path p = Path.of(parsed.rawPath());
        final Path fileName = p.getFileName();
        final String base = fileName != null ? stripFontExtension(fileName.toString()) : parsed.rawPath();
        final StringBuilder sb = new StringBuilder(base);
        if (parsed.faceIndex() > 0) {
            sb.append(" #").append(parsed.faceIndex());
        }
        if (parsed.weightOverride() > 0) {
            sb.append(" [").append(parsed.weightOverride()).append(']');
        } else if (parsed.namedInstanceIndex() > 0) {
            sb.append(" @").append(parsed.namedInstanceIndex());
        }
        return sb.toString();
    }

    @Override
    public @Nullable FontChoice resolveChoice(final @Nullable String fontId) {
        if (fontId == null || isDefaultFontId(fontId)) {
            return null;
        }
        final String trimmed = fontId.trim();
        final Map<String, FontChoice> byId = cachedById;
        if (byId != null) {
            final FontChoice hit = byId.get(trimmed);
            if (hit != null) {
                return hit;
            }
        }
        final ParsedFontId parsed = parseFontId(trimmed);
        if (parsed == null) {
            return null;
        }
        final Path path = resolveExistingPath(parsed, OriginalGameFontOverrides.currentFontDir());
        if (path == null) {
            return null;
        }
        final List<NativeFontFaceInfo> faces = inspectFacesCached(path);
        if (faces.isEmpty()) {
            return null;
        }
        final String fileName = path.getFileName() != null ? path.getFileName().toString() : path.toString();
        final List<String> displayNames = formatFileDisplayNames(faces, stripFontExtension(fileName));
        for (int i = 0; i < faces.size(); i++) {
            final NativeFontFaceInfo face = faces.get(i);
            if (face.faceIndex() == parsed.faceIndex() && face.namedInstanceIndex() == parsed.namedInstanceIndex()) {
                final String display = parsed.weightOverride() > 0
                        ? displayNames.get(i) + " (wght=" + parsed.weightOverride() + ")"
                        : displayNames.get(i);
                return new FontChoice(
                        trimmed,
                        display,
                        face.familyName(),
                        face.preferredStyleName(),
                        face.postScriptName(),
                        fileName,
                        parsed.source(),
                        face.supportsCjk(),
                        path,
                        face.faceIndex(),
                        face.namedInstanceIndex(),
                        parsed.weightOverride() > 0 ? parsed.weightOverride() : face.weightClass(),
                        face.variableFont(),
                        face.minWeight(),
                        face.maxWeight()
                );
            }
        }
        return null;
    }

    @Override
    public List<Path> fontDirectories() {
        return collectFontDirectories(OriginalGameFontOverrides.currentFontDir());
    }

    @Override
    public void applyPreviewConfig(final SsoConfigData draftConfig) {
        FontGlyphSources.applyPreviewConfig(draftConfig);
    }

    @Override
    public void clearPreviewConfig() {
        FontGlyphSources.clearPreviewConfig();
    }

    static boolean isDefaultFontId(final @Nullable String fontId) {
        return fontId == null
                || fontId.isBlank()
                || FontChoice.DEFAULT_ID.equalsIgnoreCase(fontId.trim());
    }

    static @Nullable FontFaceRef resolveFaceRef(final @Nullable String fontId,
                                                final Path primaryFontDir,
                                                final boolean defaultCjkRole) {
        final ParsedFontId parsed = parseFontId(fontId);
        if (parsed == null) {
            return null;
        }
        final Path candidate = resolveExistingPath(parsed, primaryFontDir);
        if (candidate == null) {
            LOGGER.warn("[SSOptimizer] 无法解析配置的字体路径: " + fontId);
            return null;
        }
        int weightClass = 400;
        boolean variableFont = false;
        boolean cjkCapable = defaultCjkRole;
        final List<NativeFontFaceInfo> faces = SHARED.inspectFacesCached(candidate);
        for (final NativeFontFaceInfo face : faces) {
            if (face.faceIndex() == parsed.faceIndex() && face.namedInstanceIndex() == parsed.namedInstanceIndex()) {
                weightClass = face.weightClass();
                variableFont = face.variableFont();
                cjkCapable = face.supportsCjk();
                break;
            }
        }
        return new FontFaceRef(
                candidate,
                parsed.faceIndex(),
                parsed.namedInstanceIndex(),
                parsed.weightOverride(),
                weightClass,
                variableFont,
                cjkCapable
        );
    }

    static FontFaceRef resolveBuiltInFaceRef(final Path fontFile, final boolean cjkRole) {
        int weightClass = 400;
        boolean variableFont = false;
        final List<NativeFontFaceInfo> faces = SHARED.inspectFacesCached(fontFile);
        NativeFontFaceInfo chosen = null;
        for (final NativeFontFaceInfo face : faces) {
            if (face.faceIndex() == 0 && face.namedInstanceIndex() == 0) {
                chosen = face;
                break;
            }
        }
        if (chosen == null && !faces.isEmpty()) {
            chosen = faces.getFirst();
        }
        if (chosen != null) {
            weightClass = chosen.weightClass();
            variableFont = chosen.variableFont();
        }
        return new FontFaceRef(fontFile, 0, 0, 0, weightClass, variableFont, cjkRole);
    }

    private static @Nullable Path resolveExistingPath(final ParsedFontId parsed, final Path primaryFontDir) {
        if (parsed.source() == FontChoice.Source.FONT_DIR) {
            for (final Path dir : collectFontDirectories(primaryFontDir)) {
                final Path candidate = dir.resolve(parsed.rawPath()).normalize();
                if (Files.isRegularFile(candidate)) {
                    return candidate;
                }
            }
            return null;
        }
        if (parsed.source() == FontChoice.Source.SYSTEM) {
            final Path candidate = Path.of(parsed.rawPath()).toAbsolutePath().normalize();
            return Files.isRegularFile(candidate) ? candidate : null;
        }
        for (final Path dir : collectFontDirectories(primaryFontDir)) {
            final Path candidate = dir.resolve(parsed.rawPath()).normalize();
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        final Path direct = Path.of(parsed.rawPath()).toAbsolutePath().normalize();
        return Files.isRegularFile(direct) ? direct : null;
    }

    static @Nullable ParsedFontId parseFontId(final @Nullable String fontId) {
        if (fontId == null || isDefaultFontId(fontId)) {
            return null;
        }
        final String trimmed = fontId.trim();
        final FontChoice.Source source;
        String remainder;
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

        int namedInstanceIndex = 0;
        int weightOverride = 0;
        while (true) {
            final int wghtPos = remainder.lastIndexOf(WEIGHT_TOKEN);
            final int instPos = remainder.lastIndexOf(INSTANCE_TOKEN);
            final int tokenPos = Math.max(wghtPos, instPos);
            if (tokenPos <= 0) {
                break;
            }
            final boolean isWeight = tokenPos == wghtPos;
            final String valuePart = remainder.substring(tokenPos + (isWeight ? WEIGHT_TOKEN.length() : INSTANCE_TOKEN.length()));
            final Integer parsedVal = parseNonNegativeInt(valuePart);
            if (parsedVal == null) {
                break;
            }
            if (isWeight) {
                if (parsedVal >= 100 && parsedVal <= 1000) {
                    weightOverride = parsedVal;
                }
            } else {
                namedInstanceIndex = parsedVal;
            }
            remainder = remainder.substring(0, tokenPos);
        }

        int faceIndex = 0;
        String rawPath = remainder;
        final int hash = remainder.lastIndexOf('#');
        if (hash > 0 && hash < remainder.length() - 1) {
            final Integer parsedIndex = parseNonNegativeInt(remainder.substring(hash + 1));
            if (parsedIndex != null) {
                faceIndex = parsedIndex;
                rawPath = remainder.substring(0, hash);
            }
        }
        if (rawPath.isBlank()) {
            return null;
        }
        return new ParsedFontId(source, rawPath, faceIndex, namedInstanceIndex, weightOverride);
    }

    static String encodeFontId(final FontChoice.Source source,
                               final @Nullable Path rootDir,
                               final Path fontFile,
                               final int faceIndex) {
        return encodeFontId(source, rootDir, fontFile, faceIndex, 0, 0);
    }

    static String encodeFontId(final FontChoice.Source source,
                               final @Nullable Path rootDir,
                               final Path fontFile,
                               final int faceIndex,
                               final int namedInstanceIndex,
                               final int weightOverride) {
        final Path normalized = fontFile.toAbsolutePath().normalize();
        final String body;
        if (source == FontChoice.Source.FONT_DIR && rootDir != null) {
            final Path normalizedRoot = rootDir.toAbsolutePath().normalize();
            final Path fileName = normalized.getFileName();
            final String relative = normalized.startsWith(normalizedRoot)
                    ? normalizedRoot.relativize(normalized).toString().replace('\\', '/')
                    : (fileName != null ? fileName.toString() : normalized.toString().replace('\\', '/'));
            body = PREFIX_FONTS + relative;
        } else {
            body = PREFIX_SYSTEM + normalized.toString().replace('\\', '/');
        }
        final StringBuilder sb = new StringBuilder(body);
        if (faceIndex > 0 || body.indexOf('#') >= 0) {
            sb.append('#').append(Math.max(0, faceIndex));
        }
        if (namedInstanceIndex > 0) {
            sb.append(INSTANCE_TOKEN).append(namedInstanceIndex);
        }
        if (weightOverride >= 100 && weightOverride <= 1000) {
            sb.append(WEIGHT_TOKEN).append(weightOverride);
        }
        return sb.toString();
    }

    static List<String> formatFileDisplayNames(final List<NativeFontFaceInfo> faces, final String fallbackBaseName) {
        final int count = faces.size();
        final List<String> baseNames = new ArrayList<>(count);
        final Map<String, Integer> duplicateCounts = new HashMap<>(count * 2);
        for (final NativeFontFaceInfo face : faces) {
            final String base = formatSingleBaseName(face, fallbackBaseName);
            baseNames.add(base);
            duplicateCounts.merge(base.toLowerCase(Locale.ROOT), 1, Integer::sum);
        }

        final List<String> resolved = new ArrayList<>(count);
        final Map<String, Integer> afterFamilyDisambig = new HashMap<>(count * 2);
        final List<String> stage1 = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            final NativeFontFaceInfo face = faces.get(i);
            String label = baseNames.get(i);
            if (duplicateCounts.getOrDefault(label.toLowerCase(Locale.ROOT), 0) > 1) {
                final String qualifier = disambiguationQualifier(face);
                if (!qualifier.isEmpty() && !label.toLowerCase(Locale.ROOT).contains(qualifier.toLowerCase(Locale.ROOT))) {
                    label = label + " (" + qualifier + ")";
                }
            }
            stage1.add(label);
            afterFamilyDisambig.merge(label.toLowerCase(Locale.ROOT), 1, Integer::sum);
        }

        for (int i = 0; i < count; i++) {
            final NativeFontFaceInfo face = faces.get(i);
            String label = stage1.get(i);
            if (afterFamilyDisambig.getOrDefault(label.toLowerCase(Locale.ROOT), 0) > 1) {
                if (face.namedInstanceIndex() > 0) {
                    label = label + " #" + face.faceIndex() + "." + face.namedInstanceIndex();
                } else {
                    label = label + " #" + face.faceIndex();
                }
            }
            if (face.variableFont() && face.namedInstanceIndex() == 0 && face.minWeight() > 0 && face.maxWeight() > face.minWeight()) {
                label = label + " [可变 " + face.minWeight() + "-" + face.maxWeight() + "]";
            } else if (face.weightClass() != 400 || count > 1) {
                label = label + " [" + face.weightClass() + "]";
            }
            resolved.add(label);
        }
        return List.copyOf(resolved);
    }

    private static String formatSingleBaseName(final NativeFontFaceInfo face, final String fallbackBaseName) {
        final String family = !face.preferredFamilyName().isEmpty() ? face.preferredFamilyName() : fallbackBaseName;
        final String style = face.preferredStyleName();
        if (style.isEmpty() || "Regular".equalsIgnoreCase(style) || "常规".equals(style)) {
            return family;
        }
        if (family.toLowerCase(Locale.ROOT).endsWith(style.toLowerCase(Locale.ROOT))) {
            return family;
        }
        return family + " " + style;
    }

    private static String disambiguationQualifier(final NativeFontFaceInfo face) {
        if (!face.familyName().isEmpty()
                && !face.familyName().equalsIgnoreCase(face.preferredFamilyName())) {
            return face.familyName();
        }
        if (!face.styleName().isEmpty()
                && !face.styleName().equalsIgnoreCase(face.preferredStyleName())) {
            return face.styleName();
        }
        if (!face.postScriptName().isEmpty()) {
            return face.postScriptName();
        }
        return "";
    }

    static boolean isSupportedFontFile(final @Nullable Path path) {
        if (path == null) {
            return false;
        }
        final Path name = path.getFileName();
        if (name == null) {
            return false;
        }
        final String lower = name.toString().toLowerCase(Locale.ROOT);
        return lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc") || lower.endsWith(".otc");
    }

    static List<Path> collectFontDirectories(final @Nullable Path primaryFontDir) {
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

    private List<NativeFontFaceInfo> inspectFacesCached(final Path fontFile) {
        if (!NativeFontRasterizer.isAvailable()) {
            return List.of();
        }
        final Path normalized = fontFile.toAbsolutePath().normalize();
        return inspectedFaceCache.computeIfAbsent(normalized, NativeFontRasterizer::inspectFontFaces);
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
                .thenComparingInt(FontChoice::faceIndex)
                .thenComparingInt(FontChoice::namedInstanceIndex));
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

    private void inspectAndCollect(final Path rootDir,
                                   final Path fontFile,
                                   final FontChoice.Source source,
                                   final Set<String> seenIds,
                                   final List<FontChoice> out) {
        final String fileName = fontFile.getFileName() != null ? fontFile.getFileName().toString() : fontFile.toString();
        final List<NativeFontFaceInfo> faces = inspectFacesCached(fontFile);
        if (faces.isEmpty()) {
            final String id = encodeFontId(source, rootDir, fontFile, 0, 0, 0);
            if (seenIds.add(id)) {
                final String base = stripFontExtension(fileName);
                out.add(new FontChoice(id, base, base, "", "", fileName, source, false, fontFile, 0, 0, 400, false, 0, 0));
            }
            return;
        }
        final List<String> displayNames = formatFileDisplayNames(faces, stripFontExtension(fileName));
        for (int i = 0; i < faces.size(); i++) {
            final NativeFontFaceInfo face = faces.get(i);
            final String id = encodeFontId(source, rootDir, fontFile, face.faceIndex(), face.namedInstanceIndex(), 0);
            if (!seenIds.add(id)) {
                continue;
            }
            out.add(new FontChoice(
                    id,
                    displayNames.get(i),
                    face.familyName(),
                    face.preferredStyleName(),
                    face.postScriptName(),
                    fileName,
                    source,
                    face.supportsCjk(),
                    fontFile,
                    face.faceIndex(),
                    face.namedInstanceIndex(),
                    face.weightClass(),
                    face.variableFont(),
                    face.minWeight(),
                    face.maxWeight()
            ));
        }
    }

    private static @Nullable Integer parseNonNegativeInt(final @Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        try {
            final int parsed = Integer.parseInt(raw);
            return parsed >= 0 ? parsed : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String stripFontExtension(final String fileName) {
        final int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    record ParsedFontId(
            FontChoice.Source source,
            String rawPath,
            int faceIndex,
            int namedInstanceIndex,
            int weightOverride
    ) {
    }

}

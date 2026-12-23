package github.kasuminova.ssoglib.pipeline;

import org.apache.log4j.Logger;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class ModResourceResolver {
    private static final Logger LOGGER = Logger.getLogger(ModResourceResolver.class);
    public record ResolvedResource(
            Path file,
            String sourcePathKey,
            long sizeBytes,
            long lastModifiedMillis
    ) {
    }

    private final List<Path> rootsLowToHigh;
    private final Map<String, Path> graphicsExactIndex;
    private final Map<String, Path> graphicsLowerIndex;

    private ModResourceResolver(List<Path> rootsLowToHigh,
                                Map<String, Path> graphicsExactIndex,
                                Map<String, Path> graphicsLowerIndex) {
        this.rootsLowToHigh = rootsLowToHigh;
        this.graphicsExactIndex = graphicsExactIndex;
        this.graphicsLowerIndex = graphicsLowerIndex;
    }

    /**
     * 按覆盖优先级从低到高扫描全部资源根目录的 {@code graphics/} 子树。
     * 后传入的根目录会覆盖先传入的根目录中同名相对路径。
     */
    public static ModResourceResolver index(List<Path> rootsLowToHigh) {
        List<Path> validRoots = new ArrayList<>();
        for (Path root : rootsLowToHigh) {
            if (root == null) {
                continue;
            }
            Path normalized = root.toAbsolutePath().normalize();
            if (Files.isDirectory(normalized) && !validRoots.contains(normalized)) {
                validRoots.add(normalized);
            }
        }

        Map<String, Path> exactIndex = new HashMap<>(16384);
        Map<String, Path> lowerIndex = new HashMap<>(16384);

        for (Path root : validRoots) {
            Path graphicsDir = root.resolve("graphics");
            if (!Files.isDirectory(graphicsDir)) {
                continue;
            }
            try {
                Files.walkFileTree(graphicsDir, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (attrs.isRegularFile()) {
                            String rel = normalizeRelativePath(root.relativize(file).toString());
                            if (rel != null) {
                                exactIndex.put(rel, file);
                                lowerIndex.put(rel.toLowerCase(Locale.ROOT), file);
                            }
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) {
                        LOGGER.warn("[SSO-GraphicsLib] 访问模组贴图文件失败，已跳过: " + file + " (" + exc.getMessage() + ")");
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException e) {
                LOGGER.warn("[SSO-GraphicsLib] 扫描模组贴图目录失败，已跳过: " + graphicsDir + " (" + e.getMessage() + ")");
            }
        }
        return new ModResourceResolver(validRoots, exactIndex, lowerIndex);
    }

    public ResolvedResource resolve(String relativePath) {
        String normalized = normalizeRelativePath(relativePath);
        if (normalized == null) {
            return null;
        }
        Path found = graphicsExactIndex.get(normalized);
        if (found == null && normalized.startsWith("graphics/")) {
            found = graphicsLowerIndex.get(normalized.toLowerCase(Locale.ROOT));
        }
        if (found == null) {
            for (int i = rootsLowToHigh.size() - 1; i >= 0; i--) {
                Path root = rootsLowToHigh.get(i);
                Path candidate = root.resolve(normalized).normalize();
                if (!candidate.startsWith(root)) {
                    continue;
                }
                if (Files.isRegularFile(candidate)) {
                    found = candidate;
                    break;
                }
            }
        }
        if (found == null) {
            return null;
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(found, BasicFileAttributes.class);
            if (!attrs.isRegularFile()) {
                return null;
            }
            return new ResolvedResource(
                    found,
                    found.toAbsolutePath().normalize().toString().replace('\\', '/'),
                    attrs.size(),
                    attrs.lastModifiedTime().toMillis()
            );
        } catch (IOException e) {
            LOGGER.warn("[SSO-GraphicsLib] 读取源贴图文件属性失败: " + found + " (" + e.getMessage() + ")");
            return null;
        }
    }

    public int indexedFileCount() {
        return graphicsExactIndex.size();
    }

    public static String normalizeRelativePath(String path) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        String unified = path.replace('\\', '/');
        int start = 0;
        while (start < unified.length() && unified.charAt(start) == '/') {
            start++;
        }
        if (start > 0) {
            unified = unified.substring(start);
        }
        if (unified.isEmpty() || containsParentTraversalSegment(unified)) {
            return null;
        }
        return unified;
    }

    private static boolean containsParentTraversalSegment(String path) {
        int start = 0;
        int len = path.length();
        while (start <= len) {
            int slash = path.indexOf('/', start);
            int end = slash < 0 ? len : slash;
            if (end - start == 2 && path.charAt(start) == '.' && path.charAt(start + 1) == '.') {
                return true;
            }
            if (slash < 0) {
                break;
            }
            start = slash + 1;
        }
        return false;
    }
}

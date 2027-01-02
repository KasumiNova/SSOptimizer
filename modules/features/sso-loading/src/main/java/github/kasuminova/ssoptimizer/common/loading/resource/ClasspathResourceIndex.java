package github.kasuminova.ssoptimizer.common.loading.resource;

import net.minecraft.launchwrapper.LaunchClassLoader;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * 针对 {@link ResourceLoaderRouteFallback} 的 CLASSPATH 路由构建非 .class 资源索引，
 * 避免查找普通游戏数据与贴图文件时逐一轮询全部模组与依赖 JAR。
 */
final class ClasspathResourceIndex {

    private static final Logger LOGGER = Logger.getLogger(ClasspathResourceIndex.class);
    private static final Object LOCK   = new Object();

    private static volatile @Nullable Snapshot cached;

    private ClasspathResourceIndex() {
    }

    static @Nullable InputStream openResourceAsStream(final @Nullable ClassLoader classLoader, final @Nullable String path) {
        if (classLoader == null || path == null || path.isEmpty()) {
            return null;
        }
        if (path.endsWith(".class")) {
            return classLoader.getResourceAsStream(path);
        }
        final boolean hasBackslash = path.indexOf('\\') >= 0;
        final String normalized = stripLeadingSlashes(path);
        if (normalized.isEmpty()) {
            return classLoader.getResourceAsStream(path);
        }

        final Snapshot snapshot = resolveSnapshot(classLoader);
        if (snapshot != null && !snapshot.fallbackAll) {
            if (hasBackslash) {
                // ZIP/JAR 条目路径只使用正斜杠，含反斜杠的资源名不可能命中任何 JAR 条目；
                // 仅当类路径目录中存在匹配文件或顶层父加载器可用时放行，彻底跳过 100+ JAR 轮询与 %5C 编解码。
                final String slashPath = stripLeadingSlashes(path.replace('\\', '/'));
                if (!snapshot.existsInClasspathDirectory(slashPath)) {
                    final ClassLoader delegate = snapshot.unindexedParent;
                    return delegate == null ? null : delegate.getResourceAsStream(path);
                }
                return classLoader.getResourceAsStream(path);
            }
            if (!snapshot.mayExist(normalized)) {
                final ClassLoader delegate = snapshot.unindexedParent;
                return delegate == null ? null : delegate.getResourceAsStream(normalized);
            }
        }
        return classLoader.getResourceAsStream(path);
    }

    private static @Nullable Snapshot resolveSnapshot(final ClassLoader classLoader) {
        if (classLoader instanceof LaunchClassLoader launchLoader) {
            final List<URL> sources = launchLoader.getSources();
            final int currentSize = sources.size();
            final Snapshot current = cached;
            if (current != null && current.classLoader == classLoader && current.indexedSourceCount == currentSize) {
                return current;
            }
            synchronized (LOCK) {
                final List<URL> copy = new ArrayList<>(sources);
                final int lockedSize = copy.size();
                final Snapshot locked = cached;
                if (locked != null && locked.classLoader == classLoader && locked.indexedSourceCount == lockedSize) {
                    return locked;
                }
                final ClassLoader unindexedParent = collectParentUrlClassLoaderUrls(classLoader.getParent(), copy);
                final Snapshot rebuilt = buildSnapshot(classLoader, unindexedParent, copy, lockedSize);
                cached = rebuilt;
                return rebuilt;
            }
        }
        if (classLoader instanceof URLClassLoader urlLoader) {
            final Snapshot current = cached;
            if (current != null && current.classLoader == classLoader) {
                return current;
            }
            synchronized (LOCK) {
                final Snapshot locked = cached;
                if (locked != null && locked.classLoader == classLoader) {
                    return locked;
                }
                final List<URL> urls = new ArrayList<>(List.of(urlLoader.getURLs()));
                final ClassLoader unindexedParent = collectParentUrlClassLoaderUrls(classLoader.getParent(), urls);
                final Snapshot rebuilt = buildSnapshot(classLoader, unindexedParent, urls, urls.size());
                cached = rebuilt;
                return rebuilt;
            }
        }
        return null;
    }

    private static @Nullable ClassLoader collectParentUrlClassLoaderUrls(final @Nullable ClassLoader parent, final List<URL> target) {
        ClassLoader current = parent;
        while (current instanceof URLClassLoader urlParent) {
            final URL[] parentUrls = urlParent.getURLs();
            if (parentUrls != null) {
                for (final URL url : parentUrls) {
                    target.add(url);
                }
            }
            current = current.getParent();
        }
        return current;
    }

    static Snapshot buildSnapshot(final ClassLoader classLoader,
                                  final @Nullable ClassLoader unindexedParent,
                                  final List<URL> initialUrls,
                                  final int indexedSourceCount) {
        final Set<String> nonClassEntries = new HashSet<>(1024);
        final List<Path> classpathDirectories = new ArrayList<>();
        final Set<Path> visitedPaths = new HashSet<>();
        final ArrayDeque<URL> queue = new ArrayDeque<>(initialUrls);
        boolean fallbackAll = false;

        while (!queue.isEmpty()) {
            final URL url = queue.removeFirst();
            if (url == null) {
                continue;
            }
            if (!"file".equalsIgnoreCase(url.getProtocol())) {
                fallbackAll = true;
                break;
            }
            final Path path;
            try {
                path = Path.of(url.toURI()).toAbsolutePath().normalize();
            } catch (URISyntaxException | IllegalArgumentException e) {
                LOGGER.warn("[SSOptimizer] 无法解析类路径 URL，回退完整 CLASSPATH 查找: " + url, e);
                fallbackAll = true;
                break;
            }
            if (!visitedPaths.add(path)) {
                continue;
            }
            if (Files.isDirectory(path)) {
                classpathDirectories.add(path);
                continue;
            }
            if (!Files.isRegularFile(path)) {
                continue;
            }
            indexJarFile(path, url, nonClassEntries, queue);
        }

        LOGGER.debug("[SSOptimizer] ClasspathResourceIndex built: entries=" + nonClassEntries.size()
                + ", dirs=" + classpathDirectories.size()
                + ", fallbackAll=" + fallbackAll);

        return new Snapshot(
                classLoader,
                unindexedParent,
                indexedSourceCount,
                fallbackAll,
                Set.copyOf(nonClassEntries),
                List.copyOf(classpathDirectories)
        );
    }

    private static void indexJarFile(final Path jarPath,
                                     final URL jarUrl,
                                     final Set<String> nonClassEntries,
                                     final ArrayDeque<URL> queue) {
        try (JarFile jarFile = new JarFile(jarPath.toFile(), false, JarFile.OPEN_READ, Runtime.version())) {
            final Enumeration<JarEntry> entries = jarFile.entries();
            while (entries.hasMoreElements()) {
                final JarEntry entry = entries.nextElement();
                if (!entry.isDirectory()) {
                    recordJarEntryName(nonClassEntries, entry.getName());
                }
            }
            final Manifest manifest = jarFile.getManifest();
            final String classPath = manifest == null
                    ? null
                    : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
            if (classPath != null && !classPath.isBlank()) {
                final StringTokenizer tokens = new StringTokenizer(classPath);
                while (tokens.hasMoreTokens()) {
                    final String token = tokens.nextToken();
                    try {
                        @SuppressWarnings("deprecation") final URL depUrl = new URL(jarUrl, token);
                        if ("file".equalsIgnoreCase(depUrl.getProtocol())) {
                            queue.addLast(depUrl);
                        }
                    } catch (IOException | IllegalArgumentException e) {
                        LOGGER.debug("[SSOptimizer] 跳过无效 Manifest Class-Path 条目 " + token + " @ " + jarPath);
                    }
                }
            }
        } catch (IOException | SecurityException e) {
            // 无法打开的损坏归档在运行期同样无法经 ClassLoader 读取，跳过该归档而不废止其余正常归档索引。
            LOGGER.warn("[SSOptimizer] 跳过无法读取的类路径归档: " + jarPath, e);
        }
    }

    static void recordJarEntryName(final Set<String> target, final @Nullable String rawName) {
        if (rawName == null || rawName.isEmpty() || rawName.endsWith(".class")) {
            return;
        }
        final String normalized = stripLeadingSlashes(rawName);
        if (normalized.isEmpty()) {
            return;
        }
        target.add(normalized);
        if (normalized.startsWith("META-INF/versions/")) {
            final int verEnd = normalized.indexOf('/', "META-INF/versions/".length());
            if (verEnd > 0 && verEnd + 1 < normalized.length()) {
                final String mrPath = normalized.substring(verEnd + 1);
                if (!mrPath.endsWith(".class")) {
                    target.add(mrPath);
                }
            }
        }
    }

    static String stripLeadingSlashes(final String path) {
        int i = 0;
        final int len = path.length();
        while (i < len && path.charAt(i) == '/') {
            i++;
        }
        return i == 0 ? path : path.substring(i);
    }

    static String topSegmentAnySeparator(final @Nullable String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        int start = 0;
        final int len = path.length();
        while (start + 1 < len && path.charAt(start) == '.'
                && (path.charAt(start + 1) == '/' || path.charAt(start + 1) == '\\')) {
            start += 2;
        }
        int end = start;
        while (end < len && path.charAt(end) != '/' && path.charAt(end) != '\\') {
            end++;
        }
        return path.substring(start, end).toLowerCase(Locale.ROOT);
    }

    static final class Snapshot {

        final ClassLoader           classLoader;
        final @Nullable ClassLoader unindexedParent;

        final int         indexedSourceCount;
        final boolean     fallbackAll;
        final Set<String> nonClassEntries;
        final List<Path>  classpathDirectories;

        Snapshot(final ClassLoader classLoader,
                 final @Nullable ClassLoader unindexedParent,
                 final int indexedSourceCount,
                 final boolean fallbackAll,
                 final Set<String> nonClassEntries,
                 final List<Path> classpathDirectories) {
            this.classLoader = classLoader;
            this.unindexedParent = unindexedParent;
            this.indexedSourceCount = indexedSourceCount;
            this.fallbackAll = fallbackAll;
            this.nonClassEntries = nonClassEntries;
            this.classpathDirectories = classpathDirectories;
        }

        boolean mayExist(final String normalizedPath) {
            if (nonClassEntries.contains(normalizedPath)) {
                return true;
            }
            return existsInClasspathDirectory(normalizedPath);
        }

        boolean existsInClasspathDirectory(final String normalizedPath) {
            if (classpathDirectories.isEmpty()) {
                return false;
            }
            for (final Path dir : classpathDirectories) {
                try {
                    if (Files.isRegularFile(dir.resolve(normalizedPath))) {
                        return true;
                    }
                } catch (InvalidPathException e) {
                    LOGGER.debug("[SSOptimizer] 跳过包含非法路径字符的类路径目录查询: " + normalizedPath);
                    return false;
                }
            }
            return false;
        }

    }

}

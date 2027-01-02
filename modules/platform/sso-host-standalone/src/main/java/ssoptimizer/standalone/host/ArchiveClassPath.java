package ssoptimizer.standalone.host;

import github.kasuminova.ssoptimizer.util.jvm.ClassHierarchyResolver;
import github.kasuminova.ssoptimizer.util.mod.ModClassIndex;
import net.minecraft.launchwrapper.LaunchClassLoader;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

final class ArchiveClassPath extends URLStreamHandler {

    private static final System.Logger LOG = System.getLogger(ArchiveClassPath.class.getName());

    /**
     * URLClassPath 以 FileNotFoundException 表示条目未命中；复用的无栈实例可避免每 jar 采集堆栈。
     */
    private static final FileNotFoundException MISSING_ENTRY = new FileNotFoundException("entry not found") {

        @Override
        public Throwable fillInStackTrace() {
            return this;
        }

    };

    private static volatile Map<Path, ModClassIndex.Owner> modOwners = Map.of();

    private static volatile @Nullable ClassLoader fallbackClassLoader;

    private final ModClassIndex.@Nullable Owner owner;

    private final Roots   roots;
    private final URL     origin;
    private final Path    archivePath;
    private final URL     definition;
    private final String  prefix;
    private final boolean game;
    private final boolean mod;

    private final @Nullable URLClassLoader directory;

    private final Set<String> rejected = new HashSet<>();

    private final LinkedHashMap<String, URLConnection> recent = new LinkedHashMap<>(16, .75f, true);

    private volatile @Nullable JarFile     jar;
    private volatile @Nullable Set<String> topSegments;

    private volatile boolean opened;

    @FunctionalInterface
    interface ClassNormalizer { byte[] apply(String internalName, byte[] bytes, Function<String, byte @Nullable []> headerLookup); }

    static void installModOwners(Map<Path, ModClassIndex.Owner> owners) {
        modOwners = owners;
    }

    static void installFallbackClassLoader(ClassLoader loader) {
        fallbackClassLoader = loader;
    }

    static void mount(LaunchClassLoader loader, List<Path> archives, Set<Path> game, Map<Path, Path> originals, Predicate<URL> mod,
                      BiFunction<String, byte[], byte[]> normalizer)
            throws IOException {
        mount(loader, archives, game, originals, mod, normalizer, normalizer);
    }

    static void mount(LaunchClassLoader loader, List<Path> archives, Set<Path> game, Map<Path, Path> originals, Predicate<URL> mod,
                      BiFunction<String, byte[], byte[]> normalizer,
                      BiFunction<String, byte[], byte[]> signedNormalizer)
            throws IOException {
        mount(loader.getSources()::add, loader::addSilentURL, archives, game, originals, mod,
                adapt(normalizer), signedNormalizer);
    }

    static void mount(LaunchClassLoader loader, List<Path> archives, Set<Path> game, Map<Path, Path> originals, Predicate<URL> mod,
                      ClassNormalizer normalizer,
                      BiFunction<String, byte[], byte[]> signedNormalizer)
            throws IOException {
        mount(loader.getSources()::add, loader::addSilentURL, archives, game, originals, mod, normalizer, signedNormalizer);
    }

    static void mount(Consumer<URL> addPublicSource, Consumer<URL> addArchiveUrl, List<Path> archives, Set<Path> game,
                      Map<Path, Path> originals, Predicate<URL> mod,
                      BiFunction<String, byte[], byte[]> normalizer)
            throws IOException {
        mount(addPublicSource, addArchiveUrl, archives, game, originals, mod, adapt(normalizer), normalizer);
    }

    static void mount(Consumer<URL> addPublicSource, Consumer<URL> addArchiveUrl, List<Path> archives, Set<Path> game,
                      Map<Path, Path> originals, Predicate<URL> mod,
                      BiFunction<String, byte[], byte[]> normalizer,
                      BiFunction<String, byte[], byte[]> signedNormalizer)
            throws IOException {
        mount(addPublicSource, addArchiveUrl, archives, game, originals, mod, adapt(normalizer), signedNormalizer);
    }

    static void mount(Consumer<URL> addPublicSource, Consumer<URL> addArchiveUrl, List<Path> archives, Set<Path> game,
                      Map<Path, Path> originals, Predicate<URL> mod,
                      ClassNormalizer normalizer,
                      BiFunction<String, byte[], byte[]> signedNormalizer)
            throws IOException {
        var roots = new Roots(addArchiveUrl, archives, game, originals, mod, normalizer, signedNormalizer);
        for (Path path : archives) {
            URL url = path.toUri().toURL();
            roots.pending.addLast(url);
            addPublicSource.accept(url);
        }
        roots.next();
    }

    private static ClassNormalizer adapt(BiFunction<String, byte[], byte[]> normalizer) {
        return (name, bytes, ignoredLookup) -> normalizer.apply(name, bytes);
    }

    private static final class Roots {

        final Consumer<URL>   addArchiveUrl;
        final List<Path>      allArchivePaths;
        final Set<Path>       game;
        final Map<Path, Path> originals;
        final Map<Path, URL>  converted = new HashMap<>();
        final Predicate<URL>  mod;
        final ClassNormalizer normalizer;

        final BiFunction<String, byte[], byte[]> signedNormalizer;

        final ArrayDeque<URL> pending = new ArrayDeque<>();
        final Set<URL>        mounted = new HashSet<>();

        final CopyOnWriteArrayList<ArchiveClassPath> activeArchives = new CopyOnWriteArrayList<>();

        Roots(Consumer<URL> addArchiveUrl, List<Path> archives, Set<Path> game, Map<Path, Path> originals, Predicate<URL> mod,
              ClassNormalizer normalizer,
              BiFunction<String, byte[], byte[]> signedNormalizer) throws IOException {
            this.addArchiveUrl = addArchiveUrl;
            this.allArchivePaths = List.copyOf(archives);
            this.game = game;
            this.originals = originals;
            for (var entry : originals.entrySet()) {
                if (!entry.getKey().equals(entry.getValue())) {
                    converted.put(entry.getValue(), entry.getKey().toUri().toURL());
                }
            }
            this.mod = mod;
            this.normalizer = normalizer;
            this.signedNormalizer = signedNormalizer;
        }

        synchronized void prependPending(ArrayDeque<URL> dependencies) {
            while (!dependencies.isEmpty()) {
                pending.addFirst(dependencies.removeLast());
            }
        }

        synchronized void next() {
            while (!pending.isEmpty()) {
                URL url = pending.removeFirst();
                if (!mounted.add(url)) {
                    continue;
                }
                URL archiveUrl;
                try {
                    ArchiveClassPath view = new ArchiveClassPath(this, url);
                    activeArchives.add(view);
                    archiveUrl = URL.of(URI.create("jar:" + view.prefix), view);
                } catch (IOException | UncheckedIOException | IllegalArgumentException invalid) {
                    LOG.log(System.Logger.Level.WARNING, "跳过无效类路径 " + url, invalid);
                    continue;
                }
                addArchiveUrl.accept(archiveUrl);
                return;
            }
        }

    }

    private ArchiveClassPath(Roots roots, URL origin) throws IOException {
        this.roots = roots;
        this.origin = origin;
        this.prefix = origin.toExternalForm() + "!/";
        Path path = path(origin);
        this.archivePath = path;
        owner = modOwners.isEmpty() ? null : modOwners.getOrDefault(path, ModClassIndex.Owner.UNKNOWN);
        definition = roots.originals.getOrDefault(path, path).toUri().toURL();
        directory = origin.getPath().endsWith("/") ? new URLClassLoader(new URL[] {origin}, null) : null;
        game = roots.game.contains(path);
        mod = directory == null && Files.isRegularFile(path) && roots.mod.test(origin);
    }

    private static Path path(URL url) throws IOException {
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException ex) {
            throw new IOException("无效的本地类路径 " + url, ex);
        }
    }

    private void ensureOpened() throws IOException {
        if (!opened) {
            open();
        }
    }

    private synchronized void open() throws IOException {
        if (opened) {
            return;
        }
        JarFile openedJar = null;
        boolean published = false;
        try {
            if (directory != null || !Files.isRegularFile(path(origin))) {
                return;
            }
            openedJar = new JarFile(path(origin).toFile(), true, JarFile.OPEN_READ, Runtime.version());
            Set<String> segments = collectTopSegments(openedJar);
            Manifest manifest = openedJar.getManifest();
            topSegments = segments;
            jar = openedJar;
            published = true;
            String classPath = manifest == null ? null : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
            if (classPath == null) {
                return;
            }
            var dependencies = new ArrayDeque<URL>();
            var tokens = new StringTokenizer(classPath);
            while (tokens.hasMoreTokens()) {
                String name = tokens.nextToken();
                try {
                    @SuppressWarnings("deprecation") URL url = new URL(definition, name);
                    if (!url.getProtocol().equals("file")) {
                        continue;
                    }
                    if (!roots.converted.isEmpty()) {
                        Path requested = path(url);
                        if (Files.isRegularFile(requested)) {
                            url = roots.converted.getOrDefault(requested.toRealPath(), url);
                        }
                    }
                    dependencies.addLast(url);
                } catch (IOException | IllegalArgumentException failure) {
                    LOG.log(System.Logger.Level.WARNING, "跳过无效 Class-Path 条目 " + name + " @ " + origin, failure);
                }
            }
            roots.prependPending(dependencies);
        } catch (SecurityException failure) {
            throw new LinkageError("无法读取签名归档 " + origin, failure);
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.WARNING, "无法读取归档 " + origin, failure);
        } finally {
            if (openedJar != null && !published) {
                try {
                    openedJar.close();
                } catch (IOException closeError) {
                    LOG.log(System.Logger.Level.WARNING, "关闭失败的归档句柄异常 " + origin, closeError);
                }
            }
            try {
                // 必须在下一个归档加入 URLClassPath 之后再置位 opened，
                // 否则并发线程看到 opened == true 会跳过 open() 锁，在下一个归档尚未入队时提前结束查找。
                roots.next();
            } finally {
                opened = true;
            }
        }
    }

    private static Set<String> collectTopSegments(JarFile jarFile) {
        Set<String> segments = new HashSet<>();
        Enumeration<JarEntry> entries = jarFile.entries();
        while (entries.hasMoreElements()) {
            addEntryTopSegments(segments, entries.nextElement().getName());
        }
        return Set.copyOf(segments);
    }

    static void addEntryTopSegments(Set<String> target, @Nullable String entryName) {
        if (entryName == null || entryName.isEmpty()) {
            return;
        }
        String top = topSegment(entryName);
        if (top != null) {
            target.add(top);
        }
        // Multi-Release JAR 条目位于 META-INF/versions/<ver>/...，同时索引版本目录后的真实顶层段。
        if (entryName.startsWith("META-INF/versions/")) {
            int versionEnd = entryName.indexOf('/', "META-INF/versions/".length());
            if (versionEnd > 0 && versionEnd + 1 < entryName.length()) {
                String mrTop = topSegment(entryName.substring(versionEnd + 1));
                if (mrTop != null) {
                    target.add(mrTop);
                }
            }
        }
    }

    static @Nullable String topSegment(@Nullable String name) {
        if (name == null || name.isEmpty() || name.charAt(0) == '/') {
            return null;
        }
        int slash = name.indexOf('/');
        return slash < 0 ? name : name.substring(0, slash);
    }

    private String resourceName(URL url) {
        return decodeResourcePath(url.getPath().substring(prefix.length()));
    }

    static String decodeResourcePath(String raw) {
        int firstPercent = raw.indexOf('%');
        if (firstPercent < 0) {
            return raw;
        }
        int len = raw.length();
        StringBuilder sb = new StringBuilder(len);
        sb.append(raw, 0, firstPercent);
        byte[] buf = new byte[16];
        int i = firstPercent;
        while (i < len) {
            char c = raw.charAt(i);
            if (c == '%' && i + 2 < len) {
                int hi = hexDigit(raw.charAt(i + 1));
                int lo = hexDigit(raw.charAt(i + 2));
                if (hi >= 0 && lo >= 0) {
                    int n = 0;
                    while (i + 2 < len && raw.charAt(i) == '%') {
                        int h = hexDigit(raw.charAt(i + 1));
                        int l = hexDigit(raw.charAt(i + 2));
                        if (h < 0 || l < 0) {
                            break;
                        }
                        if (n == buf.length) {
                            buf = Arrays.copyOf(buf, buf.length << 1);
                        }
                        buf[n++] = (byte) ((h << 4) | l);
                        i += 3;
                    }
                    sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                    continue;
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static int hexDigit(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    private URL resource(String realName) throws IOException {
        try {
            return URI.create("jar:" + prefix + new URI(null, null, "/" + realName, null).getRawPath().substring(1)).toURL();
        } catch (URISyntaxException ex) {
            throw new IOException("无效的归档条目 " + realName, ex);
        }
    }

    @Override
    protected String toExternalForm(URL url) {
        if (url.getPath().startsWith(prefix) && url.getPath().length() > prefix.length()) {
            String name = resourceName(url);
            if (directory != null) {
                URL file = directory.findResource(name);
                if (file != null) {
                    return file.toExternalForm();
                }
            } else {
                JarFile currentJar = jar;
                if (currentJar != null) {
                    var entry = currentJar.getJarEntry(name);
                    if (entry != null) {
                        try {
                            return resource(entry.getRealName()).toExternalForm();
                        } catch (IOException failure) {
                            throw new UncheckedIOException(failure);
                        }
                    }
                }
            }
        }
        return super.toExternalForm(url);
    }

    @Override
    protected URLConnection openConnection(URL url) throws IOException {
        ensureOpened();
        String name = resourceName(url);
        if (directory != null) {
            URL file = directory.findResource(name);
            if (file == null) {
                throw MISSING_ENTRY;
            }
            return file.openConnection();
        }
        JarFile currentJar = jar;
        if (currentJar == null) {
            throw MISSING_ENTRY;
        }
        Set<String> segments = topSegments;
        String top = topSegment(name);
        if (top != null && segments != null && !segments.contains(top)) {
            throw MISSING_ENTRY;
        }
        JarEntry entry = currentJar.getJarEntry(name);
        if (entry == null) {
            throw MISSING_ENTRY;
        }
        if (!name.endsWith(".class") || name.startsWith("META-INF/")) {
            return resource(entry.getRealName()).openConnection();
        }
        synchronized (this) {
            if (rejected.contains(name)) {
                throw MISSING_ENTRY;
            }
            var cached = recent.get(name);
            if (cached != null) {
                return cached;
            }
        }
        URL source = resource(entry.getRealName());
        byte[] raw;
        try (var in = currentJar.getInputStream(entry)) {
            raw = in.readAllBytes();
        } catch (SecurityException failure) {
            throw new LinkageError("无法读取签名类 " + source, failure);
        } catch (ZipException | EOFException corrupt) {
            return reject(name, source, corrupt);
        }
        byte[] bytes;
        try {
            if (mod || game) {
                boolean signed = entry.getCodeSigners() != null;
                String internalName = name.substring(0, name.length() - 6);
                bytes = signed
                        ? roots.signedNormalizer.apply(internalName, raw)
                        : roots.normalizer.apply(internalName, raw, this::lookupClassHeaderBytes);
            } else {
                bytes = raw;
            }
        } catch (IllegalArgumentException invalid) {
            return reject(name, source, invalid);
        }
        var connection = new JarURLConnection(source) {

            @Override
            public void connect() {
            }

            // RFB 通过 getURL 设置类来源，通过 getJarFileURL 检查包密封。
            @Override
            public URL getURL() {
                return definition;
            }

            @Override
            public URL getJarFileURL() {
                return definition;
            }

            @Override
            public JarFile getJarFile() {
                return currentJar;
            }

            @Override
            public JarEntry getJarEntry() {
                return entry;
            }

            @Override
            public InputStream getInputStream() {
                // URL 探测也会打开连接，只有实际读取类字节才计入来源。
                if (owner != null) {
                    ModClassIndex.SHARED.record(name, owner);
                }
                return new ByteArrayInputStream(bytes);
            }

            @Override
            public int getContentLength() {
                return bytes.length;
            }

            @Override
            public long getContentLengthLong() {
                return bytes.length;
            }

        };
        synchronized (this) {
            recent.put(name, connection);
            if (recent.size() > 16) {
                recent.pollFirstEntry();
            }
        }
        return connection;
    }

    private byte @Nullable [] lookupClassHeaderBytes(String internalName) {
        String entryName = internalName + ".class";
        byte[] local = readRawEntryBytes(entryName);
        if (local != null) {
            return local;
        }
        Set<Path> checkedPaths = new HashSet<>();
        checkedPaths.add(archivePath);
        for (ArchiveClassPath sibling : roots.activeArchives) {
            if (sibling == this) {
                continue;
            }
            if (sibling.opened) {
                checkedPaths.add(sibling.archivePath);
                byte[] found = sibling.readRawEntryBytes(entryName);
                if (found != null) {
                    return found;
                }
            }
        }
        // 沙盒内的兄弟归档采用按需链式打开，未打开的归档通过只读临时句柄直接读取单条类头，避免触发 open() 锁链。
        for (Path archive : roots.allArchivePaths) {
            if (!checkedPaths.add(archive)) {
                continue;
            }
            byte[] found = readRawEntryFromPath(archive, entryName);
            if (found != null) {
                return found;
            }
        }
        return ClassHierarchyResolver.readClassBytesFromLoader(fallbackClassLoader, entryName);
    }

    private byte @Nullable [] readRawEntryBytes(String entryName) {
        if (directory != null) {
            URL file = directory.findResource(entryName);
            if (file == null) {
                return null;
            }
            try (InputStream in = file.openStream()) {
                return in.readAllBytes();
            } catch (IOException failure) {
                LOG.log(System.Logger.Level.DEBUG, "读取目录类头字节失败: " + file, failure);
                return null;
            }
        }
        JarFile currentJar = jar;
        if (currentJar == null) {
            return null;
        }
        Set<String> segments = topSegments;
        String top = topSegment(entryName);
        if (top != null && segments != null && !segments.contains(top)) {
            return null;
        }
        JarEntry entry = currentJar.getJarEntry(entryName);
        if (entry == null) {
            return null;
        }
        try (InputStream in = currentJar.getInputStream(entry)) {
            return in.readAllBytes();
        } catch (IOException | SecurityException failure) {
            LOG.log(System.Logger.Level.DEBUG, "读取归档类头字节失败: " + origin + "!/" + entryName, failure);
            return null;
        }
    }

    private static byte @Nullable [] readRawEntryFromPath(Path archive, String entryName) {
        if (Files.isDirectory(archive)) {
            Path target = archive.resolve(entryName);
            if (!Files.isRegularFile(target)) {
                return null;
            }
            try {
                return Files.readAllBytes(target);
            } catch (IOException failure) {
                LOG.log(System.Logger.Level.DEBUG, "读取未打开目录类头失败: " + target, failure);
                return null;
            }
        }
        if (!Files.isRegularFile(archive)) {
            return null;
        }
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            ZipEntry entry = zip.getEntry(entryName);
            if (entry == null) {
                return null;
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return in.readAllBytes();
            }
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.DEBUG, "读取未打开归档类头失败: " + archive + "!/" + entryName, failure);
            return null;
        }
    }

    private URLConnection reject(String name, URL source, Exception cause) throws IOException {
        if (!mod) {
            throw new LinkageError("归档类格式无效 " + source, cause);
        }
        synchronized (this) {
            rejected.add(name);
        }
        LOG.log(System.Logger.Level.WARNING, "跳过损坏的模组类 " + source, cause);
        throw new FileNotFoundException(name);
    }

}

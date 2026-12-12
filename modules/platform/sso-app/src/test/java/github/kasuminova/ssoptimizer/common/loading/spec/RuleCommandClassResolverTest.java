package github.kasuminova.ssoptimizer.common.loading.spec;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleCommandClassResolverTest {

    @Test
    void indexesJarClassesWithoutProbingNonMatchingPackagesOrRunningClinit(@TempDir final Path tempDir) throws Exception {
        final Path jarPath = tempDir.resolve("commands.jar");
        writeJar(jarPath, Map.of(
                "pkg/third/TargetCmd.class", classBytesThrowingInClinit("pkg/third/TargetCmd"),
                "pkg/third/TargetCmd$1.class", simpleClassBytes("pkg/third/TargetCmd$1"),
                "pkg/third/Outer$NamedInner.class", simpleClassBytes("pkg/third/Outer$NamedInner"),
                "pkg/third/sub/NestedCmd.class", simpleClassBytes("pkg/third/sub/NestedCmd")
        ));

        final List<String> packages = List.of("pkg.first", "pkg.second", "pkg.third", "pkg.fourth");
        final RuleCommandClassResolver resolver = new RuleCommandClassResolver();
        final AtomicInteger sourceChecks = new AtomicInteger();

        try (TrackingUrlClassLoader compiledLoader = new TrackingUrlClassLoader(new URL[]{jarPath.toUri().toURL()}, null)) {
            final String resolved = resolver.resolve("TargetCmd", packages, compiledLoader, null, path -> {
                sourceChecks.incrementAndGet();
                return false;
            });
            assertEquals("pkg.third.TargetCmd", resolved);
            assertEquals(List.of("pkg.third.TargetCmd"), compiledLoader.requestedClasses);
            assertEquals(0, sourceChecks.get());

            // 二次查询走缓存，不再触及类加载器。
            final String cached = resolver.resolve("TargetCmd", packages, compiledLoader, null, path -> {
                sourceChecks.incrementAndGet();
                return false;
            });
            assertEquals("pkg.third.TargetCmd", cached);
            assertEquals(1, compiledLoader.requestedClasses.size());

            assertEquals("pkg.third.sub.NestedCmd",
                    resolver.resolve("sub.NestedCmd", packages, compiledLoader, null, path -> false));
            assertEquals("pkg.third.Outer$NamedInner",
                    resolver.resolve("Outer$NamedInner", packages, compiledLoader, null, path -> false));

            assertThrows(RuntimeException.class,
                    () -> resolver.resolve("TargetCmd$1", packages, compiledLoader, null, path -> false));
        }
    }

    @Test
    void respectsPackageOrderWithNestedAndDuplicatePackagesAndDirectoryEntries(@TempDir final Path tempDir) throws Exception {
        final Path jarPath = tempDir.resolve("mods.jar");
        writeJar(jarPath, Map.of(
                "data/scripts/rulecmd/SharedCmd.class", simpleClassBytes("data/scripts/rulecmd/SharedCmd"),
                "data/scripts/rulecmd/OnlyNested.class", simpleClassBytes("data/scripts/rulecmd/OnlyNested")
        ));

        final Path dirRoot = tempDir.resolve("classes");
        writeClassFile(dirRoot, "pkg/early/SharedCmd.class", simpleClassBytes("pkg/early/SharedCmd"));
        writeClassFile(dirRoot, "pkg/late/DirOnlyCmd.class", simpleClassBytes("pkg/late/DirOnlyCmd"));

        final List<String> packages = List.of(
                "data.scripts",
                "pkg.early",
                "data.scripts.rulecmd",
                "data.scripts.rulecmd",
                "pkg.late"
        );
        final RuleCommandClassResolver resolver = new RuleCommandClassResolver();

        try (TrackingUrlClassLoader loader = new TrackingUrlClassLoader(
                new URL[]{jarPath.toUri().toURL(), dirRoot.toUri().toURL()}, null)) {
            assertEquals("pkg.early.SharedCmd", resolver.resolve("SharedCmd", packages, loader, null, path -> false));
            assertEquals("data.scripts.rulecmd.OnlyNested", resolver.resolve("OnlyNested", packages, loader, null, path -> false));
            assertEquals("data.scripts.rulecmd.OnlyNested", resolver.resolve("rulecmd.OnlyNested", packages, loader, null, path -> false));
            assertEquals("pkg.late.DirOnlyCmd", resolver.resolve("DirOnlyCmd", packages, loader, null, path -> false));
        }
    }

    @Test
    void fallsThroughWhenEarlierCandidateFailsToLoad(@TempDir final Path tempDir) throws Exception {
        final Path jarPath = tempDir.resolve("collision.jar");
        writeJar(jarPath, Map.of(
                "pkg/broken/DualCmd.class", new byte[]{0x00, 0x01, 0x02, 0x03},
                "pkg/valid/DualCmd.class", simpleClassBytes("pkg/valid/DualCmd")
        ));

        final List<String> packages = List.of("pkg.broken", "pkg.valid");
        final RuleCommandClassResolver resolver = new RuleCommandClassResolver();

        try (TrackingUrlClassLoader loader = new TrackingUrlClassLoader(new URL[]{jarPath.toUri().toURL()}, null)) {
            assertEquals("pkg.valid.DualCmd", resolver.resolve("DualCmd", packages, loader, null, path -> false));
            assertEquals(List.of("pkg.broken.DualCmd", "pkg.valid.DualCmd"), loader.requestedClasses);
        }
    }

    @Test
    void fallsBackToSourceLoaderOnlyWhenSourceFileExists(@TempDir final Path tempDir) throws Exception {
        final Path jarPath = tempDir.resolve("compiled.jar");
        writeJar(jarPath, Map.of(
                "pkg/compiled/CompiledCmd.class", simpleClassBytes("pkg/compiled/CompiledCmd")
        ));

        final List<String> packages = List.of("pkg.compiled", "data.scripts.rulecmd");
        final InMemoryClassLoader sourceLoader = new InMemoryClassLoader(Map.of(
                "data.scripts.rulecmd.SourceOnlyCmd", simpleClassBytes("data/scripts/rulecmd/SourceOnlyCmd")
        ));
        final RuleCommandClassResolver resolver = new RuleCommandClassResolver();
        final Set<String> existingSources = Set.of("data/scripts/rulecmd/SourceOnlyCmd.java");

        try (TrackingUrlClassLoader compiledLoader = new TrackingUrlClassLoader(new URL[]{jarPath.toUri().toURL()}, null)) {
            final String resolved = resolver.resolve(
                    "SourceOnlyCmd",
                    packages,
                    compiledLoader,
                    sourceLoader,
                    existingSources::contains
            );
            assertEquals("data.scripts.rulecmd.SourceOnlyCmd", resolved);
            assertTrue(compiledLoader.requestedClasses.isEmpty());
            assertEquals(List.of("data.scripts.rulecmd.SourceOnlyCmd"), sourceLoader.requestedClasses);

            final RuntimeException missing = assertThrows(RuntimeException.class, () -> resolver.resolve(
                    "NoSuchCmd",
                    packages,
                    compiledLoader,
                    sourceLoader,
                    existingSources::contains
            ));
            assertEquals("Command [NoSuchCmd] not found in packages:\npkg.compiled\ndata.scripts.rulecmd\n",
                    missing.getMessage());
            // 不存在 .java 源文件时不得触发 sourceLoader 加载。
            assertEquals(List.of("data.scripts.rulecmd.SourceOnlyCmd"), sourceLoader.requestedClasses);
        }
    }

    @Test
    void resolvesOpaqueCustomClassLoaderAndRefreshesDynamicUrlAdditions(@TempDir final Path tempDir) throws Exception {
        final InMemoryClassLoader opaqueLoader = new InMemoryClassLoader(Map.of(
                "pkg.mem.DynamicCmd", simpleClassBytes("pkg/mem/DynamicCmd")
        ));
        final RuleCommandClassResolver resolver = new RuleCommandClassResolver();
        assertEquals("pkg.mem.DynamicCmd",
                resolver.resolve("DynamicCmd", List.of("pkg.other", "pkg.mem"), opaqueLoader, null, path -> false));

        final Path jar1 = tempDir.resolve("first.jar");
        final Path jar2 = tempDir.resolve("second.jar");
        writeJar(jar1, Map.of("pkg/dyn/FirstCmd.class", simpleClassBytes("pkg/dyn/FirstCmd")));
        writeJar(jar2, Map.of("pkg/dyn/SecondCmd.class", simpleClassBytes("pkg/dyn/SecondCmd")));

        final RuleCommandClassResolver dynamicResolver = new RuleCommandClassResolver();
        final List<String> packages = List.of("pkg.dyn");
        try (MutableUrlClassLoader mutableLoader = new MutableUrlClassLoader(new URL[]{jar1.toUri().toURL()})) {
            assertEquals("pkg.dyn.FirstCmd", dynamicResolver.resolve("FirstCmd", packages, mutableLoader, null, path -> false));
            mutableLoader.appendUrl(jar2.toUri().toURL());
            assertEquals("pkg.dyn.SecondCmd", dynamicResolver.resolve("SecondCmd", packages, mutableLoader, null, path -> false));
        }
    }

    @Test
    void formatsNotFoundErrorExactlyLikeVanillaIncludingDuplicatesAndNullCommand(@TempDir final Path tempDir) throws Exception {
        final Path jarPath = tempDir.resolve("empty.jar");
        writeJar(jarPath, Map.of());
        final List<String> packages = List.of("pkg.one", "pkg.two", "pkg.one");
        final RuleCommandClassResolver resolver = new RuleCommandClassResolver();

        try (TrackingUrlClassLoader loader = new TrackingUrlClassLoader(new URL[]{jarPath.toUri().toURL()}, null)) {
            final RuntimeException missing = assertThrows(RuntimeException.class,
                    () -> resolver.resolve("Missing", packages, loader, null, path -> false));
            assertEquals("Command [Missing] not found in packages:\npkg.one\npkg.two\npkg.one\n", missing.getMessage());

            final RuntimeException nullCmd = assertThrows(RuntimeException.class,
                    () -> resolver.resolve(null, packages, loader, null, path -> false));
            assertEquals("Command [null] not found in packages:\npkg.one\npkg.two\npkg.one\n", nullCmd.getMessage());
        }
    }

    @Test
    void supportsConcurrentResolutionWithoutRaces(@TempDir final Path tempDir) throws Exception {
        final Path jarPath = tempDir.resolve("concurrent.jar");
        final Map<String, byte[]> entries = new ConcurrentHashMap<>();
        final int commandCount = 32;
        for (int i = 0; i < commandCount; i++) {
            final String pkg = "pkg/p" + (i % 4);
            final String name = pkg + "/Cmd" + i;
            entries.put(name + ".class", simpleClassBytes(name));
        }
        writeJar(jarPath, entries);

        final List<String> packages = List.of("pkg.p0", "pkg.p1", "pkg.p2", "pkg.p3");
        final RuleCommandClassResolver resolver = new RuleCommandClassResolver();
        final int threadCount = 8;

        try (TrackingUrlClassLoader loader = new TrackingUrlClassLoader(new URL[]{jarPath.toUri().toURL()}, null);
             ExecutorService pool = Executors.newFixedThreadPool(threadCount)) {
            final CountDownLatch ready = new CountDownLatch(threadCount);
            final CountDownLatch start = new CountDownLatch(1);
            final List<Future<Void>> futures = new ArrayList<>();

            for (int t = 0; t < threadCount; t++) {
                final int workerId = t;
                futures.add(pool.submit((Callable<Void>) () -> {
                    ready.countDown();
                    start.await();
                    for (int round = 0; round < 20; round++) {
                        for (int i = 0; i < commandCount; i++) {
                            final int idx = (i + workerId) % commandCount;
                            final String expected = "pkg.p" + (idx % 4) + ".Cmd" + idx;
                            assertEquals(expected, resolver.resolve("Cmd" + idx, packages, loader, null, path -> false));
                        }
                    }
                    return null;
                }));
            }

            ready.await();
            start.countDown();
            for (final Future<Void> future : futures) {
                future.get();
            }
        }
    }

    private static void writeJar(final Path jarPath, final Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jarPath))) {
            for (final Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
    }

    private static void writeClassFile(final Path rootDir, final String relPath, final byte[] bytes) throws IOException {
        final Path target = rootDir.resolve(relPath);
        Files.createDirectories(target.getParent());
        Files.write(target, bytes);
    }

    private static byte[] simpleClassBytes(final String internalName) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);
        final MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] classBytesThrowingInClinit(final String internalName) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);
        final MethodVisitor clinit = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        clinit.visitTypeInsn(Opcodes.NEW, "java/lang/AssertionError");
        clinit.visitInsn(Opcodes.DUP);
        clinit.visitLdcInsn("clinit must not run during command resolution");
        clinit.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/AssertionError", "<init>", "(Ljava/lang/Object;)V", false);
        clinit.visitInsn(Opcodes.ATHROW);
        clinit.visitMaxs(3, 0);
        clinit.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static final class TrackingUrlClassLoader extends URLClassLoader {
        final List<String> requestedClasses = new CopyOnWriteArrayList<>();

        TrackingUrlClassLoader(final URL[] urls, final ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("java.")) {
                requestedClasses.add(name);
            }
            return super.loadClass(name, resolve);
        }
    }

    private static final class MutableUrlClassLoader extends URLClassLoader {
        MutableUrlClassLoader(final URL[] urls) {
            super(urls, null);
        }

        void appendUrl(final URL url) {
            super.addURL(url);
        }
    }

    private static final class InMemoryClassLoader extends ClassLoader {
        private final Map<String, byte[]> classes;
        final List<String> requestedClasses = new CopyOnWriteArrayList<>();

        InMemoryClassLoader(final Map<String, byte[]> classes) {
            super(null);
            this.classes = classes;
        }

        @Override
        protected Class<?> findClass(final String name) throws ClassNotFoundException {
            requestedClasses.add(name);
            final byte[] bytes = classes.get(name);
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}

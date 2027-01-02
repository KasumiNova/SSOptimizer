package github.kasuminova.ssoptimizer.common.loading.spec;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RuleCommandClassResolverTest {

    @Test
    void packageTrieMatchesNestedAndManySiblingPackagesAndFiltersAnonymousClasses() {
        final String[] prefixes = new String[12];
        final int[] uniqueIndices = new int[12];
        prefixes[0] = "com/foo/";
        prefixes[1] = "com/foo/bar/";
        for (int i = 2; i < 12; i++) {
            prefixes[i] = (char) ('a' + i) + "/pkg/";
        }
        for (int i = 0; i < 12; i++) {
            uniqueIndices[i] = i;
        }

        final RuleCommandClassResolver.PackageTrie trie = RuleCommandClassResolver.PackageTrie.build(prefixes, uniqueIndices);
        final Map<String, Object> candidates = new HashMap<>();

        trie.indexClassEntry("com/foo/bar/MyCmd.class", candidates);
        trie.indexClassEntry("com/foo/bar/MyCmd$1.class", candidates);
        trie.indexClassEntry("com/foo/bar/MyCmd$Inner.class", candidates);
        trie.indexClassEntry("com/other/Unrelated.class", candidates);
        trie.indexClassEntry("j/pkg/SiblingCmd.class", candidates);
        trie.indexClassEntry("com/foo/DirectCmd.class", candidates);

        assertEquals(1, candidates.get("MyCmd"));
        assertEquals(0, candidates.get("bar.MyCmd"));
        assertEquals(1, candidates.get("MyCmd$Inner"));
        assertEquals(0, candidates.get("bar.MyCmd$Inner"));
        assertEquals(9, candidates.get("SiblingCmd"));
        assertEquals(0, candidates.get("DirectCmd"));
        assertFalse(candidates.containsKey("MyCmd$1"));
        assertFalse(candidates.containsKey("Unrelated"));
    }

    @Test
    void packageTrieRecordsMultiplePackageIndicesInAscendingPriorityOrder() {
        final String[] prefixes = {"pkg/first/", "pkg/second/", "pkg/third/"};
        final int[] uniqueIndices = {0, 1, 2};
        final RuleCommandClassResolver.PackageTrie trie = RuleCommandClassResolver.PackageTrie.build(prefixes, uniqueIndices);

        final Map<String, Object> candidates = new HashMap<>();
        trie.indexClassEntry("pkg/third/SharedCmd.class", candidates);
        trie.indexClassEntry("pkg/first/SharedCmd.class", candidates);
        trie.indexClassEntry("pkg/second/SharedCmd.class", candidates);

        assertArrayEquals(new int[] {0, 1, 2}, (int[]) candidates.get("SharedCmd"));
    }

    @Test
    void resolverParallelArchiveScanHonorsPackagePriorityAndSourceFallback(@TempDir final Path tempDir)
            throws IOException {
        final Path jar1 = tempDir.resolve("mod1.jar");
        final Path jar2 = tempDir.resolve("mod2.jar");
        final Path jar3 = tempDir.resolve("mod3.jar");

        writeDummyClassJar(jar1, "com/mod/b/SharedCmd.class", "com/mod/b/OnlyB.class");
        writeDummyClassJar(jar2, "com/mod/a/SharedCmd.class", "com/mod/a/OnlyA.class");
        writeDummyClassJar(jar3, "org/unrelated/Noise.class");

        final Map<String, Boolean> knownCompiled = Map.of(
                "com.mod.a.SharedCmd", true,
                "com.mod.b.SharedCmd", true,
                "com.mod.a.OnlyA", true,
                "com.mod.b.OnlyB", true
        );
        final Map<String, Boolean> knownSources = Map.of(
                "com.mod.b.SourceOnly", true
        );

        try (StubUrlClassLoader compiledLoader = new StubUrlClassLoader(
                new URL[] {jar1.toUri().toURL(), jar2.toUri().toURL(), jar3.toUri().toURL()},
                knownCompiled);
             StubUrlClassLoader sourceLoader = new StubUrlClassLoader(new URL[0], knownSources)) {

            final RuleCommandClassResolver resolver = new RuleCommandClassResolver();
            final List<String> packages = List.of("com.mod.a", "com.mod.b");

            assertEquals("com.mod.a.SharedCmd",
                    resolver.resolve("SharedCmd", packages, compiledLoader, sourceLoader,
                            rel -> "com/mod/b/SourceOnly.java".equals(rel)));
            assertEquals("com.mod.b.OnlyB",
                    resolver.resolve("OnlyB", packages, compiledLoader, sourceLoader, rel -> false));
            assertEquals("com.mod.b.SourceOnly",
                    resolver.resolve("SourceOnly", packages, compiledLoader, sourceLoader,
                            rel -> "com/mod/b/SourceOnly.java".equals(rel)));

            final RuntimeException missing = assertThrows(RuntimeException.class,
                    () -> resolver.resolve("MissingCmd", packages, compiledLoader, sourceLoader, rel -> false));
            assertNotNull(missing.getMessage());
            assertTrue(missing.getMessage().contains("Command [MissingCmd] not found in packages:"));
        }
    }

    private static void writeDummyClassJar(final Path jarPath, final String... entries) throws IOException {
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarPath))) {
            for (final String entry : entries) {
                jos.putNextEntry(new JarEntry(entry));
                jos.write(new byte[] {0});
                jos.closeEntry();
            }
        }
    }

    private static final class StubUrlClassLoader extends URLClassLoader {

        private final Map<String, Boolean> knownClasses;

        StubUrlClassLoader(final URL[] urls, final Map<String, Boolean> knownClasses) {
            super(urls, null);
            this.knownClasses = knownClasses;
        }

        @Override
        protected Class<?> findClass(final String name) throws ClassNotFoundException {
            if (Boolean.TRUE.equals(knownClasses.get(name))) {
                final byte[] bytes = buildMinimalEmptyClass(name.replace('.', '/'));
                return defineClass(name, bytes, 0, bytes.length);
            }
            throw new ClassNotFoundException(name);
        }

        private static byte[] buildMinimalEmptyClass(final String internalName) {
            final byte[] thisUtf8 = internalName.getBytes(StandardCharsets.UTF_8);
            final byte[] superUtf8 = "java/lang/Object".getBytes(StandardCharsets.UTF_8);
            final ByteArrayOutputStream baos = new ByteArrayOutputStream(64 + thisUtf8.length);
            final DataOutputStream out = new DataOutputStream(baos);
            try {
                out.writeInt(0xCAFEBABE);
                out.writeShort(0);
                out.writeShort(52); // Java 8 classfile version
                out.writeShort(5);  // constant_pool_count (4 entries)
                // #1 Class -> #2
                out.writeByte(7);
                out.writeShort(2);
                // #2 Utf8 internalName
                out.writeByte(1);
                out.writeShort(thisUtf8.length);
                out.write(thisUtf8);
                // #3 Class -> #4
                out.writeByte(7);
                out.writeShort(4);
                // #4 Utf8 java/lang/Object
                out.writeByte(1);
                out.writeShort(superUtf8.length);
                out.write(superUtf8);
                out.writeShort(0x0021); // ACC_PUBLIC | ACC_SUPER
                out.writeShort(1);      // this_class
                out.writeShort(3);      // super_class
                out.writeShort(0);      // interfaces_count
                out.writeShort(0);      // fields_count
                out.writeShort(0);      // methods_count
                out.writeShort(0);      // attributes_count
                out.flush();
                return baos.toByteArray();
            } catch (final IOException e) {
                throw new IllegalStateException(e);
            }
        }

    }

}

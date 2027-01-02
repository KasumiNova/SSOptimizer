package github.kasuminova.ssoptimizer.common.loading.resource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClasspathResourceIndexTest {

    @TempDir
    Path tempDir;

    @Test
    void recordJarEntryNameFiltersClassFilesAndExtractsMultiReleaseResources() {
        final Set<String> entries = new HashSet<>();
        ClasspathResourceIndex.recordJarEntryName(entries, "com/example/Foo.class");
        ClasspathResourceIndex.recordJarEntryName(entries, "/data/config/settings.json");
        ClasspathResourceIndex.recordJarEntryName(entries, "META-INF/versions/17/com/example/Bar.class");
        ClasspathResourceIndex.recordJarEntryName(entries, "META-INF/versions/17/shaders/blur.frag");

        assertFalse(entries.contains("com/example/Foo.class"));
        assertFalse(entries.contains("com/example/Bar.class"));
        assertTrue(entries.contains("data/config/settings.json"));
        assertTrue(entries.contains("META-INF/versions/17/shaders/blur.frag"));
        assertTrue(entries.contains("shaders/blur.frag"));
    }

    @Test
    void topSegmentAnySeparatorNormalizesDotPrefixAndCase() {
        assertEquals("data", ClasspathResourceIndex.topSegmentAnySeparator("./data/hulls/ship.ship"));
        assertEquals("graphics", ClasspathResourceIndex.topSegmentAnySeparator(".\\Graphics\\ui\\panel.png"));
        assertEquals("single.txt", ClasspathResourceIndex.topSegmentAnySeparator("Single.TXT"));
        assertEquals("", ClasspathResourceIndex.topSegmentAnySeparator(""));
    }

    @Test
    void buildSnapshotIndexesJarAndManifestClassPathDependencies() throws Exception {
        final Path depJar = tempDir.resolve("dep.jar");
        try (OutputStream out = Files.newOutputStream(depJar);
             JarOutputStream jos = new JarOutputStream(out)) {
            jos.putNextEntry(new JarEntry("assets/dep_shader.glsl"));
            jos.write("void main(){}".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("com/dep/Helper.class"));
            jos.write(new byte[] {1, 2, 3});
            jos.closeEntry();
        }

        final Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, "dep.jar");
        final Path mainJar = tempDir.resolve("main.jar");
        try (OutputStream out = Files.newOutputStream(mainJar);
             JarOutputStream jos = new JarOutputStream(out, manifest)) {
            jos.putNextEntry(new JarEntry("data/mod_config.json"));
            jos.write("{}".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }

        final ClasspathResourceIndex.Snapshot snapshot = ClasspathResourceIndex.buildSnapshot(
                getClass().getClassLoader(),
                null,
                List.of(mainJar.toUri().toURL()),
                1);

        assertFalse(snapshot.fallbackAll);
        assertTrue(snapshot.mayExist("data/mod_config.json"));
        assertTrue(snapshot.mayExist("assets/dep_shader.glsl"), "Manifest Class-Path 依赖归档中的非类资源必须被索引");
        assertFalse(snapshot.mayExist("data/hulls/missing.ship"));
        assertFalse(snapshot.mayExist("com/dep/Helper.class"));
    }

    @Test
    void buildSnapshotChecksDirectoryDirectlyAndSkipsCorruptJarWithoutFullFallback() throws Exception {
        final Path classesDir = tempDir.resolve("classes");
        Files.createDirectories(classesDir.resolve("shaders"));
        Files.writeString(classesDir.resolve("shaders/test.frag"), "ok", StandardCharsets.UTF_8);

        final Path corruptJar = tempDir.resolve("corrupt.jar");
        Files.writeString(corruptJar, "not-a-valid-zip", StandardCharsets.UTF_8);

        final ClasspathResourceIndex.Snapshot snapshot = ClasspathResourceIndex.buildSnapshot(
                getClass().getClassLoader(),
                null,
                List.of(classesDir.toUri().toURL(), corruptJar.toUri().toURL()),
                2);

        assertFalse(snapshot.fallbackAll, "单个损坏归档不应废止全部类路径索引");
        assertTrue(snapshot.mayExist("shaders/test.frag"));
        assertFalse(snapshot.mayExist("shaders/nonexistent.frag"), "目录精确文件检查不应放行不存在的同目录路径");
        assertFalse(snapshot.mayExist("data/hulls/missing.ship"));
    }

}

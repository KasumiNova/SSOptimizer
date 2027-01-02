package github.kasuminova.ssoptimizer.common.loading.resource;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResourceIndexDynamicProbeTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        ResourceIndex.clear();
    }

    private static String readUtf8(final @Nullable InputStream stream) throws IOException {
        assertNotNull(stream);
        try (InputStream in = stream) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void findsRuntimeCreatedFileAndRefreshesOverwrittenMetadata() throws IOException {
        final Path modRoot = Files.createDirectories(tempDir.resolve("mod-a"));
        final Path coreRoot = Files.createDirectories(tempDir.resolve("core"));
        Files.createDirectories(modRoot.resolve("cache"));
        Files.createDirectories(coreRoot.resolve("data"));
        Files.writeString(modRoot.resolve("cache/existing.png"), "old", StandardCharsets.UTF_8);
        Files.writeString(coreRoot.resolve("data/base.txt"), "base", StandardCharsets.UTF_8);

        final ResourceIndex.RouteTable table = ResourceIndex.buildRouteTable(
                List.of(
                        new ResourceIndex.RootDescriptor(0, modRoot.toString(), true),
                        new ResourceIndex.RootDescriptor(1, coreRoot.toString(), false)
                ),
                new int[0],
                2,
                1L
        );

        final Path newInExistingDir = modRoot.resolve("cache/runtime_normal.png");
        Files.writeString(newInExistingDir, "v1", StandardCharsets.UTF_8);
        assertEquals("v1", readUtf8(table.openFirst("cache/runtime_normal.png", true, null, null)));
        final File foundUpper = table.findFirstFile("CACHE/RUNTIME_NORMAL.PNG", true, null);
        assertNotNull(foundUpper);
        assertEquals(newInExistingDir.toFile().getAbsolutePath(), foundUpper.getAbsolutePath());
        final ResourceIndex.FileMetadata meta1 = table.findFirstFileMetadata("cache/runtime_normal.png");
        assertNotNull(meta1);
        assertEquals(2L, meta1.sizeBytes());

        Files.writeString(newInExistingDir, "updated-v2-payload", StandardCharsets.UTF_8);
        final ResourceIndex.FileMetadata meta2 = table.findFirstFileMetadata("cache/runtime_normal.png");
        assertNotNull(meta2);
        assertEquals("updated-v2-payload".length(), meta2.sizeBytes());
        assertEquals("updated-v2-payload", readUtf8(table.openFirst("cache/runtime_normal.png", true, null, null)));

        final Path newDirFile = modRoot.resolve("generated/sub/new_tex.png");
        Files.createDirectories(newDirFile.getParent());
        Files.writeString(newDirFile, "generated-bytes", StandardCharsets.UTF_8);
        assertEquals("generated-bytes", readUtf8(table.openFirst("generated/sub/new_tex.png", true, null, null)));
        assertNotNull(table.findFirstFile("generated/sub/new_tex.png", true, null));
    }

    @Test
    void preservesSpecIndexPriorityWhenHighPriorityRootCreatesParentDirAtRuntime() throws IOException {
        final Path highMod = Files.createDirectories(tempDir.resolve("mod-high"));
        final Path lowMod = Files.createDirectories(tempDir.resolve("mod-low"));
        Files.createDirectories(lowMod.resolve("cache"));
        Files.writeString(lowMod.resolve("cache/existing.png"), "existing", StandardCharsets.UTF_8);

        final ResourceIndex.RouteTable table = ResourceIndex.buildRouteTable(
                List.of(
                        new ResourceIndex.RootDescriptor(0, highMod.toString(), true),
                        new ResourceIndex.RootDescriptor(1, lowMod.toString(), true)
                ),
                new int[0],
                2,
                1L
        );

        Files.createDirectories(highMod.resolve("cache"));
        Files.writeString(highMod.resolve("cache/shared.png"), "from-high", StandardCharsets.UTF_8);
        Files.writeString(lowMod.resolve("cache/shared.png"), "from-low", StandardCharsets.UTF_8);

        assertEquals("from-high", readUtf8(table.openFirst("cache/shared.png", true, null, null)));
    }

    @Test
    void respectsFiltersRejectsTraversalAndEvictsDeletedDynamicEntries() throws IOException {
        final Path parent = Files.createDirectories(tempDir.resolve("workspace"));
        Files.writeString(parent.resolve("outside.txt"), "secret", StandardCharsets.UTF_8);

        final Path modRoot = Files.createDirectories(parent.resolve("mod-excluded"));
        final Path coreRoot = Files.createDirectories(parent.resolve("core"));
        Files.createDirectories(modRoot.resolve("cache"));
        Files.createDirectories(coreRoot.resolve("cache"));

        final ResourceIndex.RouteTable table = ResourceIndex.buildRouteTable(
                List.of(
                        new ResourceIndex.RootDescriptor(0, modRoot.toString(), true),
                        new ResourceIndex.RootDescriptor(1, coreRoot.toString(), false)
                ),
                new int[0],
                2,
                1L
        );

        final Path modFile = modRoot.resolve("cache/item.png");
        final Path coreFile = coreRoot.resolve("cache/item.png");
        Files.writeString(modFile, "from-mod", StandardCharsets.UTF_8);
        Files.writeString(coreFile, "from-core", StandardCharsets.UTF_8);

        assertEquals("from-core", readUtf8(table.openFirst("cache/item.png", false, null, null)));
        assertEquals("from-core", readUtf8(table.openFirst("cache/item.png", true, "core", null)));
        assertEquals("from-mod", readUtf8(table.openFirst("cache/item.png", true, null, null)));
        assertTrue(ResourceIndex.existsDirectory(modRoot.toString(), "cache/item.png"));
        assertNotNull(ResourceIndex.statDirectory(modRoot.toString(), "cache/item.png"));

        assertNull(table.openFirst("../outside.txt", true, null, null));
        assertNull(table.openFirst("a/../../outside.txt", true, null, null));
        assertNull(table.findFirstFile("..\\outside.txt", true, null));

        Files.delete(modFile);
        assertFalse(ResourceIndex.existsDirectory(modRoot.toString(), "cache/item.png"));
        assertNull(ResourceIndex.statDirectory(modRoot.toString(), "cache/item.png"));

        final File afterDelete = table.findFirstFile("cache/item.png", true, null);
        assertNotNull(afterDelete);
        assertEquals(coreFile.toFile().getAbsolutePath(), afterDelete.getAbsolutePath());
        assertEquals("from-core", readUtf8(table.openFirst("cache/item.png", true, null, null)));

        Files.delete(coreFile);
        assertNull(table.openFirst("cache/item.png", true, null, null));
        assertNull(table.findFirstFileMetadata("cache/item.png"));
    }

    @Test
    void listsFilesAndSubdirectoriesAcrossMixedCaseDirectoryNames() throws IOException {
        final Path mixedMod = Files.createDirectories(tempDir.resolve("mod-mixed"));
        final Path lowerMod = Files.createDirectories(tempDir.resolve("mod-lower"));

        Files.createDirectories(mixedMod.resolve("Data/hulls/skins/CustomPack"));
        Files.createDirectories(lowerMod.resolve("data/hulls"));
        Files.writeString(mixedMod.resolve("Data/hulls/expsp_asdf1_frig.ship"), "{\"hullId\":\"expsp_asdf1_frig\"}", StandardCharsets.UTF_8);
        Files.writeString(mixedMod.resolve("Data/hulls/shared.ship"), "from-mixed", StandardCharsets.UTF_8);
        Files.writeString(mixedMod.resolve("Data/hulls/skins/CustomPack/demo.skin"), "skin-data", StandardCharsets.UTF_8);
        Files.writeString(lowerMod.resolve("data/hulls/shared.ship"), "from-lower", StandardCharsets.UTF_8);
        Files.writeString(lowerMod.resolve("data/hulls/base_only.ship"), "from-base", StandardCharsets.UTF_8);

        final ResourceIndex.RouteTable table = ResourceIndex.buildRouteTable(
                List.of(
                        new ResourceIndex.RootDescriptor(0, mixedMod.toString(), true),
                        new ResourceIndex.RootDescriptor(1, lowerMod.toString(), false)
                ),
                new int[0],
                2,
                1L
        );

        final List<String> relativeHulls = table.getPathsInDir("data/hulls", ".ship", true, null);
        assertEquals(3, relativeHulls.size());
        assertTrue(relativeHulls.stream().anyMatch(p -> p.endsWith("expsp_asdf1_frig.ship")));
        assertTrue(relativeHulls.stream().anyMatch(p -> p.endsWith("shared.ship")));
        assertTrue(relativeHulls.stream().anyMatch(p -> p.endsWith("base_only.ship")));
        for (final String path : relativeHulls) {
            try (InputStream in = table.openFirst(path, true, null, null)) {
                assertNotNull(in);
            }
        }

        final List<String> upperQueryHulls = table.getPathsInDir("DATA/HULLS", ".ship", true, null);
        assertEquals(3, upperQueryHulls.size());

        final List<String> absoluteHulls = table.getPathsInDir("data/hulls", ".ship", false, null);
        assertEquals(4, absoluteHulls.size());

        final List<String> skinDirs = table.getSubdirectories("data/hulls/skins", null);
        assertEquals(List.of("data/hulls/skins/CustomPack"), skinDirs);

        final List<String> skins = table.getPathsInDir("data/hulls/skins/CustomPack", ".skin", true, null);
        assertEquals(1, skins.size());
        assertEquals("skin-data", readUtf8(table.openFirst(skins.get(0), true, null, null)));

        final List<ResourceIndex.Entry> directChildren = ResourceIndex.children(mixedMod.toFile(), "data/hulls");
        assertTrue(directChildren.stream().anyMatch(e -> e.relPath().endsWith("expsp_asdf1_frig.ship")));
    }

}

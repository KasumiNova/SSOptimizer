package github.kasuminova.ssoptimizer.common.loading.resource;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResourceIndexTest {

    private Path root;

    private final List<Path> extraRoots = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        root = Files.createTempDirectory("resource-index-test");
        Files.createDirectories(root.resolve("data/hulls/skins"));
        Files.createDirectories(root.resolve("data/variants"));
        Files.createDirectories(root.resolve("graphics/ships"));
        Files.writeString(root.resolve("data/hulls/onslaught.ship"), "{\"id\":\"onslaught\"}", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("data/hulls/skins/onslaught_xiv.skin"), "{\"id\":\"xiv\"}", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("data/variants/Mixed_Case.variant"), "{}", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("graphics/ships/big.png"), new String(new byte[2048], StandardCharsets.UTF_8));
    }

    @AfterEach
    void tearDown() throws IOException {
        ResourceIndex.clear();
        deleteRecursively(root);
        for (final Path extra : extraRoots) {
            deleteRecursively(extra);
        }
        extraRoots.clear();
    }

    private Path createExtraDir(final String prefix) throws IOException {
        final Path dir = Files.createTempDirectory(prefix);
        extraRoots.add(dir);
        return dir;
    }

    private static void deleteRecursively(final Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (final IOException e) {
                    throw new RuntimeException(e);
                }
            });
        }
    }

    private static String readUtf8(final @Nullable InputStream stream) throws IOException {
        assertNotNull(stream);
        try (InputStream in = stream) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void lookupResolvesExactAndNormalizedPaths() {
        assertTrue(ResourceIndex.exists(root.toFile(), "data/hulls/onslaught.ship"));
        assertTrue(ResourceIndex.exists(root.toFile(), "data\\hulls\\onslaught.ship"));
        assertTrue(ResourceIndex.exists(root.toFile(), "/data/hulls/onslaught.ship"));
        assertTrue(ResourceIndex.exists(root.toFile(), "data/hulls//onslaught.ship"));
        assertTrue(ResourceIndex.exists(root.toFile(), "data/hulls/skins/../onslaught.ship"));
        assertTrue(ResourceIndex.exists(root.toFile(), "data/../data/hulls/./onslaught.ship"));
        assertNotNull(ResourceIndex.file(root.toFile(), "data/variants/../variants/Mixed_Case.variant"));
        assertFalse(ResourceIndex.exists(root.toFile(), "../data/hulls/onslaught.ship"));
        assertFalse(ResourceIndex.exists(root.toFile(), "data/hulls/missing.ship"));
    }

    @Test
    void lookupFallsBackToCaseInsensitiveMatchAndIndexesMixedCaseOnly() {
        assertTrue(ResourceIndex.exists(root.toFile(), "data/variants/mixed_case.VARIANT"));
        assertNotNull(ResourceIndex.file(root.toFile(), "DATA/VARIANTS/Mixed_Case.variant"));
        assertTrue(ResourceIndex.exists(root.toFile(), "DATA/HULLS/ONSLAUGHT.SHIP"));
        assertEquals(1, ResourceIndex.lowercaseIndexSizeForTests(root.toFile()));
    }

    @Test
    void openServesIndexedContent() throws IOException {
        assertEquals("{\"id\":\"onslaught\"}",
                readUtf8(ResourceIndex.open(root.toFile(), "data/hulls/onslaught.ship")));
        assertNull(ResourceIndex.open(root.toFile(), "data/hulls/missing.ship"));
        assertNull(ResourceIndex.open(root.toFile(), "data/hulls"));
    }

    @Test
    void childrenAreSortedAndCoverDirectEntriesOnly() {
        final List<ResourceIndex.Entry> hulls = ResourceIndex.children(root.toFile(), "data/hulls");
        assertEquals(2, hulls.size());
        assertEquals("data/hulls/onslaught.ship", hulls.get(0).relPath());
        assertEquals("data/hulls/skins", hulls.get(1).relPath());
        assertTrue(hulls.get(1).directory());

        assertEquals(1, ResourceIndex.children(root.toFile(), "data/hulls/skins").size());
        assertTrue(ResourceIndex.children(root.toFile(), "data/missing").isEmpty());

        assertEquals(2, ResourceIndex.children(root.toFile(), "data/hulls/").size());
        assertEquals(2, ResourceIndex.children(root.toFile(), "/data/hulls/").size());
    }

    @Test
    void prefetchServesSmallDataFilesFromMemory() throws IOException {
        assertTrue(ResourceIndex.exists(root.toFile(), "data/hulls/onslaught.ship"));
        final long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            try (InputStream stream = ResourceIndex.open(root.toFile(), "data/hulls/onslaught.ship")) {
                if (stream instanceof ByteArrayInputStream) {
                    return;
                }
            }
            try {
                Thread.sleep(10L);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        assertEquals("{\"id\":\"onslaught\"}",
                readUtf8(ResourceIndex.open(root.toFile(), "data/hulls/onslaught.ship")));
    }

    @Test
    void releasePrefetchCacheDropsBufferedBytesWhilePreservingIndexLookups() throws IOException {
        assertTrue(ResourceIndex.exists(root.toFile(), "data/hulls/onslaught.ship"));
        final long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline && ResourceIndex.prefetchedBytesForTests() == 0L) {
            try {
                Thread.sleep(10L);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        assertTrue(ResourceIndex.prefetchedBytesForTests() > 0L);

        ResourceIndex.releasePrefetchCache();
        assertEquals(0L, ResourceIndex.prefetchedBytesForTests());

        try (InputStream stream = ResourceIndex.open(root.toFile(), "data/hulls/onslaught.ship")) {
            assertNotNull(stream);
            assertFalse(stream instanceof ByteArrayInputStream);
            assertEquals("{\"id\":\"onslaught\"}",
                    new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertTrue(ResourceIndex.exists(root.toFile(), "data/variants/mixed_case.VARIANT"));
    }

    @Test
    void routeTableMergesRootsWithPriorityAndCompactSingleVsMultiHitStorage() throws IOException {
        final Path modHigh = createExtraDir("mod-high");
        final Path modLow = createExtraDir("mod-low");
        final Path core = createExtraDir("core-dir");

        Files.createDirectories(modHigh.resolve("data/config"));
        Files.createDirectories(modLow.resolve("data/config"));
        Files.createDirectories(core.resolve("data/config"));

        Files.writeString(modHigh.resolve("data/config/shared.json"), "modHigh", StandardCharsets.UTF_8);
        Files.writeString(modHigh.resolve("data/config/only_high.json"), "onlyHigh", StandardCharsets.UTF_8);
        Files.writeString(modLow.resolve("data/config/shared.json"), "modLow", StandardCharsets.UTF_8);
        Files.writeString(modLow.resolve("data/config/mod_override_core.json"), "modLowCore", StandardCharsets.UTF_8);
        Files.writeString(core.resolve("data/config/shared.json"), "core", StandardCharsets.UTF_8);
        Files.writeString(core.resolve("data/config/mod_override_core.json"), "coreBase", StandardCharsets.UTF_8);
        Files.writeString(core.resolve("data/config/only_core.json"), "onlyCore", StandardCharsets.UTF_8);

        final List<ResourceIndex.RootDescriptor> descriptors = List.of(
                new ResourceIndex.RootDescriptor(0, modHigh.toString(), true),
                new ResourceIndex.RootDescriptor(1, modLow.toString(), true),
                new ResourceIndex.RootDescriptor(2, core.toString(), false)
        );
        final ResourceIndex.RouteTable table = ResourceIndex.buildRouteTable(descriptors, new int[0], 3, 1L);

        assertEquals("modHigh", readUtf8(table.openFirst("data/config/shared.json", true, null, null)));
        assertEquals("modLowCore", readUtf8(table.openFirst("data/config/mod_override_core.json", true, null, null)));
        assertEquals("onlyHigh", readUtf8(table.openFirst("data/config/only_high.json", true, null, null)));
        assertEquals("onlyCore", readUtf8(table.openFirst("data/config/only_core.json", true, null, null)));

        assertEquals(2, table.singleHitRouteCountForTests());
        assertEquals(4, table.multiHitRouteCountForTests());
        assertEquals(6, table.indexedRouteCountForTests());

        final List<String> allShared = new ArrayList<>();
        final List<Integer> allSpecIndices = new ArrayList<>();
        table.openAll("data/config/shared.json", (specIndex, stream) -> {
            allSpecIndices.add(specIndex);
            try {
                allShared.add(readUtf8(stream));
            } catch (final IOException e) {
                throw new RuntimeException(e);
            }
        }, null);
        assertEquals(List.of(0, 1, 2), allSpecIndices);
        assertEquals(List.of("modHigh", "modLow", "core"), allShared);

        final File winner = table.findFirstFile("data/config/shared.json", true, null);
        assertNotNull(winner);
        assertEquals(modHigh.resolve("data/config/shared.json").toFile().getAbsolutePath(), winner.getAbsolutePath());
        assertEquals(modHigh.getFileName().toString(), table.findFirstRootFolderName("data/config/shared.json", null));
    }

    @Test
    void routeTableRespectsCaseInsensitivePriorityAcrossRoots() throws IOException {
        final Path modMixed = createExtraDir("mod-mixed");
        final Path modLower = createExtraDir("mod-lower");

        Files.createDirectories(modMixed.resolve("data/hulls"));
        Files.createDirectories(modLower.resolve("data/hulls"));
        Files.writeString(modMixed.resolve("data/hulls/My_Ship.ship"), "mixedHigh", StandardCharsets.UTF_8);
        Files.writeString(modLower.resolve("data/hulls/my_ship.ship"), "lowerLow", StandardCharsets.UTF_8);

        final ResourceIndex.RouteTable table = ResourceIndex.buildRouteTable(List.of(
                new ResourceIndex.RootDescriptor(0, modMixed.toString(), true),
                new ResourceIndex.RootDescriptor(1, modLower.toString(), true)
        ), new int[0], 2, 1L);

        assertEquals("mixedHigh", readUtf8(table.openFirst("data/hulls/my_ship.ship", true, null, null)));
        assertEquals("mixedHigh", readUtf8(table.openFirst("DATA/HULLS/MY_SHIP.SHIP", true, null, null)));
        assertEquals("mixedHigh", readUtf8(table.openFirst("data/hulls/My_Ship.ship", true, null, null)));

        final List<String> allMatches = new ArrayList<>();
        table.openAll("data/hulls/my_ship.ship", (specIndex, stream) -> {
            try {
                allMatches.add(readUtf8(stream));
            } catch (final IOException e) {
                throw new RuntimeException(e);
            }
        }, null);
        assertEquals(List.of("mixedHigh", "lowerLow"), allMatches);
    }

    @Test
    void routeTableEnforcesWithoutModsAndLocationFilterSemantics() throws IOException {
        final Path base = createExtraDir("filter-suite");
        final Path modAlpha = base.resolve("mods/mod_alpha");
        final Path modBeta = base.resolve("mods/mod_beta");
        final Path coreDir = base.resolve("core");

        Files.createDirectories(modAlpha.resolve("data/config"));
        Files.createDirectories(modBeta.resolve("data/config"));
        Files.createDirectories(coreDir.resolve("data/config"));

        Files.writeString(modAlpha.resolve("data/config/settings.json"), "alpha", StandardCharsets.UTF_8);
        Files.writeString(modBeta.resolve("data/config/settings.json"), "beta", StandardCharsets.UTF_8);
        Files.writeString(coreDir.resolve("data/config/settings.json"), "core", StandardCharsets.UTF_8);
        Files.writeString(modAlpha.resolve("data/config/mod_only.json"), "alphaOnly", StandardCharsets.UTF_8);

        final ResourceIndex.RouteFallback fallback = new StubFallback() {

            @Override
            public @Nullable InputStream open(final int specIndex,
                                              final String path,
                                              final boolean includeExcluded,
                                              final @Nullable String locationFilter) {
                if (specIndex == 3 && locationFilter == null) {
                    return new ByteArrayInputStream("cwdFallback".getBytes(StandardCharsets.UTF_8));
                }
                return null;
            }

        };

        final ResourceIndex.RouteTable table = ResourceIndex.buildRouteTable(List.of(
                new ResourceIndex.RootDescriptor(0, modAlpha.toString(), true),
                new ResourceIndex.RootDescriptor(1, modBeta.toString(), true),
                new ResourceIndex.RootDescriptor(2, coreDir.toString(), false)
        ), new int[] {3}, 4, 1L);

        assertEquals("core", readUtf8(table.openFirst("data/config/settings.json", false, null, fallback)));
        assertEquals("cwdFallback", readUtf8(table.openFirst("data/config/mod_only.json", false, null, fallback)));
        final File settingsFile = table.findFirstFile("data/config/settings.json", false, null);
        assertNotNull(settingsFile);
        assertEquals(coreDir.resolve("data/config/settings.json").toFile().getAbsolutePath(),
                settingsFile.getAbsolutePath());
        assertNull(table.findFirstFile("data/config/mod_only.json", false, null));

        assertEquals("beta", readUtf8(table.openFirst("data/config/settings.json", true, "mod_beta", fallback)));
        assertEquals("core", readUtf8(table.openFirst("data/config/settings.json", true, "core", fallback)));
        assertNull(table.openFirst("data/config/mod_only.json", true, "mod_beta", fallback));
        assertNull(table.openFirst("data/config/settings.json", false, "mod_beta", fallback));
    }

    @Test
    void routeTableInterleavesNonIndexedFallbackAndDeduplicatesNonDirStreams() throws IOException {
        final Path modHigh = createExtraDir("interleave-high");
        final Path modLow = createExtraDir("interleave-low");
        final Path resDir = createExtraDir("interleave-res-parent").resolve("res");
        Files.createDirectories(modHigh.resolve("data"));
        Files.createDirectories(modLow.resolve("data"));
        Files.createDirectories(resDir.resolve("data"));

        Files.writeString(modHigh.resolve("data/a.txt"), "modHigh", StandardCharsets.UTF_8);
        Files.writeString(modLow.resolve("data/a.txt"), "modLow", StandardCharsets.UTF_8);
        Files.writeString(modLow.resolve("data/b.txt"), "modLowB", StandardCharsets.UTF_8);
        Files.writeString(resDir.resolve("data/res_only.txt"), "resOnly", StandardCharsets.UTF_8);

        final ResourceIndex.RouteFallback fallback = new StubFallback() {

            @Override
            public @Nullable InputStream open(final int specIndex,
                                              final String path,
                                              final boolean includeExcluded,
                                              final @Nullable String locationFilter) {
                if (specIndex == 1 && ("data/a.txt".equals(path) || "data/b.txt".equals(path))) {
                    return new ByteArrayInputStream(("cwd:" + path).getBytes(StandardCharsets.UTF_8));
                }
                if (specIndex == 3 && ("data/a.txt".equals(path) || "data/cp.txt".equals(path))) {
                    return new ByteArrayInputStream(("cp:" + path).getBytes(StandardCharsets.UTF_8));
                }
                return null;
            }

            @Override
            public boolean isNonDirectory(final int specIndex) {
                return specIndex == 1 || specIndex == 3;
            }

        };

        final ResourceIndex.RouteTable table = ResourceIndex.buildRouteTable(List.of(
                new ResourceIndex.RootDescriptor(0, modHigh.toString(), true),
                new ResourceIndex.RootDescriptor(2, modLow.toString(), true),
                new ResourceIndex.RootDescriptor(4, resDir.toString(), false)
        ), new int[] {1, 3}, 5, 1L);

        assertEquals("cwd:data/b.txt", readUtf8(table.openFirst("data/b.txt", true, null, fallback)));
        assertEquals("modHigh", readUtf8(table.openFirst("data/a.txt", true, null, fallback)));
        assertEquals("cp:data/cp.txt", readUtf8(table.openFirst("data/cp.txt", true, null, fallback)));

        final List<Integer> indices = new ArrayList<>();
        final List<String> payloads = new ArrayList<>();
        table.openAll("data/a.txt", (specIndex, stream) -> {
            indices.add(specIndex);
            try {
                payloads.add(readUtf8(stream));
            } catch (final IOException e) {
                throw new RuntimeException(e);
            }
        }, fallback);
        assertEquals(List.of(0, 1, 2), indices);
        assertEquals(List.of("modHigh", "cwd:data/a.txt", "modLow"), payloads);

        assertNull(table.findFirstRootFolderName("data/res_only.txt", fallback));
        assertEquals(modLow.getFileName().toString(), table.findFirstRootFolderName("data/b.txt", fallback));
    }

    @Test
    void routeTableDirectoryListingMergesAndDeduplicatesInPriorityOrder() throws IOException {
        final Path modHigh = createExtraDir("dir-high");
        final Path modLow = createExtraDir("dir-low");

        Files.createDirectories(modHigh.resolve("data/ships/sub_a"));
        Files.createDirectories(modHigh.resolve("data/ships/.hidden"));
        Files.createDirectories(modLow.resolve("data/ships/sub_a"));
        Files.createDirectories(modLow.resolve("data/ships/sub_b"));

        Files.writeString(modHigh.resolve("data/ships/a.ship"), "highA", StandardCharsets.UTF_8);
        Files.writeString(modLow.resolve("data/ships/a.ship"), "lowA", StandardCharsets.UTF_8);
        Files.writeString(modLow.resolve("data/ships/b.ship"), "lowB", StandardCharsets.UTF_8);
        Files.writeString(modLow.resolve("data/ships/ignore.txt"), "txt", StandardCharsets.UTF_8);

        final ResourceIndex.RouteTable table = ResourceIndex.buildRouteTable(List.of(
                new ResourceIndex.RootDescriptor(0, modHigh.toString(), true),
                new ResourceIndex.RootDescriptor(1, modLow.toString(), true)
        ), new int[0], 2, 1L);

        final List<String> relative = table.getPathsInDir("data/ships", ".ship", true, null);
        assertEquals(List.of("data/ships/a.ship", "data/ships/b.ship"), relative);

        final List<String> absolute = table.getPathsInDir("data/ships", ".ship", false, null);
        assertEquals(List.of(
                modHigh.resolve("data/ships/a.ship").toFile().getAbsolutePath(),
                modLow.resolve("data/ships/a.ship").toFile().getAbsolutePath(),
                modLow.resolve("data/ships/b.ship").toFile().getAbsolutePath()
        ), absolute);

        final List<String> subdirs = table.getSubdirectories("data/ships", null);
        assertEquals(List.of("data/ships/sub_a", "data/ships/sub_b"), subdirs);
    }

    @Test
    void trackedListMutationsAndClearInvalidateRouteTable() throws IOException {
        final Path rootA = createExtraDir("ver-a");
        final Path rootB = createExtraDir("ver-b");
        Files.createDirectories(rootA.resolve("data"));
        Files.createDirectories(rootB.resolve("data"));
        Files.writeString(rootA.resolve("data/v.txt"), "A", StandardCharsets.UTF_8);
        Files.writeString(rootB.resolve("data/v.txt"), "B", StandardCharsets.UTF_8);

        final ResourceIndex.TrackedList<Path> specs = new ResourceIndex.TrackedList<>(List.of(rootA));
        final long v1 = specs.version();
        final ResourceIndex.RouteTable t1 = ResourceIndex.buildRouteTable(
                List.of(new ResourceIndex.RootDescriptor(0, rootA.toString(), false)),
                new int[0], specs.size(), v1);
        assertTrue(t1.isCurrent(v1, specs.size()));
        assertEquals("A", readUtf8(t1.openFirst("data/v.txt", true, null, null)));

        specs.add(0, rootB);
        final long v2 = specs.version();
        assertNotEquals(v1, v2);
        assertFalse(t1.isCurrent(v2, specs.size()));

        final ResourceIndex.RouteTable t2 = ResourceIndex.buildRouteTable(List.of(
                new ResourceIndex.RootDescriptor(0, rootB.toString(), true),
                new ResourceIndex.RootDescriptor(1, rootA.toString(), false)
        ), new int[0], specs.size(), v2);
        assertTrue(t2.isCurrent(v2, specs.size()));
        assertEquals("B", readUtf8(t2.openFirst("data/v.txt", true, null, null)));

        specs.set(0, rootA);
        final long v3 = specs.version();
        assertNotEquals(v2, v3);
        assertFalse(t2.isCurrent(v3, specs.size()));

        final ResourceIndex.RouteTable t3 = ResourceIndex.buildRouteTable(
                List.of(new ResourceIndex.RootDescriptor(0, rootA.toString(), false)),
                new int[0], 1, v3);
        assertTrue(t3.isCurrent(v3, 1));
        ResourceIndex.clear();
        assertFalse(t3.isCurrent(v3, 1));
    }

    @Test
    void routeTableFindFirstFileMetadataRespectsPriorityAndNonIndexedGuard(@TempDir final Path tempDir) throws Exception {
        final Path modRoot = Files.createDirectory(tempDir.resolve("mod"));
        final Path coreRoot = Files.createDirectory(tempDir.resolve("core"));
        final Path modFile = modRoot.resolve("graphics/ships/hull.png");
        final Path coreFile = coreRoot.resolve("graphics/ships/hull.png");
        Files.createDirectories(modFile.getParent());
        Files.createDirectories(coreFile.getParent());
        Files.write(modFile, new byte[] {1, 2, 3, 4, 5});
        Files.write(coreFile, new byte[] {9, 8});

        final ResourceIndex.RouteTable table = ResourceIndex.buildRouteTable(
                List.of(
                        new ResourceIndex.RootDescriptor(0, modRoot.toString(), true),
                        new ResourceIndex.RootDescriptor(1, coreRoot.toString(), false)
                ),
                new int[] {2},
                3,
                1L
        );

        final ResourceIndex.FileMetadata hit = table.findFirstFileMetadata("graphics/ships/hull.png");
        assertNotNull(hit);
        assertEquals(modFile.toAbsolutePath().normalize().toString(), hit.normalizedAbsolutePath());
        assertEquals(5L, hit.sizeBytes());
        assertNull(table.findFirstFileMetadata("graphics/ships"));

        final ResourceIndex.RouteTable guarded = ResourceIndex.buildRouteTable(
                List.of(new ResourceIndex.RootDescriptor(1, coreRoot.toString(), false)),
                new int[] {0},
                2,
                2L
        );
        assertNull(guarded.findFirstFileMetadata("graphics/ships/hull.png"));
    }

    private static class StubFallback implements ResourceIndex.RouteFallback {

        @Override
        public @Nullable InputStream open(final int specIndex,
                                          final String path,
                                          final boolean includeExcluded,
                                          final @Nullable String locationFilter) {
            return null;
        }

        @Override
        public boolean isNonDirectory(final int specIndex) {
            return false;
        }

        @Override
        public @Nullable File findFile(final int specIndex, final String path, final boolean includeExcluded) {
            return null;
        }

        @Override
        public long findLastModified(final int specIndex, final String path, final boolean includeExcluded) {
            return 0L;
        }

        @Override
        public @Nullable String findRootFolderName(final int specIndex, final String path) {
            return null;
        }

        @Override
        public boolean isAbsoluteAndCwd(final int specIndex) {
            return false;
        }

        @Override
        public @Nullable String directoryRootPath(final int specIndex) {
            return null;
        }

        @Override
        public List<ResourceIndex.Entry> listChildren(final int specIndex, final String dir) {
            return List.of();
        }

    }

}

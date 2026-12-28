package github.kasuminova.ssoptimizer.common.loading.resource;

import com.fs.util.ResourceLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ResourceLoaderSnapshotTest {

    @AfterEach
    void tearDown() {
        ResourceIndex.clear();
    }

    @Test
    void trackedListAdvancesStableVersionAcrossAllMutationKinds() {
        final ResourceIndex.TrackedList<String> list = new ResourceIndex.TrackedList<>(List.of("a", "b", "c", "d"));
        long prev = list.version();
        assertTrue(ResourceIndex.TrackedList.isStableVersion(prev));

        list.add("e");
        prev = assertVersionAdvanced(list, prev);

        list.set(1, "b2");
        prev = assertVersionAdvanced(list, prev);

        list.sort(Comparator.reverseOrder());
        prev = assertVersionAdvanced(list, prev);

        list.replaceAll(String::toUpperCase);
        prev = assertVersionAdvanced(list, prev);

        list.removeFirst();
        prev = assertVersionAdvanced(list, prev);

        list.removeLast();
        prev = assertVersionAdvanced(list, prev);

        final List<String> sub = list.subList(0, 2);
        sub.set(0, "SUB");
        prev = assertVersionAdvanced(list, prev);

        final Iterator<String> it = list.iterator();
        assertTrue(it.hasNext());
        it.next();
        it.remove();
        prev = assertVersionAdvanced(list, prev);

        list.removeIf("D"::equals);
        prev = assertVersionAdvanced(list, prev);

        list.clear();
        assertVersionAdvanced(list, prev);
    }

    @Test
    void snapshotRemainsIsolatedFromSubsequentLiveListMutations(@TempDir final Path tempDir) throws Exception {
        final Path modRoot = Files.createDirectory(tempDir.resolve("mod_a"));
        final Path coreRoot = Files.createDirectory(tempDir.resolve("core"));
        final Path absFile = tempDir.resolve("external.txt");
        Files.createDirectories(modRoot.resolve("data"));
        Files.createDirectories(coreRoot.resolve("data"));
        Files.writeString(modRoot.resolve("data/item.txt"), "mod_v1", StandardCharsets.UTF_8);
        Files.writeString(coreRoot.resolve("data/item.txt"), "core_v1", StandardCharsets.UTF_8);
        Files.writeString(absFile, "abs_v1", StandardCharsets.UTF_8);

        final ResourceLoader.ResourceSpec modSpec =
                new ResourceLoader.ResourceSpec(ResourceLoader.ResourceType.DIRECTORY, modRoot.toString());
        modSpec.excluded = true;
        final ResourceLoader.ResourceSpec coreSpec =
                new ResourceLoader.ResourceSpec(ResourceLoader.ResourceType.DIRECTORY, coreRoot.toString());
        final ResourceLoader.ResourceSpec absSpec =
                new ResourceLoader.ResourceSpec(ResourceLoader.ResourceType.ABSOLUTE_AND_CWD, null);
        final ResourceLoader.ResourceSpec cpSpec =
                new ResourceLoader.ResourceSpec(ResourceLoader.ResourceType.CLASSPATH, null);

        final ResourceIndex.TrackedList<ResourceLoader.ResourceSpec> liveSpecs =
                new ResourceIndex.TrackedList<>(List.of(modSpec, coreSpec, absSpec, cpSpec));
        final long v1 = liveSpecs.version();
        final ResourceLoaderSnapshot snapV1 = ResourceLoaderSnapshot.build(
                liveSpecs, liveSpecs.toArray(new ResourceLoader.ResourceSpec[0]), v1);

        assertTrue(snapV1.isCurrentTracked(v1));

        liveSpecs.clear();
        modSpec.excluded = false;
        assertFalse(snapV1.isCurrentTracked(liveSpecs.version()));

        try (InputStream first = snapV1.routeTable().openFirst("data/item.txt", true, null, snapV1.fallback())) {
            assertNotNull(first);
            assertEquals("mod_v1", new String(first.readAllBytes(), StandardCharsets.UTF_8));
        }
        try (InputStream coreOnly = snapV1.routeTable().openFirst("data/item.txt", false, null, snapV1.fallback())) {
            assertNotNull(coreOnly);
            assertEquals("core_v1", new String(coreOnly.readAllBytes(), StandardCharsets.UTF_8));
        }
        try (InputStream absStream = snapV1.routeTable().openFirst(
                absFile.toAbsolutePath().toString(), true, null, snapV1.fallback())) {
            assertNotNull(absStream);
            assertEquals("abs_v1", new String(absStream.readAllBytes(), StandardCharsets.UTF_8));
        }

        final List<String> allContents = new ArrayList<>();
        snapV1.routeTable().openAll("data/item.txt", (specIndex, stream) -> {
            assertNotNull(snapV1.specAt(specIndex));
            try (stream) {
                allContents.add(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            } catch (final Exception e) {
                throw new RuntimeException(e);
            }
        }, snapV1.fallback());
        assertEquals(List.of("mod_v1", "core_v1"), allContents);

        ResourceIndex.clear();
        assertFalse(snapV1.isCurrentTracked(v1));
    }

    @Test
    void fallbackVersionDistinguishesOrderAndExcludedFlags() {
        final ResourceLoader.ResourceSpec specA =
                new ResourceLoader.ResourceSpec(ResourceLoader.ResourceType.DIRECTORY, "/a");
        final ResourceLoader.ResourceSpec specB =
                new ResourceLoader.ResourceSpec(ResourceLoader.ResourceType.DIRECTORY, "/b");

        final long h1 = ResourceLoaderSnapshot.computeFallbackVersion(List.of(specA, specB));
        final long h2 = ResourceLoaderSnapshot.computeFallbackVersion(List.of(specB, specA));
        assertNotEquals(h1, h2);

        specA.excluded = true;
        final long h3 = ResourceLoaderSnapshot.computeFallbackVersion(List.of(specA, specB));
        assertNotEquals(h1, h3);
    }

    private static long assertVersionAdvanced(final ResourceIndex.TrackedList<?> list, final long previous) {
        final long current = list.version();
        assertNotEquals(previous, current);
        assertTrue(ResourceIndex.TrackedList.isStableVersion(current));
        return current;
    }
}

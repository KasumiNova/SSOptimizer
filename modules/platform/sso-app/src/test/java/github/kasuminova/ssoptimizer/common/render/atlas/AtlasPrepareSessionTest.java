package github.kasuminova.ssoptimizer.common.render.atlas;

import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService.CompressedMipLevel;
import github.kasuminova.ssoptimizer.common.runtime.AtlasTextureCompressionService.CompressedPageData;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AtlasPrepareSessionTest {

    @Test
    void transitionsIdlePreparingReadyConsumedAndDisallowsDoubleStartOrConsume() {
        Map<String, String> paths = Map.of("ship_a.png", "h/a", "weapon_b.png", "w/b");
        Map<String, RawRgbaImage> sourceImages = Map.of(
                "ship_a.png", solidImage(4, 4, 0xFF112233),
                "weapon_b.png", solidImage(2, 2, 0x80AABBCC)
        );
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        AtlasPrepareSession session = new AtlasPrepareSession(
                paths,
                Set.of("excluded.png"),
                32,
                2,
                2,
                2,
                path -> {
                    entered.countDown();
                    awaitLatch(release);
                    return sourceImages.get(path);
                }
        );

        assertEquals(AtlasPrepareSession.State.IDLE, session.state());
        assertThrows(IllegalStateException.class, session::awaitPrepared);

        assertTrue(session.start());
        assertFalse(session.start());
        awaitLatch(entered);
        assertEquals(AtlasPrepareSession.State.PREPARING, session.state());

        release.countDown();
        AtlasPrepareSession.PreparedAtlas prepared = session.awaitPrepared();

        assertEquals(AtlasPrepareSession.State.CONSUMED, session.state());
        assertEquals(32, prepared.pageSize());
        assertEquals(2, prepared.decodedCount());
        assertEquals(paths.keySet(), prepared.preparedPaths());
        assertEquals(Set.of("excluded.png"), prepared.excludedPaths());
        assertEquals(1, prepared.packed().pages().size());

        ByteBuffer actual = prepared.takePagePixels(0);
        ByteBuffer expected = AtlasPagePixels.compose(
                prepared.packed().pages().get(0),
                new HashMap<>(sourceImages),
                32,
                2
        );
        assertBuffersEqual(expected, actual);

        assertThrows(IllegalStateException.class, () -> prepared.takePagePixels(0));
        assertThrows(IllegalStateException.class, session::awaitPrepared);
    }

    @Test
    void streamsMultiPageAtlasAcrossSlidingPrecomposeWindow() {
        // 每张图 8x8 + padding 2 -> 单元 12x12，页尺寸 16x16 时每页恰好仅能容纳 1 张图，产生 4 页。
        Map<String, String> paths = new LinkedHashMap<>();
        Map<String, RawRgbaImage> sourceImages = new HashMap<>();
        int[] colors = {0xFF102030, 0xFF405060, 0x80708090, 0xFFA0B0C0};
        for (int i = 0; i < colors.length; i++) {
            String path = "sprite_" + i + ".png";
            paths.put(path, "g/" + i);
            sourceImages.put(path, solidImage(8, 8, colors[i]));
        }

        AtlasPrepareSession session = new AtlasPrepareSession(
                paths,
                Set.of(),
                16,
                2,
                4,
                2,
                sourceImages::get
        );
        assertTrue(session.start());
        AtlasPrepareSession.PreparedAtlas prepared = session.awaitPrepared();
        List<AtlasPacker.Page> pages = prepared.packed().pages();
        assertEquals(4, pages.size());

        for (int i = 0; i < pages.size(); i++) {
            ByteBuffer actual = prepared.takePagePixels(i);
            ByteBuffer expected = AtlasPagePixels.compose(
                    pages.get(i),
                    new HashMap<>(sourceImages),
                    16,
                    2
            );
            assertBuffersEqual(expected, actual);
        }
    }

    @Test
    void cancelsInFlightPreparationAndRejectsAwait() {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch neverReleased = new CountDownLatch(1);

        AtlasPrepareSession session = new AtlasPrepareSession(
                Map.of("slow.png", "h/slow"),
                Set.of(),
                16,
                2,
                1,
                1,
                path -> {
                    entered.countDown();
                    try {
                        neverReleased.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return solidImage(4, 4, 0xFFFFFFFF);
                }
        );

        assertTrue(session.start());
        awaitLatch(entered);
        session.cancel();

        assertEquals(AtlasPrepareSession.State.CANCELLED, session.state());
        assertThrows(CancellationException.class, session::awaitPrepared);
    }

    @Test
    void marksFailedAndPropagatesLoaderException() {
        AtlasPrepareSession session = new AtlasPrepareSession(
                Map.of("bad.png", "h/bad"),
                Set.of(),
                16,
                2,
                1,
                1,
                path -> {
                    throw new IllegalArgumentException("corrupted image: " + path);
                }
        );

        assertTrue(session.start());
        RuntimeException thrown = assertThrows(RuntimeException.class, session::awaitPrepared);
        assertEquals(AtlasPrepareSession.State.FAILED, session.state());
        Throwable root = thrown;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        assertEquals("corrupted image: bad.png", root.getMessage());
    }

    @Test
    void producesEmptyPreparedResultWhenNoSpriteDecodes() {
        AtlasPrepareSession session = new AtlasPrepareSession(
                Map.of("missing.png", "h/missing"),
                Set.of(),
                16,
                2,
                2,
                2,
                path -> null
        );

        assertTrue(session.start());
        AtlasPrepareSession.PreparedAtlas prepared = session.awaitPrepared();
        assertEquals(AtlasPrepareSession.State.CONSUMED, session.state());
        assertEquals(0, prepared.decodedCount());
        assertTrue(prepared.packed().pages().isEmpty());
    }

    @Test
    void cachedCompressedPageSkipsPixelCompositionAndComputesStableHash() {
        Map<String, String> paths = Map.of("ship_a.png", "h/a", "weapon_b.png", "w/b");
        Map<String, RawRgbaImage> sourceImages = Map.of(
                "ship_a.png", solidImage(4, 4, 0xFF112233),
                "weapon_b.png", solidImage(4, 4, 0x80AABBCC)
        );
        Map<String, String> hashes = Map.of(
                "ship_a.png", "hash-ship-a",
                "weapon_b.png", "hash-weapon-b"
        );
        CompressedPageData cached = new CompressedPageData(
                0x8E8C, 32, 32, new byte[64], 16, List.of(new CompressedMipLevel(32, 32, 16, 48)));

        AtlasPrepareSession session = new AtlasPrepareSession(
                paths,
                Set.of(),
                32,
                4,
                4,
                2,
                2,
                sourceImages::get,
                hashes::get,
                (pageHash, pageSize) -> cached
        );
        assertTrue(session.start());
        AtlasPrepareSession.PreparedAtlas prepared = session.awaitPrepared();

        assertEquals(1, prepared.packed().pages().size());
        String pageHash = prepared.pageHash(0);
        assertTrue(pageHash != null && pageHash.length() == 64);
        assertEquals(cached, prepared.takeCachedCompressedPage(0));

        // 修改任一源哈希后页哈希必须变化，确保缓存自动失效。
        String changedHash = AtlasPrepareSession.computePageHash(
                prepared.packed().pages().get(0),
                32,
                4,
                4,
                path -> "ship_a.png".equals(path) ? "hash-ship-a-v2" : hashes.get(path));
        assertTrue(changedHash != null && !changedHash.equals(pageHash));
    }

    private static RawRgbaImage solidImage(int width, int height, int argb) {
        int[] pixels = new int[width * height];
        java.util.Arrays.fill(pixels, argb);
        return RawRgbaImage.fromArgb(width, height, pixels);
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "timed out waiting for latch");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted waiting for latch", e);
        }
    }

    private static void assertBuffersEqual(ByteBuffer expected, ByteBuffer actual) {
        assertEquals(expected.capacity(), actual.capacity());
        for (int i = 0; i < expected.capacity(); i++) {
            assertEquals(expected.get(i), actual.get(i), "字节偏移 " + i);
        }
    }
}

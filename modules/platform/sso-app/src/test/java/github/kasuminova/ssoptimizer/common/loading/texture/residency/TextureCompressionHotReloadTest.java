package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import com.fs.graphics.TextureObject;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.CompressedTextureCache;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.NativeTextureCompressor;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class TextureCompressionHotReloadTest {
    @Test
    void marksMatchingResidentEntryWithUpgradeKey() {
        final TextureObject texture = new TextureObject(3553, -1, "graphics/ships/hotreload_a.png");
        LazyTextureManager.trackResidentTextureForTests(texture, "graphics/ships/hotreload_a.png");

        final int queueBefore = LazyTextureManager.pendingCompressionUpgradeCountForTests();
        final CompressedTextureCache.Key key = new CompressedTextureCache.Key(
                "test-hash", 64, 64, true, TextureCompressionSupport.Format.BC7, NativeTextureCompressor.QUALITY_NORMAL);
        LazyTextureManager.noteCompressedTextureAvailable("graphics/ships/hotreload_a.png", key);

        assertSame(key, LazyTextureManager.compressedUpgradeKeyForTests(texture));
        assertEquals(queueBefore + 1, LazyTextureManager.pendingCompressionUpgradeCountForTests(),
                "标记升级键的同时应入待升级队列（主动重传不依赖再次绑定）");
    }

    @Test
    void duplicateNotificationDoesNotDoubleEnqueue() {
        final TextureObject texture = new TextureObject(3553, -1, "graphics/ships/hotreload_dup.png");
        LazyTextureManager.trackResidentTextureForTests(texture, "graphics/ships/hotreload_dup.png");

        final int queueBefore = LazyTextureManager.pendingCompressionUpgradeCountForTests();
        final CompressedTextureCache.Key key = new CompressedTextureCache.Key(
                "test-hash", 64, 64, true, TextureCompressionSupport.Format.BC7, NativeTextureCompressor.QUALITY_NORMAL);
        LazyTextureManager.noteCompressedTextureAvailable("graphics/ships/hotreload_dup.png", key);
        LazyTextureManager.noteCompressedTextureAvailable("graphics/ships/hotreload_dup.png", key);

        assertEquals(queueBefore + 1, LazyTextureManager.pendingCompressionUpgradeCountForTests(),
                "重复通知不得产生重复队列项");
    }

    @Test
    void ignoresSourceHashMismatch() {
        final TextureObject texture = new TextureObject(3553, -1, "graphics/ships/hotreload_b.png");
        LazyTextureManager.trackResidentTextureForTests(texture, "graphics/ships/hotreload_b.png");

        final int queueBefore = LazyTextureManager.pendingCompressionUpgradeCountForTests();
        LazyTextureManager.noteCompressedTextureAvailable("graphics/ships/hotreload_b.png",
                new CompressedTextureCache.Key("other-hash", 64, 64, true,
                        TextureCompressionSupport.Format.BC7, NativeTextureCompressor.QUALITY_NORMAL));

        assertNull(LazyTextureManager.compressedUpgradeKeyForTests(texture));
        assertEquals(queueBefore, LazyTextureManager.pendingCompressionUpgradeCountForTests());
    }

    @Test
    void ignoresResourcePathMismatch() {
        final TextureObject texture = new TextureObject(3553, -1, "graphics/ships/hotreload_c.png");
        LazyTextureManager.trackResidentTextureForTests(texture, "graphics/ships/hotreload_c.png");

        final int queueBefore = LazyTextureManager.pendingCompressionUpgradeCountForTests();
        LazyTextureManager.noteCompressedTextureAvailable("graphics/ships/unrelated.png",
                new CompressedTextureCache.Key("test-hash", 64, 64, true,
                        TextureCompressionSupport.Format.BC7, NativeTextureCompressor.QUALITY_NORMAL));

        assertNull(LazyTextureManager.compressedUpgradeKeyForTests(texture));
        assertEquals(queueBefore, LazyTextureManager.pendingCompressionUpgradeCountForTests());
    }

    @Test
    void normalizesLeadingSlashWhenMatching() {
        final TextureObject texture = new TextureObject(3553, -1, "graphics/ships/hotreload_e.png");
        LazyTextureManager.trackResidentTextureForTests(texture, "graphics/ships/hotreload_e.png");

        final CompressedTextureCache.Key key = new CompressedTextureCache.Key(
                "test-hash", 64, 64, false, TextureCompressionSupport.Format.BC7, NativeTextureCompressor.QUALITY_NORMAL);
        LazyTextureManager.noteCompressedTextureAvailable("/graphics/ships/hotreload_e.png", key);

        assertEquals(key, LazyTextureManager.compressedUpgradeKeyForTests(texture));
    }

    @Test
    void skipsUpgradeAfterExternalReplacement() {
        final TextureObject texture = new TextureObject(3553, -1, "graphics/portraits/replaced_a.png");
        LazyTextureManager.trackResidentTextureForTests(texture, "graphics/portraits/replaced_a.png", 42);
        final CompressedTextureCache.Key key = new CompressedTextureCache.Key(
                "test-hash", 64, 64, true, TextureCompressionSupport.Format.BC7, NativeTextureCompressor.QUALITY_NORMAL);

        LazyTextureManager.noteCompressedTextureAvailable("graphics/portraits/replaced_a.png", key);
        assertSame(key, LazyTextureManager.compressedUpgradeKeyForTests(texture));

        LazyTextureManager.markExternallyReplaced(texture);
        assertNull(LazyTextureManager.compressedUpgradeKeyForTests(texture));
        assertFalse(LazyTextureManager.isTextureEvictable(texture));

        final int queueBefore = LazyTextureManager.pendingCompressionUpgradeCountForTests();
        LazyTextureManager.noteCompressedTextureAvailable("graphics/portraits/replaced_a.png", key);
        assertNull(LazyTextureManager.compressedUpgradeKeyForTests(texture));
        assertEquals(queueBefore, LazyTextureManager.pendingCompressionUpgradeCountForTests());
    }
}

package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import github.kasuminova.ssoptimizer.util.digest.Digests;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeferredTextureRebuildTest {
    @TempDir
    Path tempDir;

    @Test
    void decodesDeferredTextureOnDemandFromSource() throws Exception {
        final Path sourceFile = tempDir.resolve("graphics/No101/weapons/worldisaster_1_hardpoint_base.png");
        Files.createDirectories(sourceFile.getParent());
        final byte[] pngBytes = encodePng(64, 64, new Color(120, 40, 200, 255));
        Files.write(sourceFile, pngBytes);

        final String sourceHash = Digests.sha256Hex(pngBytes);
        final String resourcePath = sourceFile.toAbsolutePath().toString();
        final LazyTextureManager.ResolvedDeferredTexture resolved =
                LazyTextureManager.resolveDeferredTextureData(resourcePath, null);

        assertNotNull(resolved);
        assertEquals(sourceHash, resolved.sourceHash());
        assertEquals(64, resolved.data().imageWidth());
        assertEquals(64, resolved.data().imageHeight());
        assertTrue(resolved.data().hasAlpha());
    }

    @Test
    void returnsActualSourceHashWhenRegisteredHashDiffers() throws Exception {
        final Path sourceFile = tempDir.resolve("graphics/weapons/railgun.png");
        Files.createDirectories(sourceFile.getParent());
        final byte[] pngBytes = encodePng(32, 32, new Color(30, 120, 90, 255));
        Files.write(sourceFile, pngBytes);

        final String realHash = Digests.sha256Hex(pngBytes);
        final LazyTextureManager.ResolvedDeferredTexture resolved =
                LazyTextureManager.resolveDeferredTextureData(sourceFile.toAbsolutePath().toString(), "stale-hash");

        assertNotNull(resolved);
        assertEquals(realHash, resolved.sourceHash());
    }

    @Test
    void returnsNullWhenSourceIsUnreadable() {
        final String missingPath = tempDir.resolve("graphics/missing.png").toAbsolutePath().toString();
        assertNull(LazyTextureManager.resolveDeferredTextureData(missingPath, null));
    }

    private byte[] encodePng(final int width,
                             final int height,
                             final Color fill) throws Exception {
        final BufferedImage source = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                source.setRGB(x, y, fill.getRGB());
            }
        }

        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(source, "png", out));
        return out.toByteArray();
    }
}

package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.AlphaKind;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConversionResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

final class TexturePreparationRegistryStateTest {

    @AfterEach
    void tearDown() {
        TexturePreparationRegistry.setForegroundClaimer(null);
        TexturePreparationRegistry.clear();
    }

    @Test
    void clearAdvancesGenerationAndRejectsStaleCompletionWhileReleasingPixelBudget() {
        final long gen1 = TexturePreparationRegistry.currentGeneration();
        TexturePreparationRegistry.trackForGeneration(gen1, "graphics/ships/test.png");
        TexturePreparationRegistry.clear();

        final long gen2 = TexturePreparationRegistry.currentGeneration();
        TexturePreparationRegistry.trackForGeneration(gen2, "graphics/ships/test.png");

        final long baselineBytes = TexturePreparationRegistry.readyPixelBytesForTests();
        final TexturePreparationRegistry.Prepared stalePrepared = newPreparedWithPixels(4096);
        assertEquals(baselineBytes + 4096, TexturePreparationRegistry.readyPixelBytesForTests());

        TexturePreparationRegistry.complete(gen1, "graphics/ships/test.png", stalePrepared);
        assertEquals(baselineBytes, TexturePreparationRegistry.readyPixelBytesForTests());

        final TexturePreparationRegistry.Prepared freshPrepared = newPreparedWithPixels(2048);
        TexturePreparationRegistry.complete(gen2, "graphics/ships/test.png", freshPrepared);
        final TexturePreparationRegistry.Prepared awaited =
                TexturePreparationRegistry.awaitTracked("graphics/ships/test.png");
        assertSame(freshPrepared, awaited);
        awaited.consumeReadyPixels();
        assertEquals(baselineBytes, TexturePreparationRegistry.readyPixelBytesForTests());
    }

    private static TexturePreparationRegistry.Prepared newPreparedWithPixels(final int bytes) {
        final TexturePixelConversionResult pixels = new TexturePixelConversionResult(
                ByteBuffer.allocate(bytes), 16, 16, null, null, null, AlphaKind.BINARY);
        final TextureResourceLoader.LazyTextureMetadata meta =
                TextureResourceLoader.LazyTextureMetadata.headerOnly(16, 16, true, 16, 16, bytes);
        return TexturePreparationRegistry.Prepared.converted(bytes, meta, pixels);
    }
}

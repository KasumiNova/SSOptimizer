package github.kasuminova.ssoptimizer.common.loading.texture.residency;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.AlphaKind;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.NativeTextureCompressor;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.SsobcContainer;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConversionResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
        final TexturePreparationRegistry.Prepared awaited = TexturePreparationRegistry.awaitTracked("graphics/ships/test.png");
        assertNotNull(awaited);
        assertSame(freshPrepared, awaited);
        awaited.consumeReadyPixels();
        assertEquals(baselineBytes, TexturePreparationRegistry.readyPixelBytesForTests());
    }

    @Test
    void compressedPreparedTracksBudgetAndDoesNotClearUnrelatedSlotOnEmptyConsume() {
        final long baselineBytes = TexturePreparationRegistry.readyPixelBytesForTests();
        final SsobcContainer container = sampleBc1Container();
        final int compressedBytes = container.raw().length;

        final TextureResourceLoader.LazyTextureMetadata meta = TextureResourceLoader.LazyTextureMetadata.headerOnly(4, 4, false, 4, 4,
                compressedBytes);
        final TexturePreparationRegistry.Prepared compressedPrepared = TexturePreparationRegistry.Prepared.compressed(
                "graphics/ships/bc1.png", compressedBytes, meta, null, "hash-bc1", container, false);
        assertEquals(baselineBytes + compressedBytes, TexturePreparationRegistry.readyPixelBytesForTests());

        assertNull(compressedPrepared.consumeReadyPixels());
        assertEquals(baselineBytes + compressedBytes, TexturePreparationRegistry.readyPixelBytesForTests());

        assertSame(container, compressedPrepared.consumeReadyCompressed());
        assertEquals(baselineBytes, TexturePreparationRegistry.readyPixelBytesForTests());
        assertNull(compressedPrepared.consumeReadyCompressed());

        final TexturePreparationRegistry.Prepared pixelPrepared = newPreparedWithPixels(1024);
        assertEquals(baselineBytes + 1024, TexturePreparationRegistry.readyPixelBytesForTests());
        assertNull(pixelPrepared.consumeReadyCompressed());
        assertEquals(baselineBytes + 1024, TexturePreparationRegistry.readyPixelBytesForTests());
        assertNotNull(pixelPrepared.consumeReadyPixels());
        assertEquals(baselineBytes, TexturePreparationRegistry.readyPixelBytesForTests());
    }

    private static SsobcContainer sampleBc1Container() {
        final byte[] raw = new byte[16 + 16 + 8];
        final ByteBuffer buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0, 0x424F5353);
        buf.put(4, (byte) 1);
        buf.put(5, (byte) NativeTextureCompressor.FORMAT_BC1);
        buf.putShort(6, (short) 1);
        buf.putInt(8, 4);
        buf.putInt(12, 4);
        buf.putInt(16, 4);
        buf.putInt(20, 4);
        buf.putInt(24, 8);
        final SsobcContainer parsed = SsobcContainer.parse(raw);
        assertNotNull(parsed);
        return parsed;
    }

    private static TexturePreparationRegistry.Prepared newPreparedWithPixels(final int bytes) {
        final TexturePixelConversionResult pixels = new TexturePixelConversionResult(
                ByteBuffer.allocate(bytes), 16, 16, Color.BLACK, Color.BLACK, Color.BLACK, AlphaKind.BINARY);
        final TextureResourceLoader.LazyTextureMetadata meta = TextureResourceLoader.LazyTextureMetadata.headerOnly(16, 16, true, 16, 16, bytes);
        return TexturePreparationRegistry.Prepared.converted(bytes, meta, pixels);
    }

}

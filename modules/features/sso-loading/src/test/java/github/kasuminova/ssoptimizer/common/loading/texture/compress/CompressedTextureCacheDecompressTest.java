package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdException;
import com.github.luben.zstd.ZstdOutputStream;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class CompressedTextureCacheDecompressTest {

    @Test
    void decompressesKnownSizeFramesForEmptySmallAndLargePayloads() throws IOException {
        final byte[] empty = new byte[0];
        final byte[] small = samplePayload(97);
        final byte[] large = samplePayload(131_072);

        assertArrayEquals(empty, CompressedTextureCache.zstdDecompress(Zstd.compress(empty, 1), 0));
        assertArrayEquals(small, CompressedTextureCache.zstdDecompress(Zstd.compress(small, 1), small.length));
        assertArrayEquals(large, CompressedTextureCache.zstdDecompress(Zstd.compress(large, 1), large.length));
        assertArrayEquals(small, CompressedTextureCache.zstdDecompress(Zstd.compress(small, 1), small.length + 512));
    }

    @Test
    void returnsNullWhenKnownFrameSizeExceedsLimit() throws IOException {
        final byte[] payload = samplePayload(1024);
        final byte[] compressed = Zstd.compress(payload, 1);

        assertNull(CompressedTextureCache.zstdDecompress(compressed, payload.length - 1));
        assertNull(CompressedTextureCache.zstdDecompress(compressed, 0));
        assertNull(CompressedTextureCache.zstdDecompress(compressed, -1));
    }

    @Test
    void rejectsCorruptedAndTruncatedFramesWithoutPoisoningPool() throws IOException {
        assertNull(CompressedTextureCache.zstdDecompress(new byte[0], 64));
        assertNull(CompressedTextureCache.zstdDecompress(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}, 64));

        final byte[] payload = samplePayload(4096);
        final byte[] compressed = Zstd.compress(payload, 1);
        final byte[] truncated = Arrays.copyOf(compressed, Math.max(8, compressed.length / 2));

        assertThrows(ZstdException.class, () -> CompressedTextureCache.zstdDecompress(truncated, payload.length));

        final byte[] afterFailure = samplePayload(512);
        assertArrayEquals(afterFailure,
                CompressedTextureCache.zstdDecompress(Zstd.compress(afterFailure, 1), afterFailure.length));
    }

    @Test
    void decompressesUnknownContentSizeStreamingFrameAndEnforcesLimit() throws IOException {
        final byte[] payload = samplePayload(8192);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZstdOutputStream zstdOut = new ZstdOutputStream(out, 1)) {
            zstdOut.write(payload);
        }
        final byte[] streamed = out.toByteArray();

        assertEquals(-1L, Zstd.getFrameContentSize(streamed));
        assertArrayEquals(payload, CompressedTextureCache.zstdDecompress(streamed, payload.length));
        assertNull(CompressedTextureCache.zstdDecompress(streamed, payload.length - 1));
    }

    private static byte[] samplePayload(final int size) {
        final byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) ((i * 31 + (i >> 3)) & 0xFF);
        }
        return data;
    }

}

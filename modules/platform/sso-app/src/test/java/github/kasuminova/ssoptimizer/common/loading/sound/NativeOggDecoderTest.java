package github.kasuminova.ssoptimizer.common.loading.sound;

import org.junit.jupiter.api.Test;
import sound.OggData;
import sound.OggDecoder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeOggDecoderTest {
    private static byte[] loadFixture(final String name) throws IOException {
        try (InputStream input = NativeOggDecoderTest.class.getResourceAsStream("/audio/" + name)) {
            assertNotNull(input, "缺少测试音频样本: " + name);
            return input.readAllBytes();
        }
    }

    @Test
    void decodeWithFallbackReturnsNativeOggDataWhenNativeSucceeds() throws IOException {
        final ByteBuffer pcm = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder());
        final OggData result = NativeOggDecoder.decodeWithFallback(
                new ByteArrayInputStream(new byte[]{1, 2, 3, 4}),
                rawBytes -> new NativeDecodedOgg(2, 48000, pcm),
                stream -> {
                    throw new AssertionError("原生解码成功时不应触发回退");
                }
        );

        assertEquals(2, result.channels);
        assertEquals(48000, result.rate);
        assertSame(pcm, result.data);
    }

    @Test
    void decodeWithFallbackReplaysFullBytesToVanillaJorbisWhenNativeFails() throws IOException {
        final byte[] validMonoOgg = loadFixture("tone_mono_44100.ogg");
        final OggDecoder vanillaDecoder = new OggDecoder();

        final OggData fallbackResult = NativeOggDecoder.decodeWithFallback(
                new ByteArrayInputStream(validMonoOgg),
                rawBytes -> {
                    throw new IOException("simulated native Vorbis failure");
                },
                vanillaDecoder::decode
        );

        assertNotNull(fallbackResult);
        assertEquals(1, fallbackResult.channels);
        assertEquals(44100, fallbackResult.rate);
        assertNotNull(fallbackResult.data);
        assertTrue(fallbackResult.data.isDirect());
        assertTrue(fallbackResult.data.remaining() > 0);
    }

    @Test
    void decodeWithFallbackPropagatesFailureWhenFallbackAlsoFails() {
        final byte[] corrupted = new byte[]{0x4F, 0x67, 0x67, 0x53, 0x00, 0x01, 0x02};

        assertThrows(IOException.class, () -> NativeOggDecoder.decodeWithFallback(
                new ByteArrayInputStream(corrupted),
                rawBytes -> {
                    throw new IOException("native decode failed");
                },
                stream -> {
                    throw new IOException("fallback decode failed");
                }
        ));
    }

    @Test
    void nativeDecodedOggRejectsInvalidMetadataOrBuffer() {
        final ByteBuffer direct = ByteBuffer.allocateDirect(16);
        final ByteBuffer heap = ByteBuffer.allocate(16);
        final ByteBuffer emptyDirect = ByteBuffer.allocateDirect(16);
        emptyDirect.position(16);

        assertThrows(IllegalArgumentException.class, () -> new NativeDecodedOgg(0, 44100, direct));
        assertThrows(IllegalArgumentException.class, () -> new NativeDecodedOgg(1, 0, direct));
        assertThrows(IllegalArgumentException.class, () -> new NativeDecodedOgg(1, 44100, null));
        assertThrows(IllegalArgumentException.class, () -> new NativeDecodedOgg(1, 44100, heap));
        assertThrows(IllegalArgumentException.class, () -> new NativeDecodedOgg(1, 44100, emptyDirect));
    }
}

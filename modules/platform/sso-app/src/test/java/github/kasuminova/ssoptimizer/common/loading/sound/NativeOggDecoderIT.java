package github.kasuminova.ssoptimizer.common.loading.sound;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sound.OggData;
import sound.OggDecoder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeOggDecoderIT {
    private static final String LIB_PROPERTY = "sso.loading.lib";
    private static final String DEFAULT_LIB_PATH =
            "../../features/sso-loading/native/build/lib/main/release/libssoptimizer_loading.so";

    @BeforeAll
    static void setUpNativeLibrary() {
        final String configured = System.getProperty(LIB_PROPERTY);
        final Path lib = Path.of(configured != null && !configured.isBlank()
                ? configured
                : DEFAULT_LIB_PATH).toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(lib),
                "native loading release 产物必须存在；nativeIT 已依赖 assembleRelease 构建: " + lib);
        System.setProperty("ssoptimizer.native.path.loading", lib.toString());
    }

    @Test
    void isAvailableLoadsNativeLoadingBackend() {
        assertTrue(NativeOggDecoder.isAvailable(), "native loading 库应可加载且原生 OGG 后端可用");
    }

    @Test
    void decodesMonoOggMatchingVanillaMetadataAndPcm() throws IOException {
        verifyAgainstVanilla("tone_mono_44100.ogg", 1, 44100);
    }

    @Test
    void decodesStereoOggMatchingVanillaMetadataAndPcm() throws IOException {
        verifyAgainstVanilla("tone_stereo_48000.ogg", 2, 48000);
    }

    @Test
    void concurrentDecodeProducesDeterministicIdenticalPcm() throws Exception {
        final byte[] monoBytes = loadFixture("tone_mono_44100.ogg");
        final byte[] stereoBytes = loadFixture("tone_stereo_48000.ogg");
        final byte[] expectedMono = copyBytes(NativeOggDecoder.decode(monoBytes).pcmData());
        final byte[] expectedStereo = copyBytes(NativeOggDecoder.decode(stereoBytes).pcmData());

        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            final List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < 64; i++) {
                final boolean stereo = (i & 1) == 1;
                tasks.add(() -> {
                    final NativeDecodedOgg decoded = NativeOggDecoder.decode(stereo ? stereoBytes : monoBytes);
                    assertEquals(stereo ? 2 : 1, decoded.channels());
                    assertEquals(stereo ? 48000 : 44100, decoded.sampleRate());
                    assertArrayEquals(stereo ? expectedStereo : expectedMono, copyBytes(decoded.pcmData()));
                    return null;
                });
            }
            for (final Future<Void> future : pool.invokeAll(tasks)) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void rejectsEmptyCorruptedAndTruncatedOggInputs() throws IOException {
        assertThrows(IOException.class, () -> NativeOggDecoder.decode(new byte[0]));
        assertThrows(IOException.class, () -> NativeOggDecoder.decode(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));

        final byte[] validMono = loadFixture("tone_mono_44100.ogg");
        final byte[] truncatedHeader = Arrays.copyOf(validMono, 32);
        assertThrows(IOException.class, () -> NativeOggDecoder.decode(truncatedHeader));
    }

    private static void verifyAgainstVanilla(final String fixtureName,
                                             final int expectedChannels,
                                             final int expectedSampleRate) throws IOException {
        final byte[] oggBytes = loadFixture(fixtureName);
        final NativeDecodedOgg nativeDecoded = NativeOggDecoder.decode(oggBytes);
        final OggData vanillaDecoded = new OggDecoder().decode(new ByteArrayInputStream(oggBytes));

        assertEquals(expectedChannels, nativeDecoded.channels());
        assertEquals(expectedSampleRate, nativeDecoded.sampleRate());
        assertEquals(vanillaDecoded.channels, nativeDecoded.channels());
        assertEquals(vanillaDecoded.rate, nativeDecoded.sampleRate());

        final ByteBuffer nativePcm = nativeDecoded.pcmData();
        assertTrue(nativePcm.isDirect());
        assertEquals(0, nativePcm.position());
        assertTrue(nativePcm.remaining() > 0);
        assertEquals(0, nativePcm.remaining() % (expectedChannels * Short.BYTES));

        final short[] nativeSamples = toLittleEndianShorts(nativePcm);
        final short[] vanillaSamples = toLittleEndianShorts(vanillaDecoded.data);
        final int overlap = Math.min(nativeSamples.length, vanillaSamples.length);
        assertTrue(overlap > expectedSampleRate * expectedChannels / 20,
                "解码有效 PCM 采样长度应与 0.1s 音频一致: native=" + nativeSamples.length
                        + ", vanilla=" + vanillaSamples.length);

        // 校验波形一致性（允许 stb_vorbis 与 JOrbis 浮点/量化舍入误差，但相关系数必须接近 1）。
        double dot = 0.0;
        double normNative = 0.0;
        double normVanilla = 0.0;
        for (int i = 0; i < overlap; i++) {
            final double a = nativeSamples[i];
            final double b = vanillaSamples[i];
            dot += a * b;
            normNative += a * a;
            normVanilla += b * b;
        }
        assertTrue(normNative > 0.0 && normVanilla > 0.0, "解码后的正弦波 PCM 不应全零");
        final double cosineSimilarity = dot / Math.sqrt(normNative * normVanilla);
        assertTrue(cosineSimilarity > 0.99,
                "原生与原版 OGG 解码波形余弦相似度过低: " + cosineSimilarity);
    }

    private static byte[] loadFixture(final String name) throws IOException {
        try (InputStream input = NativeOggDecoderIT.class.getResourceAsStream("/audio/" + name)) {
            assertNotNull(input, "缺少测试音频样本: " + name);
            return input.readAllBytes();
        }
    }

    private static byte[] copyBytes(final ByteBuffer buffer) {
        final ByteBuffer dup = buffer.duplicate();
        final byte[] out = new byte[dup.remaining()];
        dup.get(out);
        return out;
    }

    private static short[] toLittleEndianShorts(final ByteBuffer buffer) {
        final ByteBuffer dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        final int count = dup.remaining() / Short.BYTES;
        final short[] out = new short[count];
        for (int i = 0; i < count; i++) {
            out[i] = dup.getShort();
        }
        return out;
    }
}

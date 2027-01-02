package github.kasuminova.ssoptimizer.common.loading.sound;

import github.kasuminova.ssoptimizer.common.runtime.NativeRuntime;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import sound.OggData;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 基于原生 stb_vorbis 的无状态多线程 OGG 解码器，通过 {@code loading} 原生模块懒加载。
 * 所有公开解码方法均线程安全；解码失败时输出日志并将完整字节交给原版 JOrbis 回退路径处理。
 */
public final class NativeOggDecoder {

    private static final Logger LOGGER = Logger.getLogger(NativeOggDecoder.class);

    // 原版 sound.OggInputStream 维护非线程安全的静态 bufferPool，回退 JOrbis 时需要互斥保护。
    private static final Object JORBIS_FALLBACK_LOCK = new Object();

    private static volatile @Nullable Boolean nativeBackendSupported;

    private NativeOggDecoder() {
    }

    @FunctionalInterface
    public interface FallbackOggDecoder { OggData decode(InputStream inputStream) throws IOException; }

    @FunctionalInterface
    interface RawOggDecoder { NativeDecodedOgg decode(byte[] rawBytes) throws IOException; }

    public static NativeDecodedOgg decode(final byte @Nullable [] oggBytes) throws IOException {
        if (oggBytes == null || oggBytes.length == 0) {
            throw new IOException("OGG byte array is empty");
        }
        if (!isAvailable()) {
            throw new UnsupportedOperationException("native OGG decoder unavailable");
        }
        try {
            final NativeDecodedOgg decoded = decodeOgg0(oggBytes);
            if (decoded == null) {
                throw new IOException("native OGG decoder returned null");
            }
            return decoded;
        } catch (final UnsatisfiedLinkError e) {
            throw unavailable("decode", e);
        }
    }

    public static NativeDecodedOgg decode(final @Nullable InputStream inputStream) throws IOException {
        if (inputStream == null) {
            throw new IOException("OGG input stream is null");
        }
        return decode(inputStream.readAllBytes());
    }

    public static OggData decodeWithFallback(final @Nullable InputStream inputStream,
                                             final FallbackOggDecoder fallbackDecoder)
            throws IOException {
        return decodeWithFallback(inputStream, NativeOggDecoder::decode, fallbackDecoder);
    }

    /**
     * 在原生解码不可用时串行调用原版 JOrbis 解码器，防止并发访问非线程安全的 {@code OggInputStream.bufferPool}。
     */
    public static OggData decodeVanillaSynchronized(final @Nullable InputStream inputStream,
                                                    final FallbackOggDecoder fallbackDecoder)
            throws IOException {
        if (inputStream == null) {
            throw new IOException("Failed to read OGG, source does not exist?");
        }
        synchronized (JORBIS_FALLBACK_LOCK) {
            return fallbackDecoder.decode(inputStream);
        }
    }

    static OggData decodeWithFallback(final @Nullable InputStream inputStream,
                                      final RawOggDecoder nativeDecoder,
                                      final FallbackOggDecoder fallbackDecoder)
            throws IOException {
        if (inputStream == null) {
            throw new IOException("Failed to read OGG, source does not exist?");
        }

        final byte[] rawBytes;
        try (InputStream source = inputStream) {
            rawBytes = source.readAllBytes();
        }

        try {
            final NativeDecodedOgg decoded = nativeDecoder.decode(rawBytes);
            final OggData data = new OggData();
            data.channels = decoded.channels();
            data.rate = decoded.sampleRate();
            data.data = decoded.pcmData();
            return data;
        } catch (final IOException | RuntimeException e) {
            LOGGER.warn(
                    "[SSOptimizer] Native OGG decode failed (bytes=" + rawBytes.length
                            + "), falling back to vanilla JOrbis decoder",
                    e);
        }

        synchronized (JORBIS_FALLBACK_LOCK) {
            return fallbackDecoder.decode(new ByteArrayInputStream(rawBytes));
        }
    }

    public static boolean isAvailable() {
        if (!NativeRuntime.loadModule("loading")) {
            return false;
        }

        final Boolean cached = nativeBackendSupported;
        if (cached != null) {
            return cached;
        }

        synchronized (NativeOggDecoder.class) {
            final Boolean locked = nativeBackendSupported;
            if (locked != null) {
                return locked;
            }

            try {
                final boolean supported = nativeIsSupported();
                nativeBackendSupported = supported;
                return supported;
            } catch (final UnsatisfiedLinkError e) {
                markUnavailable("support probe", e);
                return false;
            }
        }
    }

    private static UnsupportedOperationException unavailable(final String operation,
                                                             final UnsatisfiedLinkError error) {
        markUnavailable(operation, error);
        return new UnsupportedOperationException("native OGG decoder unavailable", error);
    }

    private static void markUnavailable(final String operation, final UnsatisfiedLinkError error) {
        nativeBackendSupported = false;
        LOGGER.error("[SSOptimizer] Native OGG decoder " + operation + " link failed; decoder disabled.", error);
    }

    private static native boolean nativeIsSupported();

    private static native @Nullable NativeDecodedOgg decodeOgg0(byte[] oggBytes) throws IOException;

}

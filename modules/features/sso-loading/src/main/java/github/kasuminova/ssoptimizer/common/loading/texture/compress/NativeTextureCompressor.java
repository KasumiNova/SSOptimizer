package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import github.kasuminova.ssoptimizer.common.runtime.NativeRuntime;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

public final class NativeTextureCompressor {

    public static final int FORMAT_BC1 = 1;
    public static final int FORMAT_BC3 = 3;
    public static final int FORMAT_BC7 = 7;

    public static final int QUALITY_FAST   = 0;
    public static final int QUALITY_NORMAL = 1;
    public static final int QUALITY_HIGH   = 2;

    private static final Logger LOGGER = Logger.getLogger(NativeTextureCompressor.class);

    private static volatile @Nullable Boolean nativeBackendSupported;

    private NativeTextureCompressor() {
    }

    public static boolean isAvailable() {
        if (!NativeRuntime.loadModule("texcompress")) {
            return false;
        }

        Boolean cached = nativeBackendSupported;
        if (cached != null) {
            return cached;
        }

        synchronized (NativeTextureCompressor.class) {
            final Boolean locked = nativeBackendSupported;
            if (locked != null) {
                return locked;
            }

            try {
                boolean supported = nativeIsSupported();
                nativeBackendSupported = supported;
                return supported;
            } catch (UnsatisfiedLinkError e) {
                markUnavailable("support probe", e);
                return false;
            }
        }
    }

    // rgbaPixels 必须是紧密 RGBA8 的 direct ByteBuffer，native 压缩失败时返回 null。
    public static byte @Nullable [] compress(final int format,
                                             final @Nullable ByteBuffer rgbaPixels,
                                             final int width,
                                             final int height,
                                             final int mipLevels,
                                             final int quality,
                                             final boolean useAlpha) {
        return compressParallel(format, rgbaPixels, width, height, mipLevels, quality, useAlpha, 1);
    }

    /**
     * 对大尺寸纹理（如 4K/8K 图集页）在 native 层按行块并行压缩。
     * threadCount <= 1 时退化为单线程编码。
     */
    public static byte @Nullable [] compressParallel(final int format,
                                                     final @Nullable ByteBuffer rgbaPixels,
                                                     final int width,
                                                     final int height,
                                                     final int mipLevels,
                                                     final int quality,
                                                     final boolean useAlpha,
                                                     final int threadCount) {
        if (!isAvailable()) {
            return null;
        }
        if (rgbaPixels == null || !rgbaPixels.isDirect()
                || rgbaPixels.remaining() < width * (long) height * 4) {
            LOGGER.warn("[SSOptimizer] NativeTextureCompressor.compress: 非法像素缓冲 w=" + width + " h=" + height);
            return null;
        }
        final int safeThreads = Math.max(1, threadCount);
        try {
            if (safeThreads <= 1) {
                return nativeCompress(format, rgbaPixels, width, height, mipLevels, quality, useAlpha);
            }
            return nativeCompressParallel(format, rgbaPixels, width, height, mipLevels, quality, useAlpha, safeThreads);
        } catch (UnsatisfiedLinkError e) {
            markUnavailable("compression", e);
            return null;
        } catch (RuntimeException e) {
            LOGGER.warn("[SSOptimizer] native BC 压缩失败: format=" + format + " " + width + "x" + height, e);
            return null;
        }
    }

    private static void markUnavailable(final String operation, final UnsatisfiedLinkError error) {
        nativeBackendSupported = false;
        LOGGER.error("[SSOptimizer] Native texture compressor " + operation
                + " link failed; compressor disabled.", error);
    }

    private static native boolean nativeIsSupported();

    private static native byte @Nullable [] nativeCompress(int format, ByteBuffer rgbaPixels,
                                                           int width, int height, int mipLevels, int quality,
                                                           boolean useAlpha);

    private static native byte @Nullable [] nativeCompressParallel(int format, ByteBuffer rgbaPixels,
                                                                   int width, int height, int mipLevels, int quality,
                                                                   boolean useAlpha, int threadCount);

}

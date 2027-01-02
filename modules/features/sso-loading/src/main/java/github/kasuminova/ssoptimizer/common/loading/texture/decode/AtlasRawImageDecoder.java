package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import github.kasuminova.ssoptimizer.common.render.atlas.RawImageDecoder;
import github.kasuminova.ssoptimizer.common.render.atlas.RawRgbaImage;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;

/**
 * 面向舰船与武器图集的原生 PNG 直解器：优先通过 {@link NativePngDecoder#decodeRaw(byte[])}
 * 直接输出 {@link RawRgbaImage}，仅对非 PNG 或原生解码失败的图像回退至 {@link RawImageDecoder#decodeWithImageIo}。
 */
public final class AtlasRawImageDecoder {

    private static final Logger LOGGER        = Logger.getLogger(AtlasRawImageDecoder.class);
    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private AtlasRawImageDecoder() {
    }

    public static @Nullable RawRgbaImage decode(final String path, final byte @Nullable [] encodedBytes) throws IOException {
        if (encodedBytes == null || encodedBytes.length == 0) {
            return null;
        }
        if (!isPng(encodedBytes)) {
            LOGGER.debug("[SSOptimizer] Atlas non-PNG image decoded via ImageIO: " + path);
            return RawImageDecoder.decodeWithImageIo(path, encodedBytes);
        }
        if (!NativePngDecoder.isAvailable()) {
            LOGGER.debug("[SSOptimizer] Atlas native PNG decoder unavailable, using ImageIO: " + path);
            return RawImageDecoder.decodeWithImageIo(path, encodedBytes);
        }
        try {
            final NativeDecodedImage decoded = NativePngDecoder.decodeRaw(encodedBytes);
            if (decoded != null) {
                return RawRgbaImage.fromArgb(decoded.width(), decoded.height(), decoded.argbPixels());
            }
            LOGGER.warn("[SSOptimizer] Atlas native PNG decode returned null for " + path + ", falling back to ImageIO");
        } catch (IOException | UnsupportedOperationException e) {
            LOGGER.warn("[SSOptimizer] Atlas native PNG decode failed for " + path + ", falling back to ImageIO", e);
        }
        return RawImageDecoder.decodeWithImageIo(path, encodedBytes);
    }

    private static boolean isPng(final byte[] imageBytes) {
        if (imageBytes.length < PNG_SIGNATURE.length) {
            return false;
        }
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (imageBytes[i] != PNG_SIGNATURE[i]) {
                return false;
            }
        }
        return true;
    }

}

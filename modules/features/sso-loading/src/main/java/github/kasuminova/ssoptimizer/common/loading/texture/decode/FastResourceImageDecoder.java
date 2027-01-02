package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import org.apache.log4j.Logger;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

public final class FastResourceImageDecoder {

    private static final Logger LOGGER        = Logger.getLogger(FastResourceImageDecoder.class);
    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private FastResourceImageDecoder() {
    }

    public static BufferedImage decode(final String path, final InputStream inputStream) throws IOException {
        return decode(path, inputStream, NativePngDecoder::decode);
    }

    public static BufferedImage decode(final String path,
                                       final InputStream inputStream,
                                       final PngByteDecoder nativePngDecoder)
            throws IOException {
        if (inputStream == null) {
            return null;
        }

        final BufferedInputStream buffered = inputStream instanceof BufferedInputStream bis
                ? bis
                : new BufferedInputStream(inputStream);
        final byte[] imageBytes = buffered.readAllBytes();
        return decodeBytes(path, imageBytes, nativePngDecoder);
    }

    public static BufferedImage decodeBytes(final String path, final byte[] imageBytes) throws IOException {
        if (imageBytes == null || imageBytes.length == 0) {
            return null;
        }
        return decodeBytes(path, imageBytes, NativePngDecoder::decode);
    }

    public static BufferedImage decodeUntracked(final byte[] imageBytes) throws IOException {
        return decodeBytes(null, imageBytes, NativePngDecoder::decode);
    }

    private static BufferedImage decodeBytes(final String path,
                                             final byte[] imageBytes,
                                             final PngByteDecoder nativePngDecoder)
            throws IOException {
        if (!isPng(imageBytes)) {
            return ImageIO.read(new ByteArrayInputStream(imageBytes));
        }

        try {
            return nativePngDecoder.decode(imageBytes);
        } catch (IOException | UnsupportedOperationException e) {
            final String label = path != null ? path : "an untracked resource";
            LOGGER.warn("[SSOptimizer] Native PNG decode failed for " + label + ", using ImageIO", e);
            return ImageIO.read(new ByteArrayInputStream(imageBytes));
        }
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

    @FunctionalInterface
    interface PngByteDecoder { BufferedImage decode(byte[] imageBytes) throws IOException; }

}

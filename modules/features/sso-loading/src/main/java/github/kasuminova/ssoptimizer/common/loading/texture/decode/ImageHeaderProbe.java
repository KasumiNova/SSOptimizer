package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import org.jspecify.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

public final class ImageHeaderProbe {

    private static final int STREAM_BUFFER_SIZE = 4096;
    private static final int MAX_PNG_CHUNKS     = 64;
    private static final int MAX_JPEG_SEGMENTS  = 256;

    private static final int PNG_CHUNK_IHDR = 0x49484452;
    private static final int PNG_CHUNK_TRNS = 0x74524E53;
    private static final int PNG_CHUNK_IDAT = 0x49444154;
    private static final int PNG_CHUNK_IEND = 0x49454E44;

    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private ImageHeaderProbe() {
    }

    public record ImageHeader(int width, int height, boolean hasAlpha) {
    }

    public static @Nullable ImageHeader probe(final @Nullable File file) throws IOException {
        if (file == null || !file.isFile()) {
            return null;
        }
        try (InputStream input = new BufferedInputStream(new FileInputStream(file), STREAM_BUFFER_SIZE)) {
            return probe(input);
        }
    }

    public static @Nullable ImageHeader probe(final byte @Nullable [] bytes) throws IOException {
        if (bytes == null || bytes.length < 2) {
            return null;
        }
        return probe(new ByteArrayInputStream(bytes));
    }

    public static @Nullable ImageHeader probe(final @Nullable InputStream input) throws IOException {
        if (input == null) {
            return null;
        }
        final int b0 = input.read();
        if (b0 < 0) {
            return null;
        }
        final int b1 = input.read();
        if (b1 < 0) {
            return null;
        }

        if (b0 == 0x89 && b1 == 0x50) {
            return probePngAfterTwoBytes(input);
        }
        if (b0 == 0xFF && b1 == 0xD8) {
            return probeJpegAfterSoi(input);
        }
        return null;
    }

    private static @Nullable ImageHeader probePngAfterTwoBytes(final InputStream input) throws IOException {
        final byte[] restSig = new byte[6];
        if (!readFully(input, restSig, 6)) {
            return null;
        }
        for (int i = 0; i < 6; i++) {
            if (restSig[i] != PNG_SIGNATURE[i + 2]) {
                return null;
            }
        }

        final byte[] chunkHeader = new byte[8];
        if (!readFully(input, chunkHeader, 8)) {
            return null;
        }
        final int ihdrLength = readIntBE(chunkHeader, 0);
        final int ihdrType = readIntBE(chunkHeader, 4);
        if (ihdrType != PNG_CHUNK_IHDR || ihdrLength < 13) {
            return null;
        }

        final byte[] ihdr = new byte[13];
        if (!readFully(input, ihdr, 13)) {
            return null;
        }
        final int width = readIntBE(ihdr, 0);
        final int height = readIntBE(ihdr, 4);
        final int colorType = ihdr[9] & 0xFF;
        if (width <= 0 || height <= 0) {
            return null;
        }

        if (colorType == 4 || colorType == 6) {
            return new ImageHeader(width, height, true);
        }
        if (colorType != 0 && colorType != 2 && colorType != 3) {
            return null;
        }

        // 跳过 IHDR 尾部余量与 4 字节 CRC，扫描 IDAT 之前是否存在 tRNS 透明块。
        if (!skipExact(input, (ihdrLength - 13L) + 4L)) {
            return null;
        }

        for (int i = 0; i < MAX_PNG_CHUNKS; i++) {
            if (!readFully(input, chunkHeader, 8)) {
                return null;
            }
            final int length = readIntBE(chunkHeader, 0);
            final int type = readIntBE(chunkHeader, 4);
            if (length < 0) {
                return null;
            }
            if (type == PNG_CHUNK_TRNS) {
                return new ImageHeader(width, height, true);
            }
            if (type == PNG_CHUNK_IDAT || type == PNG_CHUNK_IEND) {
                return new ImageHeader(width, height, false);
            }
            if (!skipExact(input, length + 4L)) {
                return null;
            }
        }
        return null;
    }

    private static @Nullable ImageHeader probeJpegAfterSoi(final InputStream input) throws IOException {
        final byte[] sofHeader = new byte[5];
        for (int i = 0; i < MAX_JPEG_SEGMENTS; i++) {
            int b = input.read();
            if (b != 0xFF) {
                return null;
            }
            do {
                b = input.read();
                if (b < 0) {
                    return null;
                }
            } while (b == 0xFF);

            if (b == 0xD9 || b == 0xDA) {
                return null;
            }
            if (b == 0x01 || (b >= 0xD0 && b <= 0xD8)) {
                continue;
            }

            final int lenHi = input.read();
            final int lenLo = input.read();
            if (lenHi < 0 || lenLo < 0) {
                return null;
            }
            final int segmentLength = (lenHi << 8) | lenLo;
            if (segmentLength < 2) {
                return null;
            }

            if (isJpegSofMarker(b)) {
                if (segmentLength < 7 || !readFully(input, sofHeader, 5)) {
                    return null;
                }
                final int height = ((sofHeader[1] & 0xFF) << 8) | (sofHeader[2] & 0xFF);
                final int width = ((sofHeader[3] & 0xFF) << 8) | (sofHeader[4] & 0xFF);
                if (width <= 0 || height <= 0) {
                    return null;
                }
                return new ImageHeader(width, height, false);
            }

            if (!skipExact(input, segmentLength - 2L)) {
                return null;
            }
        }
        return null;
    }

    private static boolean isJpegSofMarker(final int marker) {
        return marker >= 0xC0 && marker <= 0xCF
                && marker != 0xC4
                && marker != 0xC8
                && marker != 0xCC;
    }

    private static boolean readFully(final InputStream input, final byte[] target, final int length) throws IOException {
        int offset = 0;
        while (offset < length) {
            final int read = input.read(target, offset, length - offset);
            if (read < 0) {
                return false;
            }
            offset += read;
        }
        return true;
    }

    private static boolean skipExact(final InputStream input, final long count) throws IOException {
        if (count <= 0L) {
            return true;
        }
        try {
            input.skipNBytes(count);
            return true;
        } catch (EOFException e) {
            return false;
        }
    }

    private static int readIntBE(final byte[] bytes, final int offset) {
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

}

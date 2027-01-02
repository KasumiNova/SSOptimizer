package github.kasuminova.ssoglib.pipeline;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

public final class PngHeaderReader {

    private static final Logger LOGGER        = Logger.getLogger(PngHeaderReader.class);
    private static final int    HEADER_BYTES  = 24;
    private static final byte[] PNG_SIGNATURE = new byte[] {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    public record ImageSize(int width, int height) {
    }

    private PngHeaderReader() {
    }

    public static @Nullable ImageSize readSize(@Nullable Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        byte[] header = new byte[HEADER_BYTES];
        try (InputStream in = Files.newInputStream(file)) {
            int offset = 0;
            while (offset < HEADER_BYTES) {
                int read = in.read(header, offset, HEADER_BYTES - offset);
                if (read < 0) {
                    return null;
                }
                offset += read;
            }
        } catch (IOException e) {
            LOGGER.warn("[SSO-GraphicsLib] 读取 PNG 文件头失败: " + file + " (" + e.getMessage() + ")");
            return null;
        }
        return parseHeader(header, HEADER_BYTES);
    }

    public static @Nullable ImageSize parseHeader(byte @Nullable [] bytes, int length) {
        if (bytes == null || length < HEADER_BYTES) {
            return null;
        }
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (bytes[i] != PNG_SIGNATURE[i]) {
                return null;
            }
        }
        if (bytes[12] != 'I' || bytes[13] != 'H' || bytes[14] != 'D' || bytes[15] != 'R') {
            return null;
        }
        int width = readIntBE(bytes, 16);
        int height = readIntBE(bytes, 20);
        if (width <= 0 || height <= 0) {
            return null;
        }
        return new ImageSize(width, height);
    }

    public static long estimateVramBytes(int width, int height) {
        if (width <= 0 || height <= 0) {
            return 0L;
        }
        long potW = nextPowerOfTwo(width);
        long potH = nextPowerOfTwo(height);
        return Math.round((16.0 * (potW * potH)) / 3.0);
    }

    static int nextPowerOfTwo(int value) {
        if (value <= 1) {
            return 1;
        }
        int highest = Integer.highestOneBit(value - 1);
        int next = highest << 1;
        return next > 0 ? next : (1 << 30);
    }

    private static int readIntBE(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

}

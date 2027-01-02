package github.kasuminova.ssoptimizer.common.loading.spec;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public final class LoadingTextResourceReader {

    private static final byte UTF8_BOM_0 = (byte) 0xEF;
    private static final byte UTF8_BOM_1 = (byte) 0xBB;
    private static final byte UTF8_BOM_2 = (byte) 0xBF;

    private LoadingTextResourceReader() {
    }

    public static @Nullable String read(final @Nullable InputStream inputStream) throws IOException {
        if (inputStream == null) {
            return null;
        }

        try (InputStream in = inputStream) {
            final byte[] bytes = in.readAllBytes();
            final int offset = hasUtf8Bom(bytes) ? 3 : 0;
            final String text = new String(bytes, offset, bytes.length - offset, StandardCharsets.UTF_8);
            return stripCarriageReturns(text);
        }
    }

    private static boolean hasUtf8Bom(final byte[] bytes) {
        return bytes.length >= 3
                && bytes[0] == UTF8_BOM_0
                && bytes[1] == UTF8_BOM_1
                && bytes[2] == UTF8_BOM_2;
    }

    static String stripCarriageReturns(final String text) {
        final int firstCr = text.indexOf('\r');
        if (firstCr < 0) {
            return text;
        }
        final int len = text.length();
        final StringBuilder sb = new StringBuilder(len - 1);
        sb.append(text, 0, firstCr);
        int i = firstCr + 1;
        while (i < len) {
            final int nextCr = text.indexOf('\r', i);
            if (nextCr < 0) {
                sb.append(text, i, len);
                break;
            }
            if (nextCr > i) {
                sb.append(text, i, nextCr);
            }
            i = nextCr + 1;
        }
        return sb.toString();
    }

}

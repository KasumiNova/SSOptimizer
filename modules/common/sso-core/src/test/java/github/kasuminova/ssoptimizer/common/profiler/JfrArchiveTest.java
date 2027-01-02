package github.kasuminova.ssoptimizer.common.profiler;

import com.github.luben.zstd.ZstdInputStreamNoFinalizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class JfrArchiveTest {

    @TempDir
    Path directory;

    // 两个 Chunk，包含交错事件、预留八字节的长度和跨过两个 4 MiB 边界的单个事件。
    private static byte[] recording() {
        final int large = 8 * 1024 * 1024 + 13;
        final int first = 68 + 64 * (3 + 4) + large;
        final ByteBuffer data = ByteBuffer.allocate(first + 78);
        header(data, first);
        for (int i = 0; i < 64; i++) {
            data.put((byte) 3).put((byte) 0).put((byte) i);
            data.put((byte) 4).put((byte) 7).putShort((short) (i * 5));
        }
        int size = large;
        while (size >= 128) {
            data.put((byte) (size | 128));
            size >>>= 7;
        }
        data.put((byte) size).put((byte) 1);
        while (data.position() < first) {
            data.put((byte) (data.position() * 17));
        }
        header(data, 78);
        data.putLong(0x8a80808080808000L).putShort((short) 0);
        return data.array();
    }

    private static void header(final ByteBuffer data, final int size) {
        final int start = data.position();
        data.putInt(0x464c5200).putInt(0x00020001).putLong(size).putLong(0).putLong(68);
        data.position(start + 68);
    }

    @Test
    void standardStreamPreservesChunkHeadersAndPayload() throws IOException {
        final byte[] bytes = recording();
        final Path raw = Files.write(directory.resolve("test.jfr"), bytes);
        final Path archive = JfrArchive.compress(raw, false);
        try (var decoded = new ZstdInputStreamNoFinalizer(Files.newInputStream(archive))) {
            assertArrayEquals(bytes, decoded.readAllBytes());
        }
    }

    @Test
    void shuffleChecksOrderFragmentsAndPositionChecksum() throws IOException {
        final byte[] bytes = recording();
        final Path raw = Files.write(directory.resolve("test.jfr"), bytes);
        final byte[] archive = Files.readAllBytes(JfrArchive.compress(raw, true));
        JfrShuffle.verify(new ByteArrayInputStream(archive), bytes.length,
                new DataInputStream(new ByteArrayInputStream(bytes)));
        archive[28] ^= 1;
        assertThrows(IOException.class, () -> JfrShuffle.verify(new ByteArrayInputStream(archive),
                bytes.length, new DataInputStream(new ByteArrayInputStream(bytes))));
    }

    @Test
    void truncatedChunkAndInvalidEventCannotReplaceTheSource() throws IOException {
        final byte[] bytes = Arrays.copyOf(recording(), 78);
        final Path raw = Files.write(directory.resolve("test.jfr"), bytes);
        assertThrows(IOException.class, () -> JfrArchive.compress(raw, false));
        assertArrayEquals(bytes, Files.readAllBytes(raw));
        ByteBuffer.wrap(bytes).putLong(8, bytes.length);
        bytes[68] = 0;
        Files.write(raw, bytes);
        assertThrows(IOException.class, () -> JfrArchive.compress(raw, true));
        assertArrayEquals(bytes, Files.readAllBytes(raw));
    }

}

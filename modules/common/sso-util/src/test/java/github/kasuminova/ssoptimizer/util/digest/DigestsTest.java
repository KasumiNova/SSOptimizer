package github.kasuminova.ssoptimizer.util.digest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

final class DigestsTest {

    @TempDir
    Path tempDir;

    @Test
    void sha256MatchesStandardVectors() {
        assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                Digests.sha256Hex("")
        );
        assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Digests.sha256Hex("abc")
        );
        assertEquals(
                Digests.sha256Hex("星际部落"),
                Digests.hex(Digests.sha256Bytes("星际部落".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        );
    }

    @Test
    void updateUtf8SeparatesAdjacentFieldsByLengthPrefix() {
        final MessageDigest first = Digests.sha256();
        Digests.updateUtf8(first, "ab");
        Digests.updateUtf8(first, "c");

        final MessageDigest second = Digests.sha256();
        Digests.updateUtf8(second, "a");
        Digests.updateUtf8(second, "bc");

        assertNotEquals(Digests.hex(first.digest()), Digests.hex(second.digest()));
    }

    @Test
    void hexEncodesUnsignedBytesLowercase() {
        assertEquals("000f7f80ff", Digests.hex(new byte[] {0x00, 0x0f, 0x7f, (byte) 0x80, (byte) 0xff}));
    }

    @Test
    void sha256FileStreamsLargePayloadIdenticallyToInMemoryHash() throws IOException {
        final byte[] payload = new byte[150 * 1024 + 37];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) ((i * 31 + 17) & 0xff);
        }
        final Path file = tempDir.resolve("sample.bin");
        Files.write(file, payload);
        assertEquals(Digests.sha256Hex(payload), Digests.sha256Hex(file));
    }

}
